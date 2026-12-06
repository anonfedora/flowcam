// "FlowCam Phone Camera" OBS source.
//
// Threads:
//   network (Rust)  -> on_video(): copy packet into a pooled buffer, enqueue, notify   (~µs)
//   decode worker   -> decode immediately, then pace presentation by the adaptive jitter target
//   network (Rust)  -> on_audio(): Opus already decoded to float PCM, timestamped on the same timeline
//
// Latency/smoothness decisions:
//   * obs_source_set_async_unbuffered(true): OBS never adds its own buffering; FlowCam paces frames
//     itself using the Rust jitter estimator (0 ms on clean links, 1-3 frames only while jitter exists).
//   * Bounded queue: if the decoder ever falls > 6 packets behind, drop to the next keyframe
//     instead of accumulating delay.
//   * Video and audio timestamps both derive from phone capture time + one shared offset
//     => lip sync without manual sync offset.

#include "flowcam-source.hpp"
#include "decoder.hpp"
#include "flowcam.h"
#include "pairing-dialog.hpp"

#include <obs-module.h>
#include <util/platform.h>
#include <util/threading.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

extern FlowcamHub *flowcam_global_hub();

namespace {

constexpr size_t kMaxQueue = 6;

struct Packet {
	std::vector<uint8_t> data;
	int64_t pts_us = 0;
	uint32_t flags = 0;
};

struct CameraState {
	std::string lens;
	double zoom = 1.0;
	bool torch = false, focus_lock = false, exposure_lock = false, wb_lock = false, ois = true;
	int ev = 0;
	bool initialized = false;
};

struct FlowcamSource {
	obs_source_t *source = nullptr;
	FlowcamSession *session = nullptr;
	std::string device_id;

	// decode worker
	std::thread worker;
	std::mutex mtx;
	std::condition_variable cv;
	std::deque<Packet> queue;
	std::vector<Packet> pool;
	std::atomic<bool> running{false};
	std::atomic<bool> wait_key{true};

	// settings
	std::atomic<bool> hw_decode{true};
	std::atomic<int> codec{0};
	FlowcamStreamConfig cfg{};
	CameraState cam;

	// timeline: base one-way delay estimate (FlowCam µs), sliding minimum with slow upward drift
	std::atomic<int64_t> base_delay_us{-1};
	int64_t base_updated_us = 0;
	std::atomic<bool> connected{false};
};

// ---------------------------------------------------------------- timeline helpers

// FlowCam clock (µs) -> OBS clock (ns).
inline uint64_t fc_to_obs_ns(int64_t fc_us)
{
	const int64_t now_fc = flowcam_now_us();
	const uint64_t now_ns = os_gettime_ns();
	int64_t delta_ns = (fc_us - now_fc) * 1000;
	return (delta_ns < 0 && (uint64_t)(-delta_ns) > now_ns) ? 0 : (uint64_t)((int64_t)now_ns + delta_ns);
}

// Presentation time (FlowCam µs) for a phone capture timestamp, or -1 if clock not synced yet.
int64_t presentation_fc_us(FlowcamSource *s, int64_t pts_us, bool update_base)
{
	int64_t capture_local = 0;
	if (!flowcam_session_remote_to_local_us(s->session, pts_us, &capture_local))
		return -1;
	const int64_t now = flowcam_now_us();
	if (update_base) {
		int64_t observed = now - capture_local;
		int64_t base = s->base_delay_us.load();
		if (base < 0 || observed < base) {
			base = observed;
		} else if (now - s->base_updated_us > 1000000) {
			base += 1000; // drift up 1 ms/s so a temporary low sample doesn't stick forever
		}
		s->base_updated_us = (base == observed) ? now : s->base_updated_us;
		s->base_delay_us = base;
	}
	int64_t base = std::max<int64_t>(0, s->base_delay_us.load());
	return capture_local + base + (int64_t)flowcam_session_target_delay_us(s->session);
}

// ---------------------------------------------------------------- network callbacks

void cb_video(void *user, const uint8_t *data, size_t len, int64_t pts_us, uint32_t flags)
{
	auto *s = static_cast<FlowcamSource *>(user);
	std::lock_guard<std::mutex> lk(s->mtx);
	if (s->queue.size() >= kMaxQueue) {
		// Decoder is behind: throw away the backlog and resync on the next keyframe.
		while (!s->queue.empty()) {
			s->pool.push_back(std::move(s->queue.front()));
			s->queue.pop_front();
		}
		s->wait_key = true;
		flowcam_session_request_keyframe(s->session);
	}
	Packet p;
	if (!s->pool.empty()) {
		p = std::move(s->pool.back());
		s->pool.pop_back();
	}
	p.data.assign(data, data + len); // reuses capacity: no allocation in steady state
	p.pts_us = pts_us;
	p.flags = flags;
	s->queue.push_back(std::move(p));
	s->cv.notify_one();
}

void cb_audio(void *user, const float *pcm, size_t frames, uint32_t channels, uint32_t rate, int64_t pts_us)
{
	auto *s = static_cast<FlowcamSource *>(user);
	obs_source_audio a = {};
	a.data[0] = reinterpret_cast<const uint8_t *>(pcm);
	a.frames = (uint32_t)frames;
	a.speakers = channels == 2 ? SPEAKERS_STEREO : SPEAKERS_MONO;
	a.format = AUDIO_FORMAT_FLOAT;
	a.samples_per_sec = rate;
	int64_t t = presentation_fc_us(s, pts_us, false);
	a.timestamp = t < 0 ? os_gettime_ns() : fc_to_obs_ns(t);
	obs_source_output_audio(s->source, &a);
}

void cb_state(void *user, int32_t state, int32_t link)
{
	auto *s = static_cast<FlowcamSource *>(user);
	s->connected = state == FLOWCAM_STATE_CONNECTED;
	s->wait_key = true;
	s->base_delay_us = -1;
	blog(LOG_INFO, "[FlowCam] %s %s", s->connected ? "connected" : "disconnected",
	     link == 1 ? "(USB)" : link == 2 ? "(Wi-Fi)" : "");
}

void cb_stream_info(void *user, int32_t codec, uint32_t w, uint32_t h, uint32_t fps, uint32_t rot)
{
	auto *s = static_cast<FlowcamSource *>(user);
	s->codec = codec;
	s->wait_key = true;
	blog(LOG_INFO, "[FlowCam] stream %ux%u@%u %s rot=%u", w, h, fps, codec == 1 ? "HEVC" : "H.264", rot);
}

// ---------------------------------------------------------------- decode + present

video_format to_obs_format(int f)
{
	switch (f) {
	case AV_PIX_FMT_NV12:
		return VIDEO_FORMAT_NV12;
	case AV_PIX_FMT_YUV420P:
	case AV_PIX_FMT_YUVJ420P:
		return VIDEO_FORMAT_I420;
	case AV_PIX_FMT_P010LE:
		return VIDEO_FORMAT_P010;
	case AV_PIX_FMT_YUV420P10LE:
		return VIDEO_FORMAT_I010;
	default:
		return VIDEO_FORMAT_NONE;
	}
}

void present(FlowcamSource *s, AVFrame *f, int64_t pts_us, bool backlog)
{
	const video_format fmt = to_obs_format(f->format);
	if (fmt == VIDEO_FORMAT_NONE)
		return;

	// Pace: hold the frame until its presentation time (adaptive jitter buffer). Skip waiting
	// when more packets are already queued (catching up) or when the target is 0 (clean link).
	int64_t due = presentation_fc_us(s, pts_us, true);
	if (due >= 0 && !backlog && flowcam_session_target_delay_us(s->session) > 0) {
		int64_t wait = due - flowcam_now_us();
		if (wait > 0 && wait < 250000) {
			std::unique_lock<std::mutex> lk(s->mtx);
			s->cv.wait_for(lk, std::chrono::microseconds(wait), [s] { return !s->running.load(); });
		}
	}

	obs_source_frame2 frame = {};
	for (int i = 0; i < 4 && i < AV_NUM_DATA_POINTERS; i++) {
		frame.data[i] = f->data[i];
		frame.linesize[i] = (uint32_t)std::abs(f->linesize[i]);
	}
	frame.width = (uint32_t)f->width;
	frame.height = (uint32_t)f->height;
	frame.format = fmt;
	frame.range = f->color_range == AVCOL_RANGE_JPEG ? VIDEO_RANGE_FULL : VIDEO_RANGE_PARTIAL;
	video_colorspace cs = VIDEO_CS_709;
	if (f->colorspace == AVCOL_SPC_SMPTE170M || f->colorspace == AVCOL_SPC_BT470BG)
		cs = VIDEO_CS_601;
	else if (f->colorspace == AVCOL_SPC_BT2020_NCL)
		cs = f->color_trc == AVCOL_TRC_ARIB_STD_B67 ? VIDEO_CS_2100_HLG : VIDEO_CS_2100_PQ;
	video_format_get_parameters_for_format(cs, frame.range, fmt, frame.color_matrix, frame.color_range_min,
					       frame.color_range_max);
	frame.timestamp = due >= 0 ? fc_to_obs_ns(std::max(due, flowcam_now_us())) : os_gettime_ns();
	obs_source_output_video2(s->source, &frame);
}

void worker_main(FlowcamSource *s)
{
	Decoder dec;
	os_set_thread_name("flowcam-decode");
	while (s->running) {
		Packet pkt;
		bool backlog;
		{
			std::unique_lock<std::mutex> lk(s->mtx);
			s->cv.wait(lk, [s] { return !s->queue.empty() || !s->running.load(); });
			if (!s->running)
				break;
			pkt = std::move(s->queue.front());
			s->queue.pop_front();
			backlog = !s->queue.empty();
		}

		const bool key = pkt.flags & (FLOWCAM_FLAG_KEYFRAME | FLOWCAM_FLAG_CONFIG);
		const auto want = (pkt.flags & FLOWCAM_FLAG_HEVC) ? Decoder::Codec::HEVC : Decoder::Codec::H264;
		if (!dec.is_open() || dec.codec() != want) {
			if (!key) {
				s->wait_key = true;
				goto recycle;
			}
			if (!dec.open(want, s->hw_decode) && !dec.open(want, false)) {
				blog(LOG_ERROR, "[FlowCam] cannot open decoder");
				goto recycle;
			}
		}
		if (s->wait_key) {
			if (!key)
				goto recycle;
			s->wait_key = false;
		}
		if (dec.decode(pkt.data.data(), pkt.data.size(), pkt.pts_us,
			       [&](AVFrame *f, int64_t pts) { present(s, f, pts, backlog); }) ==
		    Decoder::Result::NeedKeyframe) {
			s->wait_key = true;
			flowcam_session_report_decode_error(s->session);
			flowcam_session_request_keyframe(s->session);
		}
	recycle : {
		std::lock_guard<std::mutex> lk(s->mtx);
		if (s->pool.size() < 16)
			s->pool.push_back(std::move(pkt));
	}
	}
}

// ---------------------------------------------------------------- settings

struct Res {
	const char *label;
	uint32_t w, h;
};
const Res kResolutions[] = {
	{"640x480 (4:3)", 640, 480},        {"1280x720 (720p)", 1280, 720},
	{"1920x1080 (1080p)", 1920, 1080},  {"2560x1440 (1440p)", 2560, 1440},
	{"3840x2160 (4K)", 3840, 2160},     {"720x1280 (portrait 9:16)", 720, 1280},
	{"1080x1920 (portrait 9:16)", 1080, 1920},
};

void send_camera(FlowcamSource *s, FlowcamCameraCmdKind kind, float f = 0, int i = 0, const char *str = nullptr)
{
	FlowcamCameraCmd c = {};
	c.kind = kind;
	c.value_f = f;
	c.value_i = i;
	if (str)
		strncpy(c.value_s, str, sizeof(c.value_s) - 1);
	flowcam_session_camera(s->session, &c);
}

void apply_settings(FlowcamSource *s, obs_data_t *st)
{
	std::string dev = obs_data_get_string(st, "device");
	if (dev != s->device_id) {
		s->device_id = dev;
		flowcam_session_set_device(s->session, dev.c_str());
	}

	int ri = (int)obs_data_get_int(st, "resolution");
	ri = std::clamp(ri, 0, (int)(sizeof(kResolutions) / sizeof(kResolutions[0])) - 1);
	FlowcamStreamConfig c = {};
	c.width = kResolutions[ri].w;
	c.height = kResolutions[ri].h;
	c.portrait = c.height > c.width;
	c.fps = (uint32_t)obs_data_get_int(st, "fps");
	c.codec = (int32_t)obs_data_get_int(st, "codec");
	c.max_bitrate_bps = (uint32_t)obs_data_get_int(st, "bitrate_mbps") * 1000000u;
	c.min_bitrate_bps = std::min<uint32_t>(c.max_bitrate_bps, 1500000u);
	c.intra_refresh = obs_data_get_bool(st, "intra_refresh");
	c.audio = obs_data_get_bool(st, "audio");
	c.record_on_phone = obs_data_get_bool(st, "record_on_phone");
	s->cfg = c;
	flowcam_session_configure(s->session, &c);
	flowcam_session_set_latency_mode(s->session, (int32_t)obs_data_get_int(st, "latency_mode"));
	s->hw_decode = obs_data_get_bool(st, "hw_decode");

	// Camera controls: send only what changed.
	CameraState n;
	n.lens = obs_data_get_string(st, "lens");
	n.zoom = obs_data_get_double(st, "zoom");
	n.torch = obs_data_get_bool(st, "torch");
	n.focus_lock = obs_data_get_bool(st, "focus_lock");
	n.exposure_lock = obs_data_get_bool(st, "exposure_lock");
	n.wb_lock = obs_data_get_bool(st, "wb_lock");
	n.ev = (int)obs_data_get_int(st, "ev");
	n.ois = obs_data_get_bool(st, "ois");
	const CameraState &o = s->cam;
	const bool all = !o.initialized;
	if ((all || n.lens != o.lens) && !n.lens.empty())
		send_camera(s, FlowcamCameraCmdKind_Lens, 0, 0, n.lens.c_str());
	if (all || n.zoom != o.zoom)
		send_camera(s, FlowcamCameraCmdKind_Zoom, (float)n.zoom);
	if (all || n.torch != o.torch)
		send_camera(s, FlowcamCameraCmdKind_Torch, 0, n.torch);
	if (all || n.focus_lock != o.focus_lock)
		send_camera(s, FlowcamCameraCmdKind_FocusLock, 0, n.focus_lock);
	if (all || n.exposure_lock != o.exposure_lock)
		send_camera(s, FlowcamCameraCmdKind_ExposureLock, 0, n.exposure_lock);
	if (all || n.wb_lock != o.wb_lock)
		send_camera(s, FlowcamCameraCmdKind_WhiteBalanceLock, 0, n.wb_lock);
	if (all || n.ev != o.ev)
		send_camera(s, FlowcamCameraCmdKind_ExposureCompensation, 0, n.ev);
	if (all || n.ois != o.ois)
		send_camera(s, FlowcamCameraCmdKind_Ois, 0, n.ois);
	n.initialized = true;
	s->cam = n;
}

// ---------------------------------------------------------------- obs_source_info callbacks

const char *src_name(void *)
{
	return obs_module_text("FlowCam.Source");
}

void *src_create(obs_data_t *settings, obs_source_t *source)
{
	auto *s = new FlowcamSource();
	s->source = source;
	obs_source_set_async_unbuffered(source, true);
	FlowcamCallbacks cb = {};
	cb.user = s;
	cb.on_video = cb_video;
	cb.on_audio = cb_audio;
	cb.on_state = cb_state;
	cb.on_stream_info = cb_stream_info;
	s->device_id = obs_data_get_string(settings, "device");
	s->session = flowcam_session_open(flowcam_global_hub(), s->device_id.c_str(), &cb);
	s->running = true;
	s->worker = std::thread(worker_main, s);
	apply_settings(s, settings);
	return s;
}

void src_destroy(void *data)
{
	auto *s = static_cast<FlowcamSource *>(data);
	flowcam_session_close(s->session); // after this, no callbacks touch `s`
	s->running = false;
	s->cv.notify_all();
	if (s->worker.joinable())
		s->worker.join();
	delete s;
}

void src_update(void *data, obs_data_t *settings)
{
	apply_settings(static_cast<FlowcamSource *>(data), settings);
}

void src_defaults(obs_data_t *st)
{
	obs_data_set_default_string(st, "device", "");
	obs_data_set_default_int(st, "resolution", 2);
	obs_data_set_default_int(st, "fps", 30);
	obs_data_set_default_int(st, "codec", 0);
	obs_data_set_default_int(st, "bitrate_mbps", 12);
	obs_data_set_default_int(st, "latency_mode", 1);
	obs_data_set_default_bool(st, "hw_decode", true);
	obs_data_set_default_bool(st, "audio", true);
	obs_data_set_default_bool(st, "intra_refresh", true);
	obs_data_set_default_bool(st, "record_on_phone", false);
	obs_data_set_default_double(st, "zoom", 1.0);
	obs_data_set_default_bool(st, "ois", true);
}

bool on_refresh(obs_properties_t *, obs_property_t *, void *)
{
	return true; // returning true rebuilds the properties view (device list, stats)
}

bool on_pairing(obs_properties_t *, obs_property_t *, void *)
{
	pairing_dialog_show(flowcam_global_hub());
	return false;
}

bool on_autofocus(obs_properties_t *, obs_property_t *, void *data)
{
	send_camera(static_cast<FlowcamSource *>(data), FlowcamCameraCmdKind_AutoFocus);
	return false;
}

bool on_keyframe(obs_properties_t *, obs_property_t *, void *data)
{
	flowcam_session_request_keyframe(static_cast<FlowcamSource *>(data)->session);
	return false;
}

obs_properties_t *src_properties(void *data)
{
	auto *s = static_cast<FlowcamSource *>(data);
	obs_properties_t *p = obs_properties_create();

	// ---- device
	FlowcamDeviceInfo devs[16];
	size_t n = flowcam_hub_list_devices(flowcam_global_hub(), devs, 16);
	obs_property_t *dl = obs_properties_add_list(p, "device", obs_module_text("FlowCam.Device"), OBS_COMBO_TYPE_LIST,
						     OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(dl, obs_module_text("FlowCam.Device.Auto"), "");
	const FlowcamDeviceInfo *cur = nullptr;
	for (size_t i = 0; i < n; i++) {
		std::string label = std::string(devs[i].name) + " (" + devs[i].model + ", " +
				    (devs[i].link == 1 ? "USB" : "Wi-Fi") + ")";
		obs_property_list_add_string(dl, label.c_str(), devs[i].id);
		if ((s && s->device_id == devs[i].id) || (!cur && s && s->device_id.empty()))
			cur = &devs[i];
	}
	obs_properties_add_button(p, "refresh", obs_module_text("FlowCam.Refresh"), on_refresh);
	obs_properties_add_button(p, "pair", obs_module_text("FlowCam.Pair"), on_pairing);

	// ---- live stats
	if (s && s->session) {
		FlowcamStats st;
		flowcam_session_stats(s->session, &st);
		char buf[512];
		if (st.connected)
			snprintf(buf, sizeof(buf),
				 "%s | %.0f fps | %.1f Mbps | loss %.1f%% | jitter %.1f ms | buffer %.0f ms | rtt %.1f ms | "
				 "phone %d%%%s, thermal %d",
				 st.link == 1 ? "USB" : "Wi-Fi", st.fps_in, st.bitrate_kbps / 1000.0, st.loss_permille / 10.0,
				 st.jitter_ms, st.buffer_ms, st.rtt_ms, st.phone_battery_pct,
				 st.phone_charging ? " charging" : "", st.phone_thermal);
		else
			snprintf(buf, sizeof(buf), "%s", obs_module_text("FlowCam.Waiting"));
		obs_properties_add_text(p, "stats", buf, OBS_TEXT_INFO);
	}

	// ---- video
	obs_property_t *r = obs_properties_add_list(p, "resolution", obs_module_text("FlowCam.Resolution"),
						    OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	for (size_t i = 0; i < sizeof(kResolutions) / sizeof(kResolutions[0]); i++)
		obs_property_list_add_int(r, kResolutions[i].label, (long long)i);
	obs_property_t *fps = obs_properties_add_list(p, "fps", obs_module_text("FlowCam.FPS"), OBS_COMBO_TYPE_LIST,
						      OBS_COMBO_FORMAT_INT);
	for (int v : {24, 25, 30, 50, 60, 120})
		obs_property_list_add_int(fps, std::to_string(v).c_str(), v);
	obs_property_t *codec = obs_properties_add_list(p, "codec", obs_module_text("FlowCam.Codec"),
							OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(codec, "H.264 (most compatible)", 0);
	obs_property_list_add_int(codec, "HEVC / H.265 (less bandwidth)", 1);
	obs_properties_add_int_slider(p, "bitrate_mbps", obs_module_text("FlowCam.Bitrate"), 2, 50, 1);
	obs_property_t *lm = obs_properties_add_list(p, "latency_mode", obs_module_text("FlowCam.Latency"),
						     OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(lm, obs_module_text("FlowCam.Latency.Lowest"), 0);
	obs_property_list_add_int(lm, obs_module_text("FlowCam.Latency.Adaptive"), 1);
	obs_property_list_add_int(lm, obs_module_text("FlowCam.Latency.Smooth"), 2);
	obs_properties_add_bool(p, "hw_decode", obs_module_text("FlowCam.HwDecode"));
	obs_properties_add_bool(p, "intra_refresh", obs_module_text("FlowCam.IntraRefresh"));
	obs_properties_add_bool(p, "audio", obs_module_text("FlowCam.Audio"));
	obs_properties_add_bool(p, "record_on_phone", obs_module_text("FlowCam.RecordOnPhone"));

	// ---- camera
	obs_properties_t *cam = obs_properties_create();
	obs_property_t *lens = obs_properties_add_list(cam, "lens", obs_module_text("FlowCam.Lens"),
						       OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(lens, obs_module_text("FlowCam.Lens.Default"), "");
	float zoom_max = 10.0f;
	if (cur) {
		for (uint32_t i = 0; i < cur->lens_count; i++)
			obs_property_list_add_string(lens, cur->lens_labels[i], cur->lens_ids[i]);
		if (cur->zoom_max >= 1.0f)
			zoom_max = cur->zoom_max;
	}
	obs_properties_add_float_slider(cam, "zoom", obs_module_text("FlowCam.Zoom"), 1.0, zoom_max, 0.1);
	obs_properties_add_bool(cam, "torch", obs_module_text("FlowCam.Torch"));
	obs_properties_add_button(cam, "autofocus", obs_module_text("FlowCam.AutoFocus"), on_autofocus);
	obs_properties_add_bool(cam, "focus_lock", obs_module_text("FlowCam.FocusLock"));
	obs_properties_add_bool(cam, "exposure_lock", obs_module_text("FlowCam.ExposureLock"));
	obs_properties_add_int_slider(cam, "ev", obs_module_text("FlowCam.EV"), -12, 12, 1);
	obs_properties_add_bool(cam, "wb_lock", obs_module_text("FlowCam.WBLock"));
	obs_properties_add_bool(cam, "ois", obs_module_text("FlowCam.OIS"));
	obs_properties_add_group(p, "camera", obs_module_text("FlowCam.Camera"), OBS_GROUP_NORMAL, cam);

	obs_properties_add_button(p, "keyframe", obs_module_text("FlowCam.Keyframe"), on_keyframe);
	return p;
}

void src_activate(void *data)
{
	// Re-sync instantly when the scene becomes visible.
	flowcam_session_request_keyframe(static_cast<FlowcamSource *>(data)->session);
}

} // namespace

void register_flowcam_source()
{
	obs_source_info info = {};
	info.id = "flowcam_phone_source";
	info.type = OBS_SOURCE_TYPE_INPUT;
	info.output_flags = OBS_SOURCE_ASYNC_VIDEO | OBS_SOURCE_AUDIO | OBS_SOURCE_DO_NOT_DUPLICATE;
	info.icon_type = OBS_ICON_TYPE_CAMERA;
	info.get_name = src_name;
	info.create = src_create;
	info.destroy = src_destroy;
	info.update = src_update;
	info.get_defaults = src_defaults;
	info.get_properties = src_properties;
	info.activate = src_activate;
	obs_register_source(&info);
}
