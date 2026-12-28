package com.omnix.assistant.core.network.road

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.network.EmbeddedIpDns
import com.omnix.assistant.core.network.readUtf8Bounded
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Сеть, которой пользуется сам поиск пути. */
interface RoadNet {
    /** Отвечает ли сервер OMNIX: напрямую или через открытый путь. */
    suspend fun answers(entrance: RoadEntrance?): Boolean

    /** Содержимое подписки или null. */
    suspend fun subscription(url: String): String?

    /** [action] вызывается, когда телефон перешёл в другую сеть. */
    fun onNetworkChange(action: () -> Unit)
}

@Singleton
class LiveRoadNet @Inject constructor(@ApplicationContext private val context: Context) : RoadNet {

    // Соединения не копятся: проверяется именно новое.
    private val client = OkHttpClient.Builder()
        .connectionPool(noPool())
        .retryOnConnectionFailure(false)
        .followSslRedirects(false)
        .build()

    private val direct = client.newBuilder()
        .dns(EmbeddedIpDns)
        .callTimeout(DIRECT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val list = client.newBuilder()
        .dns(ListDns)
        .retryOnConnectionFailure(true)
        .callTimeout(LIST_SECONDS, TimeUnit.SECONDS)
        .build()

    override suspend fun answers(entrance: RoadEntrance?): Boolean {
        // Своя копилка соединений: иначе запрос мог бы уйти по прямому соединению, которое ещё проверяется.
        val client = if (entrance == null) direct else direct.newBuilder()
            .connectionPool(noPool())
            .socketFactory(RoadSocketFactory(OneWay(RoadWay.Through(entrance))))
            .callTimeout(THROUGH_SECONDS, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url("${AppConstants.OMNIX_API_BASE_URL}/v1/health").build()
        return client.newCall(request).answer { it.isSuccessful } ?: false
    }

    override suspend fun subscription(url: String): String? {
        val request = try {
            Request.Builder().url(url).header("User-Agent", "OMNIX").build()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return list.newCall(request).answer { response ->
            response.body?.takeIf { response.isSuccessful }?.readUtf8Bounded(MAX_LIST_BYTES)
        }
    }

    override fun onNetworkChange(action: () -> Unit) {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = connectivity.activeNetwork

            override fun onAvailable(network: Network) {
                if (network == last) return
                last = network
                action()
            }
        })
    }

    private fun noPool() = ConnectionPool(0, 1, TimeUnit.SECONDS)

    private suspend fun <T> Call.answer(read: (Response) -> T): T? = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

            override fun onResponse(call: Call, response: Response) {
                val value = try {
                    response.use(read)
                } catch (_: IOException) {
                    null
                }
                continuation.resume(value)
            }
        })
    }

    /**
     * Список серверов лежит на Firebase. Туркменские роутеры отвечают на такие имена своим адресом
     * (127.0.0.1), поэтому подменённые ответы отбрасываются, а настоящий адрес Firebase известен заранее.
     */
    internal object ListDns : Dns {
        private val FIREBASE = byteArrayOf(199.toByte(), 36, 158.toByte(), 100)

        override fun lookup(hostname: String): List<InetAddress> {
            val firebase = hostname.endsWith(".firebaseapp.com") || hostname.endsWith(".web.app")
            val found = try {
                Dns.SYSTEM.lookup(hostname).filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
            } catch (_: UnknownHostException) {
                emptyList()
            }
            val known = if (firebase) listOf(InetAddress.getByAddress(hostname, FIREBASE)) else emptyList()
            return (known + found).distinct().ifEmpty { throw UnknownHostException(hostname) }
        }
    }

    private companion object {
        const val DIRECT_SECONDS = 5L
        /** Медленный сервер лучше никакого: 28.12 ответ через живой шёл до 11 секунд. */
        const val THROUGH_SECONDS = 15L
        const val LIST_SECONDS = 10L
        const val MAX_LIST_BYTES = 256L * 1024
    }
}
