package dev.moneylog.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.File
import java.util.UUID

/** Receipt photos: shrunk copies in the app's own storage, named like the original app's. */
object Photos {
    private const val MAX_SIDE = 2048
    private const val QUALITY = 85

    /** Saves a copy of [source] into [dir] and returns its file name. */
    fun save(context: Context, source: Uri, dir: File): String {
        // ImageDecoder applies the EXIF rotation by itself.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val side = maxOf(info.size.width, info.size.height)
            if (side > MAX_SIDE) {
                val scale = MAX_SIDE.toFloat() / side
                decoder.setTargetSize(
                    maxOf(1, (info.size.width * scale).toInt()),
                    maxOf(1, (info.size.height * scale).toInt()),
                )
            }
        }
        val name = "photo_${UUID.randomUUID()}.jpg"
        val target = File(dir, name)
        try {
            target.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) throw DataError("cannot encode photo")
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        } finally {
            bitmap.recycle()
        }
        return name
    }

    /** A bitmap no larger than roughly [side] pixels, or null when the file is unreadable. */
    fun load(file: File, side: Int): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
