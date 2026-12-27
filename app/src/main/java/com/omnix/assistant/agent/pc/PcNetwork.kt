package com.omnix.assistant.agent.pc

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import javax.inject.Inject
import javax.inject.Singleton

/** Компьютер с запущенной программой OMNIX, найденный в сети. */
data class FoundPc(val id: String, val name: String, val host: String, val port: Int)

/** Домашняя сеть (за интерфейсом — для JVM-тестов). Все вызовы блокирующие. */
interface PcNetwork {
    /** @throws IOException компьютер не отвечает. */
    fun connect(host: String, port: Int): Socket

    fun discover(): List<FoundPc>

    companion object {
        const val PORT = 47_610

        private val PRIVATE = Regex("(?:10|127|192\\.168|169\\.254|172\\.(?:1[6-9]|2\\d|3[01]))(?:\\.\\d{1,3}){1,3}")

        /** «192.168.1.5» — адрес в домашней сети; адреса из интернета не принимаются. */
        fun isHomeAddress(text: String): Boolean {
            val parts = text.trim().split('.')
            return parts.size == 4 && parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true } && PRIVATE.matches(text.trim())
        }
    }
}

@Singleton
class AndroidPcNetwork @Inject constructor(@ApplicationContext private val context: Context) : PcNetwork {

    private val connectivity: ConnectivityManager? get() = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Wi-Fi телефона, минуя VPN: включённый VPN уводит в туннель и домашние адреса.
     * Если VPN обход запрещает, остаётся обычный путь.
     */
    @Suppress("DEPRECATION")
    private fun homeNetworks(): List<Network> = connectivity?.run {
        allNetworks.filter { network ->
            val caps = getNetworkCapabilities(network) ?: return@filter false
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }.orEmpty()

    override fun connect(host: String, port: Int): Socket = connect(host, port, CONNECT_TIMEOUT_MS)

    /** [timeoutMs] — сколько ждать на каждом пути: через Wi-Fi и обычном. */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        var problem: IOException? = null
        for (network in homeNetworks() + null) {
            val socket = Socket()
            try {
                network?.bindSocket(socket)
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.tcpNoDelay = true
                return socket
            } catch (e: IOException) {
                socket.close()
                problem = problem ?: e
            }
        }
        throw problem ?: IOException("no network")
    }

    override fun discover(): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        for (network in homeNetworks() + null) {
            try {
                DatagramSocket().use { socket ->
                    network?.bindSocket(socket)
                    ask(socket).forEach { found.putIfAbsent(it.id, it) }
                }
            } catch (_: IOException) {
                // Этим путём сеть недоступна (VPN, нет Wi-Fi) — пробуем следующий.
            }
            if (found.isNotEmpty()) break
        }
        return found.values.toList()
    }

    private fun ask(socket: DatagramSocket): List<FoundPc> {
        val question = buildJsonObject { put("omnix", "pc?") }.toString().toByteArray()
        socket.broadcast = true
        val targets = broadcastAddresses()
        val found = ArrayList<FoundPc>()
        val deadline = System.nanoTime() + DISCOVER_MS * NANOS
        // Широковещательный пакет по Wi-Fi теряется чаще обычного — спрашиваем несколько раз.
        repeat(ATTEMPTS) { attempt ->
            for (target in targets) {
                try {
                    socket.send(DatagramPacket(question, question.size, target, PcNetwork.PORT))
                } catch (_: IOException) {
                    // У этого интерфейса нет широковещания.
                }
            }
            val until = deadline - (ATTEMPTS - 1 - attempt) * DISCOVER_MS * NANOS / ATTEMPTS
            while (true) {
                val left = (until - System.nanoTime()) / NANOS
                if (left <= 0) break
                socket.soTimeout = left.toInt()
                val packet = DatagramPacket(ByteArray(MAX_PACKET), MAX_PACKET)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                parseAnswer(packet)?.let(found::add)
            }
            if (found.isNotEmpty()) return found.distinctBy { it.id }
        }
        return found
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val own = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { it.broadcast }
        return (own + InetAddress.getByAddress(ByteArray(4) { -1 })).distinct()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 1_500
        const val DISCOVER_MS = 1_800L
        const val ATTEMPTS = 3
        const val NANOS = 1_000_000L
        const val MAX_PACKET = 512
    }
}

/** Ответ «я здесь» от программы на ПК; чужие пакеты — null. */
internal fun parseAnswer(packet: DatagramPacket): FoundPc? {
    val json = try {
        PcFrames.parse(packet.data.copyOf(packet.length))
    } catch (_: IOException) {
        return null
    }
    val host = packet.address?.hostAddress ?: return null
    if (json.text("omnix") != "pc" || !PcNetwork.isHomeAddress(host)) return null
    val port = json["port"]?.jsonPrimitive?.intOrNull?.takeIf { it in 1..65_535 } ?: return null
    return FoundPc(json.text("id") ?: return null, json.text("name").orEmpty().take(60), host, port)
}
