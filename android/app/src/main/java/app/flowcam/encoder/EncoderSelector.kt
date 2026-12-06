package app.flowcam.encoder

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

/** Picks the best *hardware* encoder, preferring ones that advertise FEATURE_LowLatency. */
object EncoderSelector {
    private val codecs: List<MediaCodecInfo> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val n = info.name.lowercase()
            !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw."))
        }

    private fun lowLatency(info: MediaCodecInfo, mime: String): Boolean =
        Build.VERSION.SDK_INT >= 30 && runCatching {
            info.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
        }.getOrDefault(false)

    fun best(mime: String): MediaCodecInfo? {
        val candidates = codecs.filter { c -> c.supportedTypes.any { it.equals(mime, true) } }
        return candidates
            .sortedWith(compareByDescending<MediaCodecInfo> { isHardware(it) }.thenByDescending { lowLatency(it, mime) })
            .firstOrNull()
    }

    fun hasHardwareEncoder(mime: String): Boolean = best(mime)?.let { isHardware(it) } == true

    fun supportsLowLatency(mime: String): Boolean = best(mime)?.let { lowLatency(it, mime) } == true
}
