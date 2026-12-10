package com.omnix.assistant.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

interface NetworkMonitor {
    val isOnline: Flow<Boolean>
    fun isCurrentlyOnline(): Boolean
}

@Singleton
class LiveNetworkMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) : NetworkMonitor {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /**
     * Следим только за сетью по умолчанию: колбэки по всем сетям сразу (Wi-Fi и мобильная)
     * перетирали общее состояние тем, что случилось с неактивной сетью.
     */
    override val isOnline: Flow<Boolean> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(isCurrentlyOnline())
            }

            override fun onLost(network: Network) {
                trySend(isCurrentlyOnline())
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                trySend(usable(networkCapabilities))
            }
        }

        connectivityManager?.registerDefaultNetworkCallback(callback)

        // Send initial value immediately
        trySend(isCurrentlyOnline())

        awaitClose {
            connectivityManager?.unregisterNetworkCallback(callback)
        }
    }.distinctUntilChanged()

    override fun isCurrentlyOnline(): Boolean {
        val activeNetwork = connectivityManager?.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        return usable(capabilities)
    }

    private fun usable(capabilities: NetworkCapabilities): Boolean = usable(
        hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        captivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
    )

    internal companion object {
        /**
         * Сеть годится для облака, если у неё есть интернет и она не заперта страницей входа
         * (captive portal). Проверку Google (VALIDATED) не требуем: там, где connectivitycheck
         * недоступен, Android помечает рабочую сеть «без интернета», и OMNIX зря уходил
         * в офлайн. Если сети на самом деле нет, запросы упрутся в свои таймауты.
         */
        fun usable(hasInternet: Boolean, captivePortal: Boolean): Boolean =
            hasInternet && !captivePortal
    }
}
