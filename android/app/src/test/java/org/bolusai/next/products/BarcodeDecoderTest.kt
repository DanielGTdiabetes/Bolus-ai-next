package org.bolusai.next.products

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.bolusai.products.CodeRead
import org.bolusai.products.ProductCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ADR 0117: the decoder on barcodes ZXing draws, in the frames a camera gives. No camera and no image file. */
class BarcodeDecoderTest {
    private val width = 640
    private val height = 480

    private fun frame(text: String, format: BarcodeFormat): LumaFrame {
        val bars = MultiFormatWriter().encode(text, format, 420, 160)
        val bytes = ByteArray(width * height) { LIGHT }
        for (y in 0 until bars.height) for (x in 0 until bars.width) {
            if (bars.get(x, y)) bytes[(y + 150) * width + x + (width - bars.width) / 2] = DARK
        }
        return LumaFrame(bytes, width, height)
    }

    private fun read(frame: LumaFrame) = (BarcodeDecoder().decode(frame) as? CodeRead.Valid)?.code?.text

    @Test fun theFourSymbologiesAreRead() {
        assertEquals("3017620422003", read(frame("3017620422003", BarcodeFormat.EAN_13)))
        assertEquals("96385074", read(frame("96385074", BarcodeFormat.EAN_8)))
        assertEquals("0049000006346", read(frame("049000006346", BarcodeFormat.UPC_A)))
        assertEquals("0012345000065", read(frame("01234565", BarcodeFormat.UPC_E)))
    }

    @Test fun aPhoneHeldUprightOrUpsideDownReadsToo() {
        val frame = frame("3017620422003", BarcodeFormat.EAN_13)
        assertEquals("3017620422003", read(frame.turned()))
        assertEquals("3017620422003", read(frame.turned().turned()))
        assertEquals("3017620422003", read(frame.turned().turned().turned()))
    }

    @Test fun aFrameWithoutABarcodeOfAProductGivesNothing() {
        assertNull(BarcodeDecoder().decode(LumaFrame(ByteArray(width * height) { LIGHT }, width, height)))
        assertNull(BarcodeDecoder().decode(frame("ABC-123", BarcodeFormat.CODE_128)))
    }

    @Test fun whatIsTypedAndWhatIsReadAreTheSameProduct() {
        assertEquals(ProductCodes.typed("049000006346"), BarcodeDecoder().decode(frame("049000006346", BarcodeFormat.UPC_A)))
    }

    private companion object {
        const val LIGHT: Byte = 0xE0.toByte()
        const val DARK: Byte = 0x20
    }
}
