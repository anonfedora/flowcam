package app.flowcam.record

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Record on phone while streaming": muxes the *same* encoded bitstream that goes to OBS into
 * an MP4 in Movies/FlowCam. Zero extra encoding cost (no second encoder, no extra camera output).
 *
 * The local file follows the live bitrate (it is a safety backup, not a separate master).
 * Audio is not included yet (it is Opus-encoded in Rust): see docs/ROADMAP.md.
 */
class LocalRecorder(private val ctx: Context) {
    private var muxer: MediaMuxer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var track = -1
    @Volatile private var started = false
    private var sawKey = false

    fun onVideoFormat(format: MediaFormat) {
        if (muxer != null) return
        val name = "FlowCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FlowCam")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val u = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
        val fd = ctx.contentResolver.openFileDescriptor(u, "rw") ?: return
        val m = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        track = m.addTrack(format)
        m.start()
        muxer = m; pfd = fd; uri = u; started = true
        Log.i(TAG, "recording to $name")
    }

    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val m = muxer ?: return
        if (!started) return
        if (!sawKey) {
            if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return
            sawKey = true
        }
        val dup = buf.duplicate()
        runCatching { m.writeSampleData(track, dup, info) }
    }

    fun stop() {
        started = false
        runCatching { muxer?.stop() }
        runCatching { muxer?.release() }
        runCatching { pfd?.close() }
        val u = uri
        if (u != null && Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        }
        muxer = null; pfd = null; uri = null
    }

    companion object {
        private const val TAG = "FlowCamRecorder"
    }
}
