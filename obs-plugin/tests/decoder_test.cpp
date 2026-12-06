// Decoder latency test: every input access unit must produce its picture immediately
// (zero frames of decoder delay), for H.264 and HEVC, and the output format must be one
// OBS accepts without conversion.
//
// Build: see tests/CMakeLists.txt (or the one-liner in docs/TESTING.md).
// Usage: decoder_test <file.h264|file.hevc>
#include "../src/decoder.hpp"

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
}

// Stub for libobs logging so the test doesn't need OBS.
extern "C" void blog(int, const char *fmt, ...)
{
	va_list a;
	va_start(a, fmt);
	vprintf(fmt, a);
	va_end(a);
	printf("\n");
}

int main(int argc, char **argv)
{
	if (argc < 2)
		return 2;
	const bool hevc = strstr(argv[1], ".hevc") != nullptr;
	FILE *f = fopen(argv[1], "rb");
	if (!f)
		return 2;
	std::vector<uint8_t> file;
	uint8_t buf[65536];
	size_t n;
	while ((n = fread(buf, 1, sizeof(buf), f)) > 0)
		file.insert(file.end(), buf, buf + n);
	fclose(f);

	// Split the Annex-B stream into access units with libavcodec's parser (like MediaCodec output).
	const AVCodec *c = avcodec_find_decoder(hevc ? AV_CODEC_ID_HEVC : AV_CODEC_ID_H264);
	AVCodecParserContext *parser = av_parser_init(c->id);
	AVCodecContext *pctx = avcodec_alloc_context3(c);
	std::vector<std::vector<uint8_t>> aus;
	const uint8_t *p = file.data();
	int left = (int)file.size();
	while (left > 0) {
		uint8_t *out;
		int out_size;
		int used = av_parser_parse2(parser, pctx, &out, &out_size, p, left, 0, 0, 0);
		p += used;
		left -= used;
		if (out_size)
			aus.emplace_back(out, out + out_size);
	}
	uint8_t *out;
	int out_size;
	av_parser_parse2(parser, pctx, &out, &out_size, nullptr, 0, 0, 0, 0);
	if (out_size)
		aus.emplace_back(out, out + out_size);
	av_parser_close(parser);
	avcodec_free_context(&pctx);

	Decoder dec;
	if (!dec.open(hevc ? Decoder::Codec::HEVC : Decoder::Codec::H264, false))
		return 3;
	int delayed = 0, frames = 0, bad_fmt = 0;
	for (size_t i = 0; i < aus.size(); i++) {
		int got = 0;
		dec.decode(aus[i].data(), aus[i].size(), (int64_t)i * 33333, [&](AVFrame *fr, int64_t) {
			got++;
			if (fr->format != AV_PIX_FMT_YUV420P && fr->format != AV_PIX_FMT_NV12 &&
			    fr->format != AV_PIX_FMT_YUVJ420P)
				bad_fmt++;
		});
		frames += got;
		if (got == 0)
			delayed++;
	}
	printf("%s: access units=%zu decoded=%d delayed_outputs=%d bad_format=%d\n", hevc ? "HEVC" : "H.264",
	       aus.size(), frames, delayed, bad_fmt);
	return (frames == (int)aus.size() && delayed == 0 && bad_fmt == 0) ? 0 : 1;
}
