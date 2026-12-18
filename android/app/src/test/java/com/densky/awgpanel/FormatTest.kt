package com.densky.awgpanel

import com.densky.awgpanel.util.formatBytes
import com.densky.awgpanel.util.formatRate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers must read exactly as they do on the panel's page (`fmt` and `setRate` in awg_panel.py). */
class FormatTest {
    @Test
    fun `bytes are shown with one decimal from KB on`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 KB", formatBytes(1024))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("1.5 MB", formatBytes(1536L * 1024))
        assertEquals("1.5 GB", formatBytes(1536L * 1024 * 1024))
        assertEquals("3.0 TB", formatBytes(3L * 1024 * 1024 * 1024 * 1024))
        // Terabytes are the last unit, as on the page (`fmt` in awg_panel.py).
        assertEquals("1024.0 TB", formatBytes(1024L * 1024 * 1024 * 1024 * 1024))
    }

    @Test
    fun `a counter never shows below zero`() {
        assertEquals("0 B", formatBytes(-5))
    }

    @Test
    fun `a decimal point whatever the phone's locale`() {
        val locale = Locale.getDefault()
        try {
            // A Russian or German locale would make it "1,5 GB": the page always shows a dot.
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.5 GB", formatBytes(1536L * 1024 * 1024))
            assertEquals("+2.3 MB/с", formatRate(2_400_000))
        } finally {
            Locale.setDefault(locale)
        }
    }

    @Test
    fun `speeds are shown from 50 bytes per second on and are a dash below`() {
        assertEquals("—", formatRate(0))
        assertEquals("—", formatRate(49))
        assertEquals("+50 B/с", formatRate(50))
        assertEquals("+878.9 KB/с", formatRate(900_000))
        assertEquals("+2.3 MB/с", formatRate(2_400_000))
        assertEquals("+781.3 KB/с", formatRate(800_000))
    }
}
