package com.densky.awgpanel

import com.densky.awgpanel.util.qrMatrix
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The QR code is drawn on the phone from the config's text: it must still read back as that text. */
class QrTest {
    @Test
    fun `a client config reads back from the code unchanged`() {
        val matrix = qrMatrix(CONFIG)
        assertTrue(matrix.width == matrix.height)
        assertEquals(CONFIG, decode(matrix))
    }

    @Test
    fun `a config takes a code that still fits on a phone screen`() {
        // About 350 bytes is version 12: 65 modules plus the quiet zone, some 4dp a module on a narrow phone.
        assertTrue(qrMatrix(CONFIG).width <= 73)
    }

    @Test
    fun `the code keeps its quiet zone`() {
        val matrix = qrMatrix(CONFIG)
        for (x in 0 until matrix.width) {
            assertFalse("quiet zone at the top", matrix.get(x, 0))
            assertFalse("quiet zone at the bottom", matrix.get(x, matrix.height - 1))
        }
        for (y in 0 until matrix.height) {
            assertFalse("quiet zone at the left", matrix.get(0, y))
            assertFalse("quiet zone at the right", matrix.get(matrix.width - 1, y))
        }
    }

    @Test
    fun `the finder patterns are in their corners`() {
        val matrix = qrMatrix(CONFIG)
        // Seven modules of a finder pattern: its black frame and its 3×3 black eye.
        assertTrue(matrix.get(2, 2) && matrix.get(8, 2) && matrix.get(2, 8))
        assertTrue(matrix.get(4, 4) && matrix.get(5, 5) && matrix.get(6, 6))
        assertTrue(matrix.get(matrix.width - 3, 2) && matrix.get(2, matrix.height - 3))
    }

    @Test
    fun `a text with non-ASCII characters keeps them`() {
        val text = "Конфиг клиента «ноутбук» — ✓"
        assertEquals(text, decode(qrMatrix(text)))
    }

    /**
     * Reads the code back the way a camera app would: black and white pixels into the reader.
     * The matrix is drawn several pixels per module, as it will be on the screen: a reader does
     * not find a code that is one pixel per module.
     */
    private fun decode(matrix: BitMatrix): String {
        val side = matrix.width * PIXELS_PER_MODULE
        val pixels = IntArray(side * side)
        for (y in 0 until side) {
            for (x in 0 until side) {
                pixels[y * side + x] =
                    if (matrix.get(x / PIXELS_PER_MODULE, y / PIXELS_PER_MODULE)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        val source = RGBLuminanceSource(side, side, pixels)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    private companion object {
        const val PIXELS_PER_MODULE = 8
        /** A config as the panel builds it for a client: about 350 bytes with keys of a real length. */
        val CONFIG = """
            [Interface]
            PrivateKey = hJ3tKQx9vPzLmW8nRcYd5aFbE2gT7uXsN1oB4iC6VfA=
            Address = 10.8.0.2/24
            DNS = 1.1.1.1, 8.8.8.8
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 15
            S2 = 15
            H1 = 1234567891
            H2 = 1471930578
            H3 = 1937485262
            H4 = 1000000007

            [Peer]
            PublicKey = qW8eR2tY5uI9oP3aS6dF1gH4jK7lZ0xCvB2nM5qRsE=
            PresharedKey = aB3cD5eF7gH9jK1lM3nP6qR8sT0uV2wXyZ4=
            AllowedIPs = 0.0.0.0/0
            PersistentKeepalive = 25
            Endpoint = vpn.example.com:51820
        """.trimIndent()
    }
}
