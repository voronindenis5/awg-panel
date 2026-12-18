package com.densky.awgpanel.util

import java.util.Locale

private val units = arrayOf("B", "KB", "MB", "GB", "TB")

/** From this speed on the panel shows a number instead of a dash (bytes per second). */
const val RATE_FLOOR = 50L

/**
 * A size in bytes the way the panel's page shows it: base 1024, one decimal from KB on.
 * A dot is always the decimal separator, whatever the phone's locale, as on the page.
 */
fun formatBytes(bytes: Long): String {
    var value = bytes.coerceAtLeast(0L).toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val number = if (unit == 0) "%.0f".format(Locale.ROOT, value) else "%.1f".format(Locale.ROOT, value)
    return "$number ${units[unit]}"
}

/** Current speed as the page shows it: `+1.2 MB/с` from [RATE_FLOOR] on, a dash below. */
fun formatRate(bytesPerSecond: Long): String =
    if (bytesPerSecond >= RATE_FLOOR) "+${formatBytes(bytesPerSecond)}/с" else "—"
