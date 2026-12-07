package com.kai.assistant.arenahub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream

/** Encode gallery/camera stills as compact JPEG base64 for Arena Hub refs. */
object ArenaRefEncoder {
    private const val MAX_EDGE = 1280
    private const val MAX_BYTES = 900_000

    fun encodeImage(context: Context, uri: Uri, index: Int): ArenaRefUpload? {
        return runCatching {
            val resolver = context.contentResolver
            val mime = resolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val original = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return null
            val scaled = scaleDown(original)
            if (scaled !== original) original.recycle()
            val jpeg = compress(scaled)
            scaled.recycle()
            if (jpeg.isEmpty() || jpeg.size > MAX_BYTES * 2) return null
            val name = "ref-${index + 1}.jpg"
            ArenaRefUpload(
                name = name,
                mime = if (mime == "image/png") "image/jpeg" else mime,
                dataBase64 = Base64.encodeToString(jpeg, Base64.NO_WRAP),
            )
        }.getOrNull()
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAX_EDGE) return bitmap
        val scale = MAX_EDGE.toFloat() / longest.toFloat()
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun compress(bitmap: Bitmap): ByteArray {
        var quality = 85
        var bytes: ByteArray
        do {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            quality -= 10
        } while (bytes.size > MAX_BYTES && quality >= 45)
        return bytes
    }
}
