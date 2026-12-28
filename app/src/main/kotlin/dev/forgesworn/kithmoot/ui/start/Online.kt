package dev.forgesworn.kithmoot.ui.start

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode

/**
 * Whether the phone has a network, as the web's `navigator.onLine` says it: any default network that
 * reaches the internet. It follows the default network the way the call listener does, with no
 * library and no reach for validation, which lags a new connection by seconds.
 */
@Composable
internal fun rememberOnline(): Boolean {
    if (LocalInspectionMode.current) return true
    val manager = LocalContext.current.getSystemService(ConnectivityManager::class.java) ?: return true
    var online by remember(manager) { mutableStateOf(manager.getNetworkCapabilities(manager.activeNetwork).reachesInternet()) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { online = capabilities.reachesInternet() }
            override fun onLost(network: Network) { online = false }
        }
        val registered = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        onDispose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
    }
    return online
}

internal fun NetworkCapabilities?.reachesInternet() = this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
