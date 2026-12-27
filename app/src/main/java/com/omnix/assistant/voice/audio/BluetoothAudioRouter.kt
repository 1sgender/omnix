package com.omnix.assistant.voice.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.engine.PersonalAutomationEngine
import com.omnix.assistant.agent.automation.model.AutomationTriggerType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

sealed interface BluetoothAudioState {
    data object Disconnected : BluetoothAudioState
    data object Connecting : BluetoothAudioState
    data class Connected(val deviceName: String, val isSingleEarbud: Boolean = true) : BluetoothAudioState
}

/**
 * CR-12 / CR-13: Маршрутизатор аудио для Bluetooth-гарнитуры.
 *
 * Владеет: BroadcastReceiver, BluetoothHeadset proxy-прокси, собственной
 * корутинной областью и флагом audio mode (MODE_IN_COMMUNICATION / MODE_NORMAL).
 * ВСЕ эти ресурсы должны быть симметрично освобождены в [dispose].
 */
@Singleton
class BluetoothAudioRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val automationEngine: PersonalAutomationEngine
) {
    companion object {
        private const val TAG = "BluetoothAudioRouter"
        /** Сколько дать SCO-каналу подняться после выбора наушника устройством связи. */
        private const val SCO_SETTLE_MS = 300L
        private const val EARBUD_MIC_POLL_MS = 50L
        // TYPE_BLE_HEADSET (API 31) — просто число: на Android 10–11 таких
        // устройств нет, и с ним ничего не совпадёт.
        @SuppressLint("InlinedApi")
        private val BLUETOOTH_OUTPUT_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )
        /** Устройства связи, у которых есть свой микрофон. */
        @SuppressLint("InlinedApi")
        private val HEADSET_MIC_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
        )
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val disposed = AtomicBoolean(false)

    /**
     * Свой поток звука. Пока Android перестраивает звук, любой вопрос к AudioManager ждёт до
     * секунды, поэтому из потока экрана их не задаём: он читает последнее известное состояние
     * ([isHeadsetConnected], [addresses]), а события и переключения идут здесь.
     */
    private val audioThread = HandlerThread("omnix-audio-route").apply { start() }
    private val audioHandler = Handler(audioThread.looper)
    private val audioDispatcher = audioHandler.asCoroutineDispatcher("omnix-audio-route")
    private val routes = AudioRouteQueue(
        post = { change -> audioHandler.post(change) },
        onQueueThread = { Looper.myLooper() == audioThread.looper },
        onMainThread = ::onMainThread
    )
    private val refreshHeadset = Runnable { readHeadset() }
    private val refreshAddresses = Runnable { readAddresses() }

    /** Адреса подключённых наушников на момент последней проверки. */
    @Volatile
    private var addresses: Set<String> = emptySet()

    /** Когда OMNIX выбрал микрофон наушника (elapsedRealtime); 0 — сейчас обычный режим. */
    @Volatile
    private var earbudSinceMs = 0L

    /**
     * Режим связи (MODE_IN_COMMUNICATION/SCO) включил сам OMNIX. Только тогда события
     * отключения наушников возвращают обычный режим: иначе мы сбрасывали бы чужой звонок
     * (WhatsApp, Telegram) в MODE_NORMAL.
     */
    private val ownsCommunicationRoute = AtomicBoolean(false)

    private var bluetoothAdapter: BluetoothAdapter? = null
    @Volatile
    private var bluetoothHeadset: BluetoothHeadset? = null

    // CR-13: Structured concurrency — SupervisorJob + CEH. Исключения в launch
    // логируются и не убивают scope; CancellationException не маскируется.
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) throw throwable
        Log.e(TAG, "uncaught exception in bluetooth router scope", throwable)
    }
    // SupervisorJob — это фабричная функция (возвращает CompletableJob),
    // поэтому тип поля — CompletableJob.
    private var routerJob: CompletableJob? = SupervisorJob()
    private var scope: CoroutineScope? = CoroutineScope(
        requireNotNull(routerJob) + Dispatchers.IO + exceptionHandler
    )
    private val audioScope = CoroutineScope(SupervisorJob() + audioDispatcher + exceptionHandler)

    private val _audioState = MutableStateFlow<BluetoothAudioState>(BluetoothAudioState.Disconnected)
    val audioState: StateFlow<BluetoothAudioState> = _audioState.asStateFlow()

    private val _isHeadsetPlugged = MutableStateFlow(false)
    val isHeadsetPlugged: StateFlow<Boolean> = _isHeadsetPlugged.asStateFlow()

    // N-05: явная проверка BLUETOOTH_CONNECT (API 31+) вместо @SuppressLint.
    // До API 31 разрешение BLUETOOTH_CONNECT не существует — все BT-вызовы
    // легитимны по BLUETOOTH / BLUETOOTH_ADMIN (normal/permissions до 30).
    private fun hasBluetoothConnectPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAudioDevice(device: BluetoothDevice?): Boolean = try {
        hasBluetoothConnectPermission() &&
            device?.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
    } catch (_: SecurityException) {
        false
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        // Система зовёт слушателя в потоке экрана — вся работа уходит в поток звука.
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            audioHandler.post { onProfileConnected(profile, proxy) }
        }

        override fun onServiceDisconnected(profile: Int) {
            audioHandler.post { onProfileDisconnected(profile) }
        }

        private fun onProfileConnected(profile: Int, proxy: BluetoothProfile?) {
            if (disposed.get()) {
                // CR-12: если connect пришёл после dispose — сразу закрываем,
                // не оставляем висячий proxy.
                (proxy as? BluetoothHeadset)?.let { safeCloseProxy(it) }
                return
            }
            if (profile == BluetoothProfile.HEADSET) {
                bluetoothHeadset = proxy as? BluetoothHeadset
                readAddresses()
                // N-05: connectedDevices / .name требуют BLUETOOTH_CONNECT на API 31+.
                // SecurityException обрабатываем явно (TOCTOU: разрешение могли
                // отозвать между проверкой и вызовом) — тот же паттерн, что и для
                // .name ниже.
                val connectedDevices = try {
                    if (hasBluetoothConnectPermission()) {
                        bluetoothHeadset?.connectedDevices.orEmpty()
                    } else {
                        emptyList()
                    }
                } catch (_: SecurityException) {
                    emptyList()
                }
                if (connectedDevices.isNotEmpty()) {
                    val name = try {
                        if (hasBluetoothConnectPermission()) connectedDevices.first().name else null
                    } catch (_: SecurityException) { null }
                        ?: context.getString(R.string.bluetooth_garnitura)
                    markBluetoothConnected(name)
                }
            }
        }

        private fun onProfileDisconnected(profile: Int) {
            if (disposed.get()) return
            if (profile == BluetoothProfile.HEADSET) {
                bluetoothHeadset = null
                readAddresses()
                _audioState.value = BluetoothAudioState.Disconnected
                releaseOwnedRoute()
                checkHeadsetConnection()
            }
        }
    }

    private var connectionReceiver: BroadcastReceiver? = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (disposed.get()) return
            // CR-13: любая ошибка в onReceive не должна убивать процесс / ресивер.
            runCatching {
                when (intent?.action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                        // N-05: device?.name требует BLUETOOTH_CONNECT на API 31+.
                        val name = try {
                            if (hasBluetoothConnectPermission()) device?.name else null
                        } catch (_: SecurityException) { null }
                            ?: this@BluetoothAudioRouter.context.getString(R.string.bluetooth_naushnik)
                        // EAR-MODE (competing device): ACL_CONNECTED прилетает для
                        // ЛЮБОГО BR/EDR-устройства (часы, машина, браслет). Считаем
                        // наушником и перестраиваем роутинг только если реально
                        // появился аудиовыход-гарнитура (checkHeadsetConnection
                        // слушает getDevices(GET_DEVICES_OUTPUTS), а не ACL).
                        // Имя берём только у аудиоустройства: при подключённых
                        // наушниках стилус S Pen показывался вместо них («SPEN NA»).
                        readAddresses()
                        if (checkHeadsetConnection()) {
                            if (isAudioDevice(device)) markBluetoothConnected(name)
                        }
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED,
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        releaseOwnedRoute()
                        readAddresses()
                        checkHeadsetConnection()
                    }
                    Intent.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", 0)
                        val isPlugged = (state == 1) || isBluetoothConnected()
                        _isHeadsetPlugged.value = isPlugged
                        if (state == 1) {
                            _audioState.value = BluetoothAudioState.Connected(
                                this@BluetoothAudioRouter.context.getString(
                                    R.string.provodnye_naushniki
                                )
                            )
                            // Маршрут выбирает оркестратор (observeHeadsetPlugging) и только
                            // при включённом ассистенте; здесь лишь состояние и протокол.
                            triggerHeadphoneAutomation()
                        } else if (!isBluetoothConnected()) {
                            _audioState.value = BluetoothAudioState.Disconnected
                            releaseOwnedRoute()
                        }
                    }
                    AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                        val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                        if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                            _isHeadsetPlugged.value = true
                        }
                    }
                }
                // when используется как statement: без этого он становился бы
                // последним выражением лямбды runCatching и требовал
                // исчерпывающих ветвей (else) и if-цепочек с else.
                Unit
            }.onFailure {
                Log.e(TAG, "connectionReceiver: ошибка обработки broadcast", it)
            }
        }
    }

    /**
     * Наушники видны по аудиовыходам: система сообщает о них без
     * BLUETOOTH_CONNECT. ACL-события на Android 12+ без этого разрешения не
     * приходят, и экран «Наушники» показывал «Bluetooth выключен» при
     * подключённых TWS (отчёт владельца 2026-10-21). При регистрации callback
     * сразу получает уже подключённые устройства.
     */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            onAudioOutputsChanged(addedDevices)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            onAudioOutputsChanged(emptyArray())
        }
    }

    private fun onAudioOutputsChanged(added: Array<out AudioDeviceInfo>) {
        if (disposed.get()) return
        runCatching {
            readAddresses()
            val wasConnected = isBluetoothConnected()
            if (!checkHeadsetConnection()) {
                if (wasConnected) releaseOwnedRoute()
                return@runCatching
            }
            val bluetooth = added.firstOrNull { it.isSink && it.type in BLUETOOTH_OUTPUT_TYPES }
            if (bluetooth != null && !wasConnected) {
                val name = bluetooth.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.bluetooth_naushnik)
                markBluetoothConnected(name)
            }
        }.onFailure { Log.e(TAG, "audio device callback failed", it) }
    }

    /**
     * Наушники подключились. Имя обновляется при каждом сигнале (ACL знает
     * точное имя, аудиовыход — имя модели), автоматизация «наушники подключены» —
     * только при первом: сигналы приходят парами.
     *
     * Маршрут здесь не трогаем: роутер живёт и при выключенном ассистенте (экран
     * приложения, объявления сообщений), и раньше подключение наушников переводило
     * телефон в режим связи — Spotify уходил в HFP-качество (аудит 13.12). Наушники
     * выбирает оркестратор, когда ассистент включён.
     */
    private fun markBluetoothConnected(name: String) {
        val wasConnected = isBluetoothConnected()
        _audioState.value = BluetoothAudioState.Connected(name, isSingleEarbud = true)
        _isHeadsetPlugged.value = true
        if (wasConnected) return
        triggerHeadphoneAutomation()
    }

    /**
     * Наушники пропали: режим связи снимаем, только если его включил OMNIX. Зовут события
     * системы, они уже в потоке звука; просьбы из очереди выполнятся следом.
     */
    private fun releaseOwnedRoute() {
        if (ownsCommunicationRoute.get()) switchToSpeaker()
    }

    init {
        registerSafely()
    }

    // N-05: getProfileProxy / registerReceiver не требуют BLUETOOTH_CONNECT — это
    // системные вызовы регистрации; вызовы к самому proxy/Device обёрнуты в
    // hasBluetoothConnectPermission() выше. @SuppressLint снят.
    private fun registerSafely() {
        if (disposed.get()) return
        try {
            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE)
                as? android.bluetooth.BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter
            bluetoothAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)

            val receiver = connectionReceiver ?: return
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                addAction(Intent.ACTION_HEADSET_PLUG)
                addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            }
            context.registerReceiver(receiver, filter, null, audioHandler)
            audioManager?.registerAudioDeviceCallback(audioDeviceCallback, audioHandler)
            // Один раз при создании: состояние нужно сразу, а звук ещё никто не переключает.
            readAddresses()
            readHeadset()
        } catch (e: Exception) {
            Log.e(TAG, "registerConnectionReceiver: не удалось зарегистрировать ресивер", e)
        }
    }

    private fun triggerHeadphoneAutomation() {
        val currentScope = scope ?: return
        currentScope.launch {
            runCatching {
                automationEngine.onSystemEvent(AutomationTriggerType.HEADPHONES_CONNECTED)
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "headphone automation failed", it)
            }
        }
    }

    /**
     * Подключены ли наушники. Фоновый поток получает свежую проверку, поток экрана — последнее
     * известное состояние (его ведут события системы) и просьбу перепроверить.
     */
    fun checkHeadsetConnection(): Boolean {
        if (!onMainThread()) return readHeadset()
        refreshSoon(refreshHeadset)
        return isHeadsetConnected()
    }

    private fun onMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /** Перепроверить в потоке звука; частые просьбы сливаются в одну. */
    private fun refreshSoon(check: Runnable) {
        audioHandler.removeCallbacks(check)
        audioHandler.post(check)
    }

    @Synchronized
    private fun readHeadset(): Boolean {
        val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) ?: emptyArray()
        val connected = devices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        _isHeadsetPlugged.value = connected
        if (!connected) {
            _audioState.value = BluetoothAudioState.Disconnected
        }
        return connected
    }

    fun isHeadsetConnected(): Boolean = _isHeadsetPlugged.value

    /**
     * BT-адреса подключённых сейчас наушников (реестр пар OMNIX, V012).
     *
     * Источники: профиль HEADSET (точный адрес, нужен BLUETOOTH_CONNECT на
     * Android 12+ — его запрашивает первый запуск) и аудиовыходы системы
     * (адрес BT-выхода). Заглушки вроде 02:00:00:00:00:00 отсеивает
     * вызывающий (ClipPairGate.normalize). Без разрешения — то, что
     * отдают аудиовыходы, иначе пусто: гейт закрыт, а не открыт.
     *
     * Поток экрана получает адреса последней проверки и просьбу перепроверить: и гейт, и
     * оркестратор спрашивают повторно, пока наушники не подтвердятся.
     */
    fun connectedAudioAddresses(): Set<String> {
        if (!onMainThread()) return readAddresses()
        refreshSoon(refreshAddresses)
        return addresses
    }

    @Synchronized
    private fun readAddresses(): Set<String> {
        val found = linkedSetOf<String>()
        try {
            if (hasBluetoothConnectPermission()) {
                bluetoothHeadset?.connectedDevices.orEmpty().forEach { device ->
                    device.address.orEmpty().takeIf { it.isNotBlank() }?.let(found::add)
                }
            }
        } catch (_: SecurityException) {
            // Разрешение отозвали между проверкой и вызовом — без адресов профиля.
        }
        audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.forEach { output ->
            if (output.type in BLUETOOTH_OUTPUT_TYPES) {
                output.address.orEmpty().takeIf { it.isNotBlank() }?.let(found::add)
            }
        }
        addresses = found
        return found
    }

    /** Звучит ли сейчас видео или музыка (любое приложение). */
    suspend fun isMediaPlaying(): Boolean = withContext(audioDispatcher) {
        runCatching { audioManager?.isMusicActive }.getOrNull() ?: false
    }

    private fun isBluetoothConnected(): Boolean = _audioState.value is BluetoothAudioState.Connected

    /** Звук и микрофон — наушник. Поток экрана не ждёт; готовность — [awaitEarbudMic]. */
    fun routeAudioToEarbud() {
        if (disposed.get()) return
        routes.switch(::switchToEarbud)
    }

    private fun switchToEarbud() {
        try {
            audioManager?.let { am ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val devices = am.availableCommunicationDevices
                    // EAR-MODE (competing device): BT-first — SCO/BLE-наушник важнее
                    // проводной гарнитуры (Ear Mode — это именно Bluetooth-ухо);
                    // порядок, в котором AudioManager отдаёт devices, произволен.
                    val headset = devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    } ?: devices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    }
                    if (headset != null) {
                        val already = ownsCommunicationRoute.get() && earbudSinceMs > 0 &&
                            am.communicationDevice?.id == headset.id &&
                            am.mode == AudioManager.MODE_IN_COMMUNICATION
                        if (already) return
                        am.setCommunicationDevice(headset)
                        am.mode = AudioManager.MODE_IN_COMMUNICATION
                        ownsCommunicationRoute.set(true)
                        earbudSinceMs = SystemClock.elapsedRealtime()
                        Log.d(TAG, "Communication device routed to headset: ${headset.productName}")
                        return
                    }
                    // EAR-MODE (disconnect): наушников нет — НЕ переключаем аудио в
                    // коммуникационный режим. Раньше здесь безусловно ставился
                    // MODE_IN_COMMUNICATION + startBluetoothSco: при каждом вызове
                    // без гарнитуры (в т.ч. на каждую переведённую фразу) медиа и
                    // TTS уходили в телефонное ухо, а SCO долбился в пустоту.
                    Log.w(TAG, "routeAudioToEarbud: гарнитура не найдена — остаёмся в MODE_NORMAL")
                    if (ownsCommunicationRoute.get()) switchToSpeaker()
                    return
                }

                // API < S: SCO имеет смысл стартовать только при наличии BT-входа.
                val scoInput = am.getDevices(AudioManager.GET_DEVICES_INPUTS).any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                }
                if (!scoInput) {
                    Log.w(TAG, "routeAudioToEarbud: нет SCO-входа — остаёмся в MODE_NORMAL")
                    return
                }
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                ownsCommunicationRoute.set(true)
                am.isSpeakerphoneOn = false
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
                earbudSinceMs = SystemClock.elapsedRealtime()
                Log.d(TAG, "Bluetooth SCO started")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to route to earbud: ${e.localizedMessage}")
        }
    }

    /**
     * Ждёт после [routeAudioToEarbud], пока микрофон наушника станет устройством связи, и
     * даёт SCO-каналу подняться. Без этого распознаватель, запущенный сразу, пишет первые
     * доли секунды с микрофона телефона. Уже работающий микрофон наушника ожидания не добавляет.
     * @return false — микрофона у наушников нет или он не готов за [timeoutMs].
     */
    suspend fun awaitEarbudMic(timeoutMs: Long = 1_200L): Boolean {
        // Отдельная задача: поток звука может быть занят переключением дольше, чем готовы ждать.
        val ready = audioScope.async { earbudMicReady() }
        return try {
            withTimeoutOrNull(timeoutMs) { ready.await() } ?: false
        } finally {
            ready.cancel()
        }
    }

    private suspend fun earbudMicReady(): Boolean {
        val am = audioManager ?: return false
        if (!ownsCommunicationRoute.get()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            while (runCatching { am.communicationDevice?.type }.getOrNull() !in HEADSET_MIC_TYPES) {
                delay(EARBUD_MIC_POLL_MS)
            }
        }
        delay((earbudSinceMs + SCO_SETTLE_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        return true
    }

    /** Дождаться, пока применятся уже запрошенные переключения. */
    suspend fun awaitRouted() = withContext(audioDispatcher) { }

    /**
     * EAR-MODE: вернуть роутинг к состоянию по умолчанию — наушники, если
     * подключены (та же логика, что startServicePipeline оркестратора), иначе
     * динамик. Вызывается при выходе из Ear Mode и возврате в STANDBY: режим
     * связи (MODE_IN_COMMUNICATION/SCO) не должен жить дольше самой сессии.
     */
    fun restoreDefaultRouting() {
        if (disposed.get()) return
        routes.switch { if (readHeadset()) switchToEarbud() else switchToSpeaker() }
    }

    /** Обычный режим: звук и микрофон телефона. Поток экрана не ждёт. */
    fun routeAudioToSpeaker() {
        if (disposed.get()) return
        routes.switch(::switchToSpeaker)
    }

    private fun switchToSpeaker() {
        try {
            audioManager?.let { am ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am.clearCommunicationDevice()
                }
                if (am.isBluetoothScoOn) {
                    am.isBluetoothScoOn = false
                    am.stopBluetoothSco()
                }
                am.mode = AudioManager.MODE_NORMAL
                am.isSpeakerphoneOn = false
                ownsCommunicationRoute.set(false)
                earbudSinceMs = 0L
                Log.d(TAG, "Audio routed back to normal speaker/mic")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to route to speaker: ${e.localizedMessage}")
        }
    }

    /**
     * Переводчик «вслух на телефоне» (design v2): речь идёт в динамик телефона,
     * даже когда наушники подключены. Работает в паре с TTS на STREAM_VOICE_CALL:
     * коммуникационный поток следует за выбранным здесь устройством.
     */
    fun routeAudioToPhoneSpeaker() {
        if (disposed.get()) return
        routes.switch(::switchToPhoneSpeaker)
    }

    @Suppress("DEPRECATION") // SCO и speakerphone — единственный путь до API 31
    private fun switchToPhoneSpeaker() {
        try {
            audioManager?.let { am ->
                earbudSinceMs = 0L
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    } ?: return
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    ownsCommunicationRoute.set(true)
                    am.setCommunicationDevice(speaker)
                    return
                }
                if (am.isBluetoothScoOn) {
                    am.isBluetoothScoOn = false
                    am.stopBluetoothSco()
                }
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                ownsCommunicationRoute.set(true)
                am.isSpeakerphoneOn = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to route to phone speaker: ${e.localizedMessage}")
        }
    }

    /**
     * CR-12: Идемпотентное освобождение всех ресурсов роутера.
     *
     * Отменяет корутины, возвращает audio mode в MODE_NORMAL, снимает
     * регистрацию BroadcastReceiver, закрывает BluetoothHeadset proxy.
     * Повторный вызов безопасен.
     */
    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        Log.d(TAG, "dispose: releasing bluetooth audio resources")

        // Сначала отменяем корутины (прерываем in-flight automation),
        // потом возвращаем аудио в норму, потом снимаем receiver/proxy.
        routerJob?.cancel()
        routerJob = null
        scope = null

        audioScope.cancel()
        routes.switch(::switchToSpeaker)

        connectionReceiver?.let { receiver ->
            runCatching { context.unregisterReceiver(receiver) }
                .onFailure { Log.w(TAG, "dispose: не удалось unregister receiver", it) }
        }
        connectionReceiver = null
        runCatching { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) }

        bluetoothHeadset?.let { proxy ->
            safeCloseProxy(proxy)
            bluetoothHeadset = null
        }
        bluetoothAdapter = null
        // Уже поставленное в очередь (возврат в обычный режим) ещё выполнится.
        audioThread.quitSafely()

        _audioState.value = BluetoothAudioState.Disconnected
        _isHeadsetPlugged.value = false
    }

    /**
     * CR-12: proxy освобождается единственным официальным API —
     * [BluetoothAdapter.closeProfileProxy]. BluetoothHeadset не имеет
     * собственного close(), а stopVoiceRecognition() требует конкретное
     * устройство и нигде в приложении не парен с startVoiceRecognition.
     */
    private fun safeCloseProxy(proxy: BluetoothHeadset) {
        runCatching {
            bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, proxy)
        }.onFailure { Log.w(TAG, "safeCloseProxy: не удалось закрыть proxy", it) }
    }
}
