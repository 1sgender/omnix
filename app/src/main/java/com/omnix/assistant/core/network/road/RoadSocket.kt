package com.omnix.assistant.core.network.road

import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.network.EmbeddedIpDns
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.DataInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** Как сейчас добраться до сервера OMNIX. */
sealed interface RoadWay {
    object Direct : RoadWay

    /** Через сервер VPN: ему видно только, что телефон обращается к OMNIX, содержимое зашифровано. */
    class Through(val entrance: RoadEntrance) : RoadWay

    /** Не отвечает ни прямая дорога, ни один из серверов. */
    object Closed : RoadWay
}

/** Что соединению нужно знать о пути. */
interface RoadGuide {
    /** Есть ли другой путь, кроме прямого. */
    val helps: Boolean

    /** Путь для нового соединения. Пока он ищется, ждёт; null — выбирать не из чего, соединяться напрямую. */
    fun way(abandoned: () -> Boolean): RoadWay?

    fun connected(socket: Socket)

    /** Новое соединение этим путём не открылось. */
    fun failed(way: RoadWay)

    /** Запрос оборвался на уже открытом соединении: путь надо проверить. */
    fun doubt()
}

/** Путь уже выбран: так его проверяют перед тем, как пустить по нему вопросы. */
internal class OneWay(private val way: RoadWay) : RoadGuide {
    override val helps get() = true
    override fun way(abandoned: () -> Boolean) = way
    override fun connected(socket: Socket) = Unit
    override fun failed(way: RoadWay) = Unit
    override fun doubt() = Unit
}

/**
 * Общий путь приложения. Клиентов OkHttp несколько, и часть создаётся раньше, чем он появится, поэтому
 * они знают только это место. Пока здесь пусто, все соединения прямые.
 */
internal object SharedRoad : RoadGuide {
    @Volatile
    var find: (() -> RoadGuide)? = null

    private val road: RoadGuide? get() = find?.invoke()

    override val helps: Boolean get() = road?.helps == true
    override fun way(abandoned: () -> Boolean): RoadWay? = road?.way(abandoned)
    override fun connected(socket: Socket) = road?.connected(socket) ?: Unit
    override fun failed(way: RoadWay) = road?.failed(way) ?: Unit
    override fun doubt() = road?.doubt() ?: Unit
}

/** Имена сервера OMNIX: только соединения с ними могут идти в обход. */
private val OMNIX_HOSTS: Set<String> by lazy {
    listOf(AppConstants.OMNIX_API_BASE_URL, AppConstants.OMNIX_LICENSE_BASE_URL)
        .mapNotNull { it.toHttpUrlOrNull() }
        .filter { it.isHttps }
        .map { it.host }
        .toSet()
}

/**
 * Клиент, который ходит к серверу OMNIX: сам выбирает прямую дорогу или сервер VPN. Музыка, погода и
 * всё остальное идут напрямую, даже если их запрашивает этот же клиент.
 */
fun OkHttpClient.Builder.toOmnixServer(): OkHttpClient.Builder = guidedBy(SharedRoad, OMNIX_HOSTS)

internal fun OkHttpClient.Builder.guidedBy(road: RoadGuide, hosts: Set<String>): OkHttpClient.Builder =
    dns(RoadDns(road, hosts))
        .socketFactory(RoadSocketFactory(road, hosts))
        .eventListener(RoadWatch(road, hosts))

/** Адрес сервера дважды: если путь оказался мёртвым, вторая попытка идёт уже по новому. */
private class RoadDns(private val road: RoadGuide, private val hosts: Set<String>) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val found = EmbeddedIpDns.lookup(hostname)
        return if (hostname in hosts && road.helps) found + found else found
    }
}

private class RoadWatch(private val road: RoadGuide, private val hosts: Set<String>) : EventListener() {
    override fun callFailed(call: Call, ioe: IOException) {
        // Отменённый человеком запрос о пути ничего не говорит, а отменённый по времени говорит.
        val timedOut = ioe is InterruptedIOException
        if (call.request().url.host in hosts && (timedOut || !call.isCanceled())) road.doubt()
    }
}

/** [hosts] — какие соединения ведёт [road]; null — все. */
internal class RoadSocketFactory(private val road: RoadGuide, private val hosts: Set<String>? = null) : SocketFactory() {

    override fun createSocket(): Socket = RoadSocket(road, hosts)

    override fun createSocket(host: String, port: Int): Socket = connected(InetSocketAddress(host, port))

    override fun createSocket(host: InetAddress, port: Int): Socket = connected(InetSocketAddress(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connected(to: InetSocketAddress, from: InetSocketAddress? = null): Socket = createSocket().apply {
        from?.let(::bind)
        connect(to)
    }
}

/** Обычный сокет, который к серверу OMNIX при нужде соединяется через открытый путь. */
private class RoadSocket(private val road: RoadGuide, private val hosts: Set<String>?) : Socket() {

    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val server = (endpoint as? InetSocketAddress)?.takeIf { hosts == null || it.hostString in hosts }
        val way = server?.let { road.way(::isClosed) }
        if (server == null || way == null) {
            super.connect(endpoint, timeout)
            return
        }
        try {
            if (way is RoadWay.Through) through(way.entrance, server) else super.connect(endpoint, timeout)
        } catch (e: IOException) {
            // Закрытый сокет — это отменённый запрос, путь здесь ни при чём.
            if (!isClosed) road.failed(way)
            throw e
        }
        road.connected(this)
    }

    /** SOCKS5 с паролем (RFC 1928, 1929). Ответ «готово» приходит, когда сервер VPN уже соединён. */
    private fun through(entrance: RoadEntrance, server: InetSocketAddress) {
        super.connect(InetSocketAddress(InetAddress.getByAddress(LOCALHOST), entrance.port), SETUP_MS)
        val readTimeout = soTimeout
        soTimeout = SETUP_MS
        val input = DataInputStream(getInputStream())
        val output = getOutputStream()

        output.write(byteArrayOf(VERSION, 1, WITH_PASSWORD))
        if (input.readByte() != VERSION || input.readByte() != WITH_PASSWORD) refused()

        val user = entrance.user.toByteArray()
        val password = entrance.password.toByteArray()
        output.write(byteArrayOf(1, user.size.toByte()) + user + password.size.toByte() + password)
        input.readByte()
        if (input.readByte() != OK) refused()

        output.write(byteArrayOf(VERSION, 1, 0) + address(server) + (server.port shr 8).toByte() + server.port.toByte())
        input.readByte()
        if (input.readByte() != OK) refused()
        input.readByte()
        val rest = when (input.readByte()) {
            IPV4 -> 4
            IPV6 -> 16
            NAME -> input.readUnsignedByte()
            else -> refused()
        }
        input.readFully(ByteArray(rest + 2))
        soTimeout = readTimeout
    }

    /** Имени без зашитого адреса веры нет (роутер мог подменить ответ), его ищет сам сервер VPN. */
    private fun address(server: InetSocketAddress): ByteArray {
        val name = server.hostString
        EmbeddedIpDns.embeddedAddress(name)?.let { return byteArrayOf(IPV4) + it }
        return byteArrayOf(NAME, name.length.toByte()) + name.toByteArray()
    }

    private fun refused(): Nothing = throw ConnectException("Сервер VPN не соединил с OMNIX")

    private companion object {
        val LOCALHOST = byteArrayOf(127, 0, 0, 1)
        const val VERSION: Byte = 5
        const val WITH_PASSWORD: Byte = 2
        const val OK: Byte = 0
        const val IPV4: Byte = 1
        const val NAME: Byte = 3
        const val IPV6: Byte = 4

        /** Столько ждёт сервер VPN и сама библиотека. Запрос с меньшим терпением закроет сокет раньше. */
        const val SETUP_MS = 16_000
    }
}
