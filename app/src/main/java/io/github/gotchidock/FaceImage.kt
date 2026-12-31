package io.github.gotchidock

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** The Pi's screen. When [ink] is true the bitmap is a mask to be tinted; otherwise it has its own colours. */
class FaceImage(val bitmap: Bitmap, val ink: Boolean)

object FaceDecoder {
    const val MAX_BYTES = 512 * 1024
    const val MAX_SIDE = 1024
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

    /** Width and height from the header, or null if this is not a PNG of acceptable size. */
    fun size(png: ByteArray): Pair<Int, Int>? {
        if (png.size !in 33..MAX_BYTES || !SIGNATURE.indices.all { png[it] == SIGNATURE[it] }) return null
        if (String(png, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        fun int(at: Int) = (0..3).fold(0L) { n, i -> (n shl 8) or (png[at + i].toLong() and 0xff) }
        val width = int(16)
        val height = int(20)
        return if (width in 1..MAX_SIDE && height in 1..MAX_SIDE) width.toInt() to height.toInt() else null
    }

    fun decode(png: ByteArray): FaceImage? {
        val size = size(png) ?: return null
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return null
        if (bitmap.width != size.first || bitmap.height != size.second) return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val mask = mask(pixels) ?: return FaceImage(bitmap, ink = false)
        return FaceImage(Bitmap.createBitmap(mask, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888), ink = true)
    }

    /** For a two-colour black and white screen: opaque where the drawing is, clear elsewhere. */
    fun mask(pixels: IntArray): IntArray? {
        var dark = 0
        for (p in pixels) {
            val r = p shr 16 and 0xff
            if (r != (p shr 8 and 0xff) || r != (p and 0xff) || r in 32..223) return null
            if (r < 128) dark++
        }
        val inkIsDark = dark * 2 <= pixels.size
        return IntArray(pixels.size) { if ((pixels[it] and 0xff < 128) == inkIsDark) 0xff shl 24 else 0 }
    }
}
