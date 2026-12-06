// Low-latency hardware video decoder (FFmpeg / libavcodec).
//
// Optimizations:
//  * Hardware decode: D3D11VA (Windows), VideoToolbox (macOS), VAAPI then CUDA (Linux),
//    automatic software fallback.
//  * AV_CODEC_FLAG_LOW_DELAY + no frame threading. Frame threading silently adds
//    (thread_count - 1) frames of latency, so only slice threading is allowed.
//  * Output is handed to OBS in the decoder's native layout (NV12 / I420 / P010):
//    no swscale colour conversion on the CPU; OBS converts YUV->RGB on the GPU.
#pragma once

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/hwcontext.h>
}

#include <functional>
#include <string>

class Decoder {
public:
	enum class Codec { H264 = 0, HEVC = 1 };
	enum class Result { Ok, NeedKeyframe };

	~Decoder() { close(); }

	bool open(Codec codec, bool want_hw);
	void close();
	bool is_open() const { return ctx_ != nullptr; }
	Codec codec() const { return codec_; }
	bool hw_active() const { return hw_device_ != nullptr; }
	const std::string &hw_name() const { return hw_name_; }

	// Calls on_frame for every decoded picture (system-memory frame, valid only during the call).
	Result decode(const uint8_t *data, size_t len, int64_t pts_us, const std::function<void(AVFrame *, int64_t)> &on_frame);

private:
	static enum AVPixelFormat get_format(AVCodecContext *ctx, const enum AVPixelFormat *fmts);
	bool try_hw(const AVCodec *dec, AVHWDeviceType type);

	AVCodecContext *ctx_ = nullptr;
	AVBufferRef *hw_device_ = nullptr;
	AVPixelFormat hw_pix_fmt_ = AV_PIX_FMT_NONE;
	AVFrame *frame_ = nullptr;
	AVFrame *sw_frame_ = nullptr;
	AVPacket *pkt_ = nullptr;
	Codec codec_ = Codec::H264;
	std::string hw_name_ = "software";
	int consecutive_errors_ = 0;
};
