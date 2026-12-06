#include "decoder.hpp"

#include <obs-module.h>

extern "C" {
#include <libavutil/opt.h>
}

static const AVHWDeviceType kHwPreference[] = {
#if defined(_WIN32)
	AV_HWDEVICE_TYPE_D3D11VA,
	AV_HWDEVICE_TYPE_DXVA2,
	AV_HWDEVICE_TYPE_CUDA,
#elif defined(__APPLE__)
	AV_HWDEVICE_TYPE_VIDEOTOOLBOX,
#else
	AV_HWDEVICE_TYPE_VAAPI,
	AV_HWDEVICE_TYPE_CUDA,
#endif
};

enum AVPixelFormat Decoder::get_format(AVCodecContext *ctx, const enum AVPixelFormat *fmts)
{
	auto *self = static_cast<Decoder *>(ctx->opaque);
	for (const enum AVPixelFormat *p = fmts; *p != AV_PIX_FMT_NONE; p++) {
		if (*p == self->hw_pix_fmt_)
			return *p;
	}
	// Hardware path refused this stream (profile/level): fall back to software.
	blog(LOG_WARNING, "[FlowCam] hardware decoder rejected stream, using software");
	return fmts[0];
}

bool Decoder::try_hw(const AVCodec *dec, AVHWDeviceType type)
{
	for (int i = 0;; i++) {
		const AVCodecHWConfig *cfg = avcodec_get_hw_config(dec, i);
		if (!cfg)
			return false;
		if ((cfg->methods & AV_CODEC_HW_CONFIG_METHOD_HW_DEVICE_CTX) && cfg->device_type == type) {
			if (av_hwdevice_ctx_create(&hw_device_, type, nullptr, nullptr, 0) < 0) {
				hw_device_ = nullptr;
				return false;
			}
			hw_pix_fmt_ = cfg->pix_fmt;
			ctx_->hw_device_ctx = av_buffer_ref(hw_device_);
			ctx_->get_format = &Decoder::get_format;
			hw_name_ = av_hwdevice_get_type_name(type);
			return true;
		}
	}
}

bool Decoder::open(Codec codec, bool want_hw)
{
	close();
	codec_ = codec;
	const AVCodec *dec = avcodec_find_decoder(codec == Codec::HEVC ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264);
	if (!dec)
		return false;
	ctx_ = avcodec_alloc_context3(dec);
	if (!ctx_)
		return false;
	ctx_->opaque = this;

	// ---- latency-critical settings
	ctx_->flags |= AV_CODEC_FLAG_LOW_DELAY;
	ctx_->flags2 |= AV_CODEC_FLAG2_FAST;
	ctx_->thread_type = FF_THREAD_SLICE; // never FF_THREAD_FRAME
	ctx_->thread_count = 0;              // auto slice threads
	ctx_->err_recognition = 0;
	ctx_->skip_loop_filter = AVDISCARD_DEFAULT;

	hw_name_ = "software";
	if (want_hw) {
		for (AVHWDeviceType t : kHwPreference) {
			if (try_hw(dec, t))
				break;
		}
	}

	if (avcodec_open2(ctx_, dec, nullptr) < 0) {
		close();
		return false;
	}
	frame_ = av_frame_alloc();
	sw_frame_ = av_frame_alloc();
	pkt_ = av_packet_alloc();
	consecutive_errors_ = 0;
	blog(LOG_INFO, "[FlowCam] decoder opened: %s (%s)", dec->name, hw_name_.c_str());
	return true;
}

void Decoder::close()
{
	if (pkt_)
		av_packet_free(&pkt_);
	if (frame_)
		av_frame_free(&frame_);
	if (sw_frame_)
		av_frame_free(&sw_frame_);
	if (ctx_)
		avcodec_free_context(&ctx_);
	if (hw_device_)
		av_buffer_unref(&hw_device_);
	hw_pix_fmt_ = AV_PIX_FMT_NONE;
}

Decoder::Result Decoder::decode(const uint8_t *data, size_t len, int64_t pts_us,
				const std::function<void(AVFrame *, int64_t)> &on_frame)
{
	if (!ctx_)
		return Result::NeedKeyframe;

	// Zero-copy into libavcodec: the packet borrows our buffer (no AVBufferRef => decoder copies
	// only what it must keep). Annex-B start codes come straight from Android MediaCodec.
	pkt_->data = const_cast<uint8_t *>(data);
	pkt_->size = (int)len;
	pkt_->pts = pts_us;
	pkt_->dts = pts_us;

	int ret = avcodec_send_packet(ctx_, pkt_);
	av_packet_unref(pkt_);
	if (ret < 0 && ret != AVERROR(EAGAIN)) {
		consecutive_errors_++;
		return Result::NeedKeyframe;
	}

	bool corrupt = false;
	while (true) {
		ret = avcodec_receive_frame(ctx_, frame_);
		if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF)
			break;
		if (ret < 0) {
			corrupt = true;
			break;
		}
#ifdef AV_FRAME_FLAG_CORRUPT
		if (frame_->flags & AV_FRAME_FLAG_CORRUPT)
			corrupt = true;
#endif

		AVFrame *out = frame_;
		if (frame_->format == hw_pix_fmt_ && hw_device_) {
			// One GPU->RAM download (NV12/P010). OBS async sources need system memory frames.
			av_frame_unref(sw_frame_);
			if (av_hwframe_transfer_data(sw_frame_, frame_, 0) < 0) {
				corrupt = true;
				av_frame_unref(frame_);
				continue;
			}
			av_frame_copy_props(sw_frame_, frame_);
			out = sw_frame_;
		}
		on_frame(out, frame_->pts);
		av_frame_unref(frame_);
	}

	if (corrupt) {
		return Result::NeedKeyframe;
	}
	consecutive_errors_ = 0;
	return Result::Ok;
}
