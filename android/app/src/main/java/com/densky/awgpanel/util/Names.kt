package com.densky.awgpanel.util

private val clientName = Regex("^[A-Za-z0-9_-]{1,32}$")

/**
 * The panel's own rule (`NAME_RE` in awg_panel.py). Checked before the request is sent, so
 * the user learns about a bad name at once instead of after a round trip.
 */
fun isValidClientName(name: String): Boolean = clientName.matches(name)
