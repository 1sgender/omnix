package com.omnix.assistant.voice.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.core.crash.CrashCapture
import com.omnix.assistant.core.locale.OwnAppLocale
import com.omnix.assistant.core.notification.OmnixNotificationStyle.omnix
import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.presentation.MainActivity
import com.omnix.assistant.presentation.overlay.CapsuleOverlay
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.orchestrator.OrchestratorMode
import com.omnix.assistant.voice.orchestrator.VoiceInteractionOrchestrator
import com.omnix.assistant.voice.wakeword.WakeListening
import com.omnix.assistant.voice.wakeword.wakeListening
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@AndroidEntryPoint
class OmnixVoiceService : Service() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(OwnAppLocale.wrap(newBase))
    }

    @Inject
    lateinit var orchestrator: VoiceInteractionOrchestrator

    @Inject
    lateinit var workingMemory: WorkingMemory

    @Inject
    lateinit var settings: SettingsDataStore

    @Inject
    lateinit var bluetoothAudioRouter: BluetoothAudioRouter

    @Inject
    lateinit var capsule: CapsuleOverlay

    private val systemEventReceiver = SystemEventReceiver()
    private val receiverRegistered = AtomicBoolean(false)

    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        Log.e(TAG, "uncaught exception in voice service scope", t)
    }
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(
        Dispatchers.Main + serviceJob + exceptionHandler
    )

    /** Защита от петли «служба поднимается и роняет приложение» (см. VoiceStartGuard). */
    private var headsetLock: PowerManager.WakeLock? = null
    private val startGuard by lazy { VoiceStartGuard(File(filesDir, "voice/start_marker")) }

    private var wakeLock: PowerManager.WakeLock? = null
    private var telephonyManager: TelephonyManager? = null

    // Modern callback (API 31+).
    private var telephonyCallback: TelephonyCallback? = null

    // CR-10: fallback listener для API 29–30. Держим сильную ссылку — без
    // неё TelephonyManager может собрать его GC (поведение до Android 12, где
    // listener хранился как WeakReference).
    private var legacyPhoneStateListener: PhoneStateListener? = null
    private val telephonyExecutor = Executors.newSingleThreadExecutor()
    private val started = AtomicBoolean(false)

    /** startForeground в onCreate отклонён: служба уже останавливается, onStartCommand ничего не делает. */
    private var foregroundRejected = false

    companion object {
        const val CHANNEL_ID = "omnix_voice"
        private const val NOTIFICATION_TITLE = "OMNIX"
        const val NOTIFICATION_ID = 1001

        private const val TAG = "OmnixVoiceService"

        /** Блокировка сна короткая и продлевается, пока нужна: зависшая служба не посадит батарею. */
        private const val WAKELOCK_TIMEOUT_MS = 30 * 60 * 1000L
        private const val WAKELOCK_RENEW_MS = 20 * 60 * 1000L

        /** Столько оркестратор перепроверяет подключённые наушники. */
        private const val HEADSET_SETTLE_MS = 2 * 60 * 1000L

        const val ACTION_START = "com.omnix.action.START_SERVICE"
        const val ACTION_STOP = "com.omnix.action.STOP_SERVICE"
        const val ACTION_PAUSE = "com.omnix.action.PAUSE_SERVICE"
        const val ACTION_RESUME = "com.omnix.action.RESUME_SERVICE"
        /** Долгое нажатие на наушник: включить ассистента (если выключен) и сразу слушать команду. */
        const val ACTION_ACTIVATE = "com.omnix.action.ACTIVATE"

        /** Служба сейчас жива (для восстановления после перезагрузки). */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * CR-11: Единая точка входа на запуск foreground service с проверкой
         * разрешений и защитой от краша на платформенных ограничениях.
         *
         * Возвращает false если запуск невозможен (нет разрешения или
         * система отвергла startForegroundService — в этом случае вызывающий
         * должен уведомить пользователя, а не считать сервис поднявшимся).
         */
        /**
         * Вызов с кнопки наушника (HeadsetAssistActivity): то же, что «Омни». Разовое
         * прослушивание не меняет сохранённый выбор пользователя: раньше чужое приложение
         * через ACTION_VOICE_COMMAND снова включало выключенный ассистент и его автозапуск
         * после перезагрузки (аудит 13.12).
         */
        fun activate(context: Context): Boolean = start(context, rememberEnabled = false, action = ACTION_ACTIVATE)

        fun start(context: Context, rememberEnabled: Boolean = true, action: String = ACTION_START): Boolean {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "microphone foreground service start denied: permission missing")
                return false
            }
            val intent = Intent(context, OmnixVoiceService::class.java).setAction(action)
            return try {
                // startForegroundService доступен с API 26, minSdk = 29 —
                // проверка версии избыточна (lint: ObsoleteSdkInt).
                context.startForegroundService(intent)
                if (rememberEnabled) AssistantAutoStart.setEnabled(context, true)
                true
            } catch (failure: RuntimeException) {
                Log.e(
                    TAG,
                    "microphone foreground service start rejected | type=${failure.javaClass.simpleName}"
                )
                false
            }
        }

        fun stop(context: Context) {
            AssistantAutoStart.setEnabled(context, false)
            val intent = Intent(context, OmnixVoiceService::class.java).apply {
                action = ACTION_STOP
            }
            context.stopService(intent)
        }
    }

    // ----------------------------------------- Telephony listeners

    @RequiresApi(Build.VERSION_CODES.S)
    private inner class OmnixTelephonyCallback : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            dispatchCallState(state)
        }
    }

    /** CR-10: legacy PhoneStateListener для API 29-30. */
    @Suppress("DEPRECATION")
    private inner class LegacyPhoneStateListener : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            dispatchCallState(state)
        }
    }

    private fun dispatchCallState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING,
            TelephonyManager.CALL_STATE_OFFHOOK -> orchestrator.pauseForPhoneCall()
            TelephonyManager.CALL_STATE_IDLE -> orchestrator.resumeAfterPhoneCall()
        }
    }

    // ----------------------------------------- Service lifecycle

    override fun onCreate() {
        super.onCreate()
        // CR-11: единый safeStartForeground из onCreate с проверкой разрешения.
        if (!safeStartForeground(
                getString(R.string.omnix_slushaet),
                "onCreate"
            )
        ) {
            // safeStartForeground сам вызывает stopSelf() при отказе; onStartCommand
            // всё равно придёт (stopSelf асинхронный) — второй попытки там не делаем.
            foregroundRejected = true
            return
        }
        AssistantRearmReceiver.dismiss(this)
        holdWakeLockWhileNeeded()
        registerTelephonyListener()
        registerSystemReceivers()
        initWorkingMemoryDefaults()
        observeOrchestrator()
        capsule.start()
        started.set(true)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (foregroundRejected) return START_NOT_STICKY
        // CR-11: ЛЮБАЯ ветка onStartCommand обязана либо вызвать safeStartForeground(),
        // либо остановить сервис.
        if (!safeStartForeground(
                getString(R.string.omnix_slushaet),
                "onStartCommand(${intent?.action})"
            )
        ) {
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_START, ACTION_RESUME, ACTION_ACTIVATE, null -> {
                // null = STICKY restart системой. Если прошлый запуск пайплайна
                // убил процесс, повтор уронит приложение снова при каждом
                // открытии: не повторяем, ассистент остаётся выключенным.
                if (intent == null && !startGuard.systemRestartAllowed()) {
                    Log.w(TAG, "system restart skipped: the previous pipeline start killed the process")
                    startGuard.cleared()
                    orchestrator.stopServicePipeline()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startGuard.attemptStarted()
                serviceScope.launch {
                    delay(VoiceStartGuard.SURVIVAL_MS)
                    startGuard.cleared()
                }
                // Сбой запуска не должен ронять приложение: служба
                // останавливается, причина уходит в «Диагностику», а экран
                // показывает, что OMNIX не включился.
                try {
                    orchestrator.startServicePipeline()
                    if (intent?.action == ACTION_ACTIVATE) orchestrator.activateFromHeadsetButton()
                } catch (failure: Exception) {
                    Log.e(TAG, "voice pipeline start failed", failure)
                    CrashCapture.recordHandled("voice pipeline start", failure)
                    orchestrator.stopServicePipeline()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
            }
            ACTION_PAUSE -> {
                orchestrator.stopServicePipeline()
                updateNotification(getString(R.string.omnix_notif_paused))
            }
            ACTION_STOP -> {
                // «Остановить» в уведомлении — осознанное выключение пользователем.
                AssistantAutoStart.setEnabled(this, false)
                startGuard.cleared()
                orchestrator.stopServicePipeline()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        // Не STICKY: системный перезапуск идёт из фона, а там Android 11+ микрофон не даёт —
        // служба «слушала» бы тишину или падала (аудит 13.12). Включение возвращают
        // экран OMNIX и уведомление после перезагрузки/обновления.
        return START_NOT_STICKY
    }

    /**
     * CR-11: Безопасный старт foreground service.
     *
     * Проверяет RECORD_AUDIO permission ДО вызова startForeground;
     * оборачивает вызов в try/catch от возможных RuntimeException
     * (BackgroundServiceStartNotAllowedException и т.п.); при ошибке
     * вызывает stopSelf(startId) и возвращает false — сервис не остаётся
     * в неопределённом «created но не foreground» состоянии.
     */
    private fun safeStartForeground(statusText: String, source: String): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "safeStartForeground denied: RECORD_AUDIO missing | source=$source")
            stopSelf()
            return false
        }
        return try {
            val notification = buildNotification(statusText)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (failure: RuntimeException) {
            Log.e(
                TAG,
                "safeStartForeground rejected | source=$source | type=${failure.javaClass.simpleName}"
            )
            stopSelf()
            false
        }
    }

    private fun initWorkingMemoryDefaults() {
        try {
            val batteryManager = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val level = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (level > 0) {
                workingMemory.put("battery_percent", level)
            }
        } catch (e: Exception) {
            Log.e(TAG, "initWorkingMemoryDefaults: не удалось прочитать уровень батареи", e)
        }
    }

    private fun registerSystemReceivers() {
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_HEADSET_PLUG)
                // ACL_CONNECTED/DISCONNECTED сюда не добавляем: их и так доставляет ресивер из
                // манифеста (исключение из запрета неявных рассылок). Двойная регистрация давала
                // два срабатывания и два уведомления «Подтвердить» на одно подключение (аудит 13.12).
                addAction(Intent.ACTION_BATTERY_LOW)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            }
            registerReceiver(systemEventReceiver, filter)
            receiverRegistered.set(true)
        } catch (e: Exception) {
            Log.e(TAG, "registerSystemReceivers: не удалось зарегистрировать ресиверы", e)
        }
    }

    /**
     * CR-10: регистрация слушателя звонков.
     *  - API 31+ (S): TelephonyCallback (современный API).
     *  - API 29–30: PhoneStateListener (устаревший, но единственный рабочий;
     *    хранится в сильном поле legacyPhoneStateListener, чтобы GC его не
     *    собрал — до Android 12 TelephonyManager держал listener по WeakReference).
     * Без READ_PHONE_STATE permission (или если нет TelephonyManager) —
     * пауза при звонке отключается (логируется), но сервис не падает.
     */
    @SuppressLint("MissingPermission")
    private fun registerTelephonyListener() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "call-state pause disabled: phone-state permission missing")
            return
        }
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            telephonyManager = tm ?: return

            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    val cb = OmnixTelephonyCallback()
                    telephonyCallback = cb
                    tm.registerTelephonyCallback(telephonyExecutor, cb)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    // API 29-30: deprecated PhoneStateListener с сильной ссылкой.
                    val listener = LegacyPhoneStateListener()
                    legacyPhoneStateListener = listener
                    @Suppress("DEPRECATION")
                    tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "registerTelephonyListener: не удалось зарегистрировать слушатель звонков", e)
        }
    }

    private fun unregisterTelephonyListener() {
        val tm = telephonyManager
        try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    telephonyCallback?.let { cb ->
                        runCatching { tm?.unregisterTelephonyCallback(cb) }
                            .onFailure { Log.w(TAG, "unregister TelephonyCallback failed", it) }
                    }
                    telephonyCallback = null
                }
                else -> {
                    legacyPhoneStateListener?.let { listener ->
                        @Suppress("DEPRECATION")
                        runCatching { tm?.listen(listener, PhoneStateListener.LISTEN_NONE) }
                            .onFailure { Log.w(TAG, "unregister PhoneStateListener failed", it) }
                    }
                    legacyPhoneStateListener = null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "unregisterTelephonyListener: сбой отмены регистрации", e)
        }
        telephonyManager = null
    }

    private fun observeOrchestrator() {
        serviceScope.launch {
            orchestrator.currentMode.collectLatest { mode ->
                val statusText = when (mode) {
                    OrchestratorMode.STANDBY_WAKE_WORD -> getString(R.string.omnix_notif_ready)
                    OrchestratorMode.LISTENING_USER_QUERY,
                    OrchestratorMode.CONTINUOUS_CONVERSATION -> getString(R.string.omnix_notif_listening)
                    OrchestratorMode.AI_THINKING -> getString(R.string.omnix_notif_thinking)
                    OrchestratorMode.TTS_SPEAKING -> getString(R.string.omnix_notif_speaking)
                    // C-02: ждём голосовое/экранное «да» (в том числе на отправку в облако).
                    OrchestratorMode.AWAITING_CONFIRMATION,
                    OrchestratorMode.AWAITING_PRIVACY_CONSENT -> getString(R.string.omnix_notif_confirm)
                    OrchestratorMode.LIVE_EAR_INTERPRETER -> getString(R.string.omnix_notif_interpreter)
                    OrchestratorMode.PAUSED_CALL_OR_SLEEP -> getString(R.string.omnix_notif_paused)
                }
                if (started.get()) {
                    updateNotification(statusText)
                }
            }
        }
    }

    private fun holdWakeLockWhileNeeded() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val lock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OMNIX:BackgroundVoiceWakeLock")
        // Продление не копит захваты: один release отпускает всё.
        lock.setReferenceCounted(false)
        wakeLock = lock
        // Наушники подключили при погашенном экране: пара узнаётся не сразу, телефон ждёт её не засыпая.
        val settling = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OMNIX:HeadsetCheck")
        settling.setReferenceCounted(false)
        headsetLock = settling
        serviceScope.launch {
            bluetoothAudioRouter.isHeadsetPlugged.collect { if (it) settling.acquire(HEADSET_SETTLE_MS) }
        }
        serviceScope.launch {
            combine(orchestrator.currentMode, settings.wakeWordEnabledFlow) { mode, enabled ->
                mode.needsCpu(wakeListening(enabled, AdminModelStore.isAdmin(this@OmnixVoiceService)) != WakeListening.OFF)
            }.distinctUntilChanged().collectLatest { needed ->
                Log.i(TAG, "keep the phone awake: $needed")
                if (!needed) {
                    if (lock.isHeld) lock.release()
                    return@collectLatest
                }
                while (true) {
                    lock.acquire(WAKELOCK_TIMEOUT_MS)
                    delay(WAKELOCK_RENEW_MS)
                }
            }
        }
    }

    private fun releaseWakeLock() {
        try {
            listOfNotNull(wakeLock, headsetLock).filter { it.isHeld }.forEach { it.release() }
        } catch (e: Exception) {
            Log.e(TAG, "releaseWakeLock: не удалось освободить wake lock", e)
        }
        wakeLock = null
        headsetLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, getString(R.string.omnix_notif_channel_voice), NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.fonovoe_raspoznavanie_klyuchevogo_slova)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    // createNotificationChannel() вызывается из buildNotification (лениво) — это
    // безопасно делать после startForeground, но мы вызываем его один раз в
    // конструкторе нотификации:
    private fun buildNotification(statusText: String): Notification {
        createNotificationChannel()
        val mainIntent = Intent(this, MainActivity::class.java)
        val pendingMain = PendingIntent.getActivity(
            this, 0, mainIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, OmnixVoiceService::class.java).apply { action = ACTION_STOP }
        val pendingStop = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        // Тихая строка в шторке: знак OMNIX, «OMNIX» и одно слово о том, что он делает.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .omnix()
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(statusText)
            .setContentIntent(pendingMain)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_notif_power, getString(R.string.omnix_notif_turn_off), pendingStop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification(text: String) {
        val notification = buildNotification(text)
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        isRunning = false
        started.set(false)
        // Штатная остановка — не сбой запуска.
        startGuard.cleared()
        // Блокировку сна отпускаем первой: если остановка подсистем ниже
        // бросит исключение, телефон всё равно не останется без сна.
        releaseWakeLock()
        // Затем наблюдатели и orchestrator со всеми своими подсистемами
        // (TTS/STT/Wake/Bluetooth).
        serviceScope.cancel()
        runCatching { orchestrator.destroy() }
            .onFailure { Log.e(TAG, "onDestroy: orchestrator.destroy() failed", it) }

        if (receiverRegistered.compareAndSet(true, false)) {
            runCatching { unregisterReceiver(systemEventReceiver) }
                .onFailure { Log.w(TAG, "onDestroy: не удалось unregister receiver", it) }
        }

        unregisterTelephonyListener()
        telephonyExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
