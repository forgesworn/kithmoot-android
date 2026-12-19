package dev.forgesworn.kithmoot.mixed

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.forgesworn.kithmoot.mls.InvitationQrScan
import dev.forgesworn.kithmoot.mls.invitationQrFrames
import dev.forgesworn.kithmoot.ui.qr.QrFrameDecoder
import dev.forgesworn.kithmoot.ui.qr.encodeQrBitmap
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.serialization.json.*

// Replace only the optical path. Exercise the same camera decoder and the
// same bitmap renderer as the on-device controls, with in-memory images.
internal fun JsonObject.invitationFromScreen(): String {
    if ("invitationScreens" !in this) return getValue("authorization").jsonPrimitive.content
    require("authorization" !in this && "response" !in this)
    val screens = getValue("invitationScreens").jsonArray
    require(screens.size in 1..44)
    val decoder = QrFrameDecoder()
    return InvitationQrScan().use { scan ->
        var result: String? = null
        for (screen in screens) {
            require(result == null)
            val png = Base64.getDecoder().decode(screen.jsonPrimitive.content.also { require(it.length in 1..65536) })
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
            check(bounds.outMimeType == "image/png" && bounds.outWidth == 512 && bounds.outHeight == 512)
            val image = requireNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
            val argb = IntArray(512 * 512)
            try { image.getPixels(argb, 0, 512, 0, 0, 512, 512) } finally { image.recycle() }
            val luma = ByteArray(argb.size) { argb[it].toByte() }
            result = scan.read(requireNotNull(decoder.decode(luma, 512, 512)))
        }
        requireNotNull(result)
    }
}

internal fun responseScreens(invitation: String, response: String) =
    renderScreens("responseScreens", invitationQrFrames(response, invitation))

internal fun invitationScreens(invitation: String) =
    renderScreens("invitationScreens", invitationQrFrames(invitation))

private fun renderScreens(key: String, frames: List<String>): JsonObject = buildJsonObject {
    put(key, buildJsonArray {
        for (text in frames) {
            val image = requireNotNull(encodeQrBitmap(text, 512))
            try {
                val out = ByteArrayOutputStream()
                check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
                add(Base64.getEncoder().encodeToString(out.toByteArray()))
            } finally { image.recycle() }
        }
    })
}
