package org.bolusai.next.products

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.oned.MultiFormatUPCEANReader
import org.bolusai.products.CodeRead
import org.bolusai.products.ProductCodes

/** The brightness of one camera frame, tightly packed by rows. Memory only: it is read and dropped. */
internal class LumaFrame(val bytes: ByteArray, val width: Int, val height: Int) {
    init { require(bytes.size == width * height) }

    /** A quarter turn: the sensor of a phone held upright sees the bars lying down. */
    fun turned(): LumaFrame {
        val out = ByteArray(bytes.size)
        for (y in 0 until height) for (x in 0 until width) out[x * height + (height - 1 - y)] = bytes[y * width + x]
        return LumaFrame(out, height, width)
    }
}

/** ADR 0117: EAN-13, EAN-8, UPC-A and UPC-E of a frame with ZXing, on the phone and without a content provider. */
internal class BarcodeDecoder {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13, BarcodeFormat.UPC_A, BarcodeFormat.EAN_8, BarcodeFormat.UPC_E),
        DecodeHintType.TRY_HARDER to true)
    private val reader = MultiFormatUPCEANReader(hints)

    /** Null when the frame has no readable barcode, in either direction. */
    fun decode(frame: LumaFrame): CodeRead? = read(frame) ?: read(frame.turned())

    private fun read(frame: LumaFrame): CodeRead? {
        val source = PlanarYUVLuminanceSource(frame.bytes, frame.width, frame.height, 0, 0, frame.width, frame.height, false)
        return try {
            val result = reader.decode(BinaryBitmap(HybridBinarizer(source)), hints)
            ProductCodes.scanned(result.text, upcE = result.barcodeFormat == BarcodeFormat.UPC_E)
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
