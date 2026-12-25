package com.omnix.assistant.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Идёт ли интернет телефона через VPN. Музыка отвечает только внутри страны, поэтому с включённым
 * VPN она часто недоступна, а обойти его приложение не может: это запрещает сам VPN.
 */
fun Context.isVpnOn(): Boolean {
    val connectivity = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val network = connectivity.activeNetwork ?: return false
    return connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
}
