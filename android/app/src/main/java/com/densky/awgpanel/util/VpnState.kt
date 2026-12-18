package com.densky.awgpanel.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Whether the phone's default network is a VPN, i.e. whether this app's traffic goes through the tunnel. */
fun Context.isBehindVpn(): Boolean {
    val cm = getSystemService(ConnectivityManager::class.java)
    val network = cm.activeNetwork ?: return false
    val capabilities = cm.getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}

/** The same, re-evaluated every time the default network changes: the VPN comes up or drops. */
fun Context.vpnState(): Flow<Boolean> = callbackFlow {
    val cm = getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            trySend(networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }

        override fun onLost(network: Network) {
            trySend(isBehindVpn())
        }
    }
    trySend(isBehindVpn())
    cm.registerDefaultNetworkCallback(callback)
    awaitClose { cm.unregisterNetworkCallback(callback) }
}

/** [vpnState] for a composable: live as long as the screen is, stopped with it. */
@Composable
fun rememberBehindVpn(): Boolean {
    val context = LocalContext.current
    val initial = remember(context) { context.isBehindVpn() }
    val state = remember(context) { context.vpnState() }
    return state.collectAsStateWithLifecycle(initialValue = initial).value
}
