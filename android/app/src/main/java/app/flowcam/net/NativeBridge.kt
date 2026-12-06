package app.flowcam.net

import java.nio.ByteBuffer

/**
 * Zero-copy hot path into Rust (see rust/crates/flowcam-android/src/jni_bridge.rs).
 *
 * The MediaCodec output buffer is a *direct* ByteBuffer: Rust reads it in place through
 * GetDirectBufferAddress. No byte[] copy, no allocation, no GC pressure per frame.
 */
object NativeBridge {
    init {
        System.loadLibrary("flowcam_android")
    }

    const val FLAG_KEYFRAME = 1
    const val FLAG_CONFIG = 2

    @JvmStatic
    external fun pushVideo(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, ptsUs: Long, flags: Int)
}
