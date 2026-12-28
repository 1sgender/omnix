package com.omnix.assistant.core.network.road

import androidx.annotation.VisibleForTesting
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Socket
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Путь OMNIX к своему серверу. Из Туркменистана сервер закрыт, а в подписке VPN обычно живы один-два
 * сервера из десяти и каждый день разные, поэтому живой ищет сам OMNIX.
 *
 * Прямая дорога всегда лучше. Если её нет, все серверы проверяются разом и берётся тот, что ответил
 * первым и через который сервер OMNIX действительно отвечает. Через него идут только запросы к OMNIX:
 * музыка, погода и остальной интернет телефона остаются прямыми.
 */
@Singleton
class Road @VisibleForTesting internal constructor(
    private val engine: RoadEngine,
    private val store: RoadStore,
    private val net: RoadNet,
    private val scope: CoroutineScope,
    private val nanoTime: () -> Long
) : RoadGuide {

    @Inject
    constructor(engine: RoadEngine, store: RoadStore, net: RoadNet) :
        this(engine, store, net, CoroutineScope(SupervisorJob() + ownThreads()), System::nanoTime)

    private val _way = MutableStateFlow<RoadWay?>(null)

    /** null — путь ищется. */
    val way: StateFlow<RoadWay?> = _way.asStateFlow()

    /** Человек вставил свою ссылку VPN. */
    val ownLink: Boolean get() = store.own

    /** Есть ли в этой сборке, чем открывать путь через серверы. */
    val canUseLinks: Boolean get() = engine.available

    override val helps: Boolean get() = (store.subscription != null || store.servers.isNotEmpty()) && engine.available

    private val sockets: MutableSet<Socket> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    private val lock = Any()
    private var job: Job? = null
    private var settled: RoadWay? = null
    private var settledAt = nanoTime()
    private var doubtedAt = nanoTime() - DOUBT_NANOS

    /** Ищет путь заранее, чтобы первый вопрос его не ждал. */
    fun start() {
        net.onNetworkChange { if (helps) restart(NETWORK_SETTLE_MS) }
        if (helps) look()
    }

    /** Проверяет всё заново; поиск, который уже идёт, продолжается. */
    fun look() {
        synchronized(lock) {
            if (job?.isActive != true) restart()
        }
    }

    /** false — это не ссылка VPN. */
    fun use(link: String): Boolean {
        store.use(RoadLink.parse(link) ?: return false)
        restart()
        return true
    }

    fun forgetLink() {
        store.forget()
        restart()
    }

    override fun way(abandoned: () -> Boolean): RoadWay? {
        if (!helps) return null
        if (_way.value == RoadWay.Closed && nanoTime() - settledAt > CLOSED_NANOS) look()
        while (!abandoned()) {
            _way.value?.let { return it }
            look()
            runBlocking { withTimeoutOrNull(SLICE_MS) { _way.filterNotNull().first() } }
        }
        return null
    }

    override fun connected(socket: Socket) {
        sockets += socket
    }

    override fun failed(way: RoadWay) {
        if (way != RoadWay.Closed && _way.compareAndSet(way, null)) look()
    }

    override fun doubt() {
        val current = _way.value
        if (!helps || current == null || current == RoadWay.Closed) return
        synchronized(lock) {
            val now = nanoTime()
            if (job?.isActive == true || now - doubtedAt < DOUBT_NANOS) return
            doubtedAt = now
            // Пока идёт проверка, путь остаётся: чаще всего он жив, а подвёл один запрос.
            job = scope.launch {
                val alive = net.answers((current as? RoadWay.Through)?.entrance)
                if (!alive || _way.value != current) search()
            }
        }
    }

    private fun restart(afterMs: Long = 0) {
        synchronized(lock) {
            val before = job
            _way.value = null
            job = scope.launch {
                before?.cancelAndJoin()
                delay(afterMs)
                search()
            }
        }
    }

    private suspend fun search() {
        _way.value = null
        val found = withTimeoutOrNull(SEARCH_MS) { find() } ?: RoadWay.Closed
        if (found !is RoadWay.Through) engine.close()
        // Соединения прежнего пути мертвы, но OkHttp об этом не знает и отправил бы вопрос в пустоту.
        if (found != RoadWay.Direct || settled != RoadWay.Direct) dropConnections()
        settled = found
        settledAt = nanoTime()
        _way.value = found
    }

    private suspend fun find(): RoadWay? = coroutineScope {
        val direct = async { net.answers(null) }
        if (withTimeoutOrNull(HEAD_START_MS) { direct.await() } == true) return@coroutineScope RoadWay.Direct
        val through = async { if (helps) through() else null }
        val first = select<RoadWay?> {
            direct.onAwait { answers -> RoadWay.Direct.takeIf { answers } }
            through.onAwait { it }
        }
        val found = first ?: through.await() ?: RoadWay.Direct.takeIf { direct.await() }
        coroutineContext.cancelChildren()
        found
    }

    private suspend fun through(): RoadWay? {
        val known = store.servers
        // Серверы меняются несколько раз в день: старый список проверяется, а новый уже загружается.
        val old = System.currentTimeMillis() - store.updatedAt > LIST_MS
        val fresh = if (old) scope.async { refresh() } else null
        return open(known) ?: open((fresh?.await() ?: refresh()) - known.toSet())
    }

    private suspend fun refresh(): List<String> {
        val subscription = store.subscription ?: return emptyList()
        val servers = net.subscription(subscription)?.let(RoadLink::servers).orEmpty()
        if (servers.isNotEmpty()) store.update(subscription, servers)
        return servers
    }

    /** Первым отвечает самый быстрый; он подходит, если через него отвечает и сам сервер OMNIX. */
    private suspend fun open(servers: List<String>): RoadWay? {
        val alive = Channel<String?>(Channel.UNLIMITED)
        // Проверку сервера не прервать, поэтому она вне поиска: найденный путь её не ждёт.
        servers.forEach { server ->
            scope.launch { alive.send(server.takeIf { engine.probe(it, PROBE_MS) }) }
        }
        repeat(servers.size) {
            val entrance = alive.receive()?.let(engine::open)
            if (entrance != null && net.answers(entrance)) return RoadWay.Through(entrance)
        }
        return null
    }

    private fun dropConnections() {
        val old = synchronized(sockets) { sockets.toList().also { sockets.clear() } }
        old.forEach { socket ->
            try {
                socket.close()
            } catch (_: IOException) {
                // Уже закрыт.
            }
        }
    }

    private companion object {
        /** Проверка серверов занимает потоки на секунды и не должна отнимать их у остального приложения. */
        @OptIn(ExperimentalCoroutinesApi::class)
        fun ownThreads() = Dispatchers.IO.limitedParallelism(48)

        /** Фора прямой дороги: сервер VPN даже быстрый не нужен, если она есть. */
        const val HEAD_START_MS = 1_500L
        const val PROBE_MS = 10_000
        const val SEARCH_MS = 30_000L
        const val SLICE_MS = 200L

        /** Новая сеть первые мгновения ещё не пропускает запросы. */
        const val NETWORK_SETTLE_MS = 1_000L
        val LIST_MS = TimeUnit.HOURS.toMillis(1)
        val CLOSED_NANOS = TimeUnit.SECONDS.toNanos(30)
        val DOUBT_NANOS = TimeUnit.SECONDS.toNanos(10)
    }
}

@Module
@InstallIn(SingletonComponent::class)
interface RoadModule {
    @Binds
    fun engine(impl: NativeRoadEngine): RoadEngine

    @Binds
    fun store(impl: SecureRoadStore): RoadStore

    @Binds
    fun net(impl: LiveRoadNet): RoadNet
}
