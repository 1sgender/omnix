package com.omnix.assistant.agent.station

import com.omnix.assistant.agent.pc.AndroidPcNetwork
import com.omnix.assistant.agent.pc.PcNetwork
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton

/** Колонка с открытыми настройками (программа YaJarvis), найденная в сети. */
data class FoundStation(val host: String, val port: Int)

/** Домашняя сеть (за интерфейсом — для JVM-тестов). Все вызовы блокирующие. */
interface StationNetwork {
    /** @throws IOException по этому адресу не отвечают. */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket

    /** Адреса домашней сети, среди которых ищем колонку. */
    fun neighbours(): List<String>
}

@Singleton
class AndroidStationNetwork @Inject constructor(private val home: AndroidPcNetwork) : StationNetwork {

    override fun connect(host: String, port: Int, timeoutMs: Int): Socket = home.connect(host, port, timeoutMs)

    override fun neighbours(): List<String> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // Wi-Fi, раздача с телефона и кабель. Мобильную сеть и VPN не обходим: колонки там нет.
            .filter { it.isUp && !it.isLoopback && HOME_INTERFACE.containsMatchIn(it.name) }
            .flatMap { it.interfaceAddresses }
            .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
            .filter(PcNetwork::isHomeAddress)
            .flatMap(::neighboursOf)
            .distinct()
    } catch (_: IOException) {
        emptyList()
    }

    private companion object {
        val HOME_INTERFACE = Regex("^(s?wlan|ap|softap|eth)\\d")
    }
}

/** Соседи по домашней сети: роутеры раздают адреса, у которых различается только последнее число. */
internal fun neighboursOf(own: String): List<String> {
    val start = own.substringBeforeLast('.')
    return (1..254).map { "$start.$it" }.filter { it != own }
}

/** Ищет колонку: телефон стучится к соседям по домашней сети и узнаёт её по ответу. */
class StationFinder(private val network: StationNetwork, private val io: CoroutineDispatcher) {

    suspend fun find(): List<FoundStation> = withContext(io) {
        network.neighbours().map { host -> async { probe(host, SCAN_TIMEOUT_MS) } }.awaitAll().filterNotNull()
    }

    /** Колонка по адресу, который ввёл человек. */
    suspend fun at(host: String): FoundStation? = withContext(io) { probe(host, ADDRESS_TIMEOUT_MS) }

    private fun probe(host: String, timeoutMs: Int): FoundStation? {
        for (port in PORTS) {
            try {
                network.connect(host, port, timeoutMs).use { socket ->
                    socket.soTimeout = ANSWER_TIMEOUT_MS
                    val reply = PanelHttp.exchange(socket, "$host:$port", "GET", "/healthz")
                    if (reply.status == 200 && reply.body.text("boot_id").isNotEmpty()) return FoundStation(host, port)
                }
            } catch (_: ConnectException) {
                // Устройство есть, но этот порт закрыт: пробуем следующий.
            } catch (_: IOException) {
                if (timeoutMs == SCAN_TIMEOUT_MS) return null
            }
        }
        return null
    }

    companion object {
        /** 8080 бывает занят прошивкой колонки, тогда YaJarvis берёт следующий. */
        val PORTS = listOf(8080, 8088, 8081, 8090)

        /** Столько адресов проверяется одновременно: вся сеть примерно за пять секунд. */
        const val PARALLEL = 48
        private const val SCAN_TIMEOUT_MS = 600
        private const val ADDRESS_TIMEOUT_MS = 1_500
        private const val ANSWER_TIMEOUT_MS = 2_500
    }
}
