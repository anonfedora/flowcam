package app.flowcam.pairing

import android.content.Context
import app.flowcam.core.Pairing
import app.flowcam.core.parsePairing
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Wi-Fi pairing: scan the QR shown in OBS (Tools > FlowCam Pairing).
 * Payload: flowcam://pair?host=..&port=..&fp=<cert sha256>&token=<6 digits>
 * The fingerprint is pinned for TLS; the token authorizes this phone.
 */
object QrPairing {
    fun scan(ctx: Context, onResult: (Pairing?) -> Unit) {
        val opts = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(ctx, opts).startScan()
            .addOnSuccessListener { code -> onResult(code.rawValue?.let { parsePairing(it) }) }
            .addOnFailureListener { onResult(null) }
            .addOnCanceledListener { onResult(null) }
    }
}
