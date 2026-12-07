package org.bolusai.next.mealphoto

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.core.graphics.scale
import org.bolusai.mealphoto.ImageMediaType
import org.bolusai.mealphoto.PlatePhoto
import java.io.ByteArrayOutputStream
import java.io.IOException

/** A photo ready to send, or why there is none. Stable codes; nothing here touches the network. */
internal sealed interface PreparedPhoto {
    data class Ready(val photo: PlatePhoto, val width: Int, val height: Int) : PreparedPhoto
    data class Failed(val code: String) : PreparedPhoto
}

/**
 * Prepares the photo the user picked (ADR 0062): decodes it with the longest side at most [MAX_EDGE] and encodes it as
 * JPEG, all in memory. Nothing is written to storage, and the location and the rest of the original metadata are not
 * sent: the new JPEG carries none.
 *
 * From Android 9 the platform decoder applies the camera's orientation; on Android 8 the photo is sent as stored,
 * which can leave it turned (ADR 0062 records this limit instead of adding a library for the orientation tag).
 */
internal object PlatePhotos {
    /** Technical limits of the image sent, not clinical: the providers' recommended size for a vision request. */
    const val MAX_EDGE = 1568
    const val JPEG_QUALITY = 85
    const val UNREADABLE = "photo.image.unreadable"

    fun prepare(resolver: ContentResolver, uri: Uri): PreparedPhoto = try {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decode(resolver, uri) else legacyDecode(resolver, uri)
        if (decoded == null) PreparedPhoto.Failed(UNREADABLE) else encode(decoded)
    } catch (_: IOException) {
        PreparedPhoto.Failed(UNREADABLE)
    } catch (_: SecurityException) {
        PreparedPhoto.Failed(UNREADABLE)
    } catch (_: IllegalArgumentException) {
        PreparedPhoto.Failed(UNREADABLE)
    } catch (_: OutOfMemoryError) {
        PreparedPhoto.Failed(UNREADABLE)
    }

    private fun decode(resolver: ContentResolver, uri: Uri): Bitmap? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null
        else ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val (width, height) = scaled(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private fun legacyDecode(resolver: ContentResolver, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val sampled = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val (width, height) = scaled(sampled.width, sampled.height)
        if (width == sampled.width && height == sampled.height) return sampled
        return sampled.scale(width, height).also { if (it !== sampled) sampled.recycle() }
    }

    /** Largest power of two that keeps the decoded image at least [MAX_EDGE] on its longest side. */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= MAX_EDGE) sample *= 2
        return sample
    }

    /** Width and height after scaling the longest side down to [MAX_EDGE]; never enlarged. */
    fun scaled(width: Int, height: Int): Pair<Int, Int> {
        val longest = maxOf(width, height)
        if (longest <= MAX_EDGE) return width to height
        return maxOf(1, width * MAX_EDGE / longest) to maxOf(1, height * MAX_EDGE / longest)
    }

    /**
     * ADR 0094: a photo taken by the camera of Escanear, already in memory. It is scaled to [MAX_EDGE], turned upright
     * by [rotationDegrees] (what the camera reports for the sensor) and encoded like a picked photo. [image] is
     * recycled; nothing is written to storage.
     */
    fun fromCapture(image: Bitmap, rotationDegrees: Int): PreparedPhoto = try {
        val (width, height) = scaled(image.width, image.height)
        val small = if (width == image.width && height == image.height) image else image.scale(width, height)
        if (small !== image) image.recycle()
        val upright = if (rotationDegrees % 360 == 0) small else {
            val matrix = android.graphics.Matrix().apply { postRotate(rotationDegrees.toFloat()) }
            Bitmap.createBitmap(small, 0, 0, small.width, small.height, matrix, true).also { if (it !== small) small.recycle() }
        }
        encode(upright)
    } catch (_: IllegalArgumentException) {
        PreparedPhoto.Failed(UNREADABLE)
    } catch (_: OutOfMemoryError) {
        PreparedPhoto.Failed(UNREADABLE)
    }

    private fun encode(image: Bitmap): PreparedPhoto {
        val size = image.width to image.height
        val out = ByteArrayOutputStream()
        val written = image.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        image.recycle()
        if (!written || out.size() == 0) return PreparedPhoto.Failed(UNREADABLE)
        return PreparedPhoto.Ready(PlatePhoto(out.toByteArray(), ImageMediaType.JPEG), size.first, size.second)
    }
}
