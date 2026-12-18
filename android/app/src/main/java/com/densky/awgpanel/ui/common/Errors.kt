package com.densky.awgpanel.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.densky.awgpanel.R
import com.densky.awgpanel.data.PanelException

/**
 * What to say when the panel could not be reached (docs/android-client.md, 3.8).
 *
 * With no tunnel up, no answer can mean one thing only: the panel lives inside the VPN. The
 * demo server at 127.0.0.1 is the exception, it is reached over adb reverse without any VPN.
 */
@Composable
fun failureText(error: Throwable, behindVpn: Boolean, loopback: Boolean): String {
    val fallback = stringResource(R.string.clients_error_default)
    return if (error is PanelException.Unreachable && !behindVpn && !loopback) {
        stringResource(R.string.clients_vpn_required)
    } else {
        error.message ?: fallback
    }
}

/** A failure in the middle of the screen, with whatever can be done about it. */
@Composable
fun FailurePane(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(message, textAlign = TextAlign.Center)
        if (onRetry != null || onSettings != null) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onSettings?.let { OutlinedButton(onClick = it) { Text(stringResource(R.string.clients_open_settings)) } }
                onRetry?.let { Button(onClick = it) { Text(stringResource(R.string.retry)) } }
            }
        }
    }
}
