package com.omnix.assistant.voice.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.audio.MicEffects
import com.omnix.assistant.voice.stt.ReadFailureGuard

/**
 * Свой захват звука синхронного перевода: микрофон телефона, наушника или оба сразу.
 *
 * Для наушника включается режим гарнитуры (SCO) через [BluetoothAudioRouter]. В режиме
 * [LiveMicMode.BOTH] открываются две записи с разными предпочтительными устройствами, и после
 * старта проверяется, откуда звук идёт на самом деле: многие телефоны дают писать только с
 * одного микрофона за раз. Не вышло — слушает телефон, а [Started.notice] называет причину.
 *
 * Кадры по 20 мс уходят в [start]-колбэк из отдельного потока.
 */
class LiveAudioCapture(
    context: Context,
    private val router: BluetoothAudioRouter
) {
    /** [notice] — почему слушает не выбранный микрофон; null — выбранный. */
    data class Started(val mode: LiveMicMode, val notice: MicNotice? = null)

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val mixer = DualMicMixer()

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var phoneRecord: AudioRecord? = null
    private var earbudRecord: AudioRecord? = null
    private var phoneEffects: MicEffects? = null
    @Volatile
    private var usesHeadsetMode = false

    /** Сколько миллисекунд речи (не тишины) уже прошло через захват. */
    @Volatile
    var voicedMs: Long = 0
        private set

    /** Режим, который реально работает (после возможного отката). */
    @Volatile
    var activeMode: LiveMicMode = LiveMicMode.PHONE
        private set

    /**
     * Открывает микрофоны. Блокирует поток на время включения гарнитуры (до ~1 с) —
     * вызывать не из главного потока. null — микрофон недоступен. [onLost] — запись умерла
     * (наушник отключился, микрофон забрали): новых кадров не будет. [onEarbud] — только когда
     * слушают оба: звук наушника до сведения и говорит ли в этом кадре владелец.
     */
    @Synchronized
    fun start(
        requested: LiveMicMode,
        onLost: () -> Unit = {},
        onEarbud: (ShortArray, Boolean) -> Unit = { _, _ -> },
        onFrame: (ShortArray) -> Unit
    ): Started? {
        stop()
        val started = microphones.open(requested) ?: return null
        activeMode = started.mode
        // Только для одного микрофона: в паре владельца узнаём по разнице громкости, усиление её сотрёт.
        if (started.mode == LiveMicMode.PHONE) phoneEffects = phoneRecord?.let { MicEffects.attach(it.audioSessionId) }
        voicedMs = 0
        running = true
        thread = Thread({ loop(onLost, onEarbud, onFrame) }, "omnix-live-capture").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "live capture requested=$requested active=${started.mode} notice=${started.notice}")
        return started
    }

    /** Почему замолчал наушник, который только что слушал. */
    fun whyEarbudSilent(): MicNotice = microphones.whyEarbudSilent()

    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        runCatching { thread?.join(JOIN_MS) }
        if (thread != null && activeMode == LiveMicMode.BOTH) {
            Log.i(TAG, "both microphones: earbud late by ${mixer.delay * 1000 / SAMPLE_RATE} ms, owner frames ${mixer.gatedFrames}")
        }
        thread = null
        releaseRecords()
        if (usesHeadsetMode) {
            router.routeAudioToSpeaker()
            usesHeadsetMode = false
        }
    }

    /** Звук перевода идёт в гарнитуру (SCO): озвучивать надо потоком звонка. */
    val speaksThroughHeadset: Boolean get() = usesHeadsetMode

    private fun loop(onLost: () -> Unit, onEarbud: (ShortArray, Boolean) -> Unit, onFrame: (ShortArray) -> Unit) {
        val failures = ReadFailureGuard()
        val phone = ShortArray(FRAME)
        val earbud = ShortArray(FRAME)
        while (running) {
            val frame = when (activeMode) {
                LiveMicMode.PHONE -> read(phoneRecord, phone)?.copyOf()
                LiveMicMode.EARBUD -> read(earbudRecord, earbud)?.copyOf()
                LiveMicMode.BOTH -> {
                    val p = read(phoneRecord, phone)
                    val e = read(earbudRecord, earbud)
                    if (p != null && e != null) mixer.mix(p, e).also { onEarbud(mixer.heardByEarbud, mixer.ownerSpeaks) } else null
                }
            }
            if (frame == null) {
                if (!running) return
                if (failures.onFailure()) {
                    Log.w(TAG, "microphone lost, mode=$activeMode")
                    onLost()
                    return
                }
                SystemClock.sleep(ReadFailureGuard.BACKOFF_MS)
                continue
            }
            failures.onSuccess()
            if (DualMicMixer.levelDb(frame) > VOICED_DB) voicedMs += FRAME_MS
            onFrame(frame)
        }
    }

    private fun read(record: AudioRecord?, buffer: ShortArray): ShortArray? {
        val r = record ?: return null
        var off = 0
        while (off < buffer.size && running) {
            val n = r.read(buffer, off, buffer.size - off)
            if (n <= 0) return null
            off += n
        }
        return if (off == buffer.size) buffer else null
    }

    private val microphones = object : Microphones {
        override fun hasHeadset() = earbudInput() != null || router.checkHeadsetConnection()

        override fun headsetMode(on: Boolean) {
            usesHeadsetMode = on
            if (on) {
                router.routeAudioToEarbud()
                Thread.sleep(SCO_SETTLE_MS)
            } else {
                router.routeAudioToSpeaker()
            }
        }

        override fun openPhone(): Boolean {
            phoneRecord = build(MediaRecorder.AudioSource.VOICE_RECOGNITION, builtinInput())
            return phoneRecord != null
        }

        override fun openEarbud(): Boolean {
            val device = earbudInput() ?: return false
            earbudRecord = build(MediaRecorder.AudioSource.VOICE_COMMUNICATION, device)
            return comesFrom(earbudRecord, earbud = true)
        }

        override fun eachOnItsOwn() = comesFrom(phoneRecord, earbud = false) && comesFrom(earbudRecord, earbud = true)

        override fun close() = releaseRecords()
    }

    /** Откуда запись идёт на самом деле, видно не сразу после её начала. */
    private fun comesFrom(record: AudioRecord?, earbud: Boolean): Boolean {
        record ?: return false
        repeat(ROUTE_CHECKS) {
            if (record.routedDevice?.let(::isEarbud) == earbud) return true
            Thread.sleep(ROUTE_CHECK_MS)
        }
        Log.i(TAG, "record for ${if (earbud) "earbud" else "phone"} routed to ${record.routedDevice?.type}")
        return false
    }

    @SuppressLint("MissingPermission") // Синхронный перевод запускается только с разрешением на микрофон.
    private fun build(source: Int, device: AudioDeviceInfo?): AudioRecord? = try {
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, FRAME * 2 * BUFFER_FRAMES))
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            null
        } else {
            device?.let { record.setPreferredDevice(it) }
            record.startRecording()
            // Микрофон держит звонок или другое приложение: запись открыта, но не идёт.
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                null
            } else {
                record
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "microphone unavailable: ${e.javaClass.simpleName}")
        null
    }

    private fun releaseRecords() {
        phoneEffects?.release()
        phoneEffects = null
        listOf(phoneRecord, earbudRecord).forEach { record ->
            record?.let {
                runCatching { it.stop() }
                it.release()
            }
        }
        phoneRecord = null
        earbudRecord = null
    }

    private fun builtinInput(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    private fun earbudInput(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { isEarbud(it) }

    private fun isEarbud(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    companion object {
        private const val TAG = "LiveAudioCapture"
        const val SAMPLE_RATE = 16_000
        const val FRAME = 320
        private const val FRAME_MS = 20L
        private const val BUFFER_FRAMES = 8
        private const val SCO_SETTLE_MS = 600L
        private const val ROUTE_CHECKS = 5
        private const val ROUTE_CHECK_MS = 100L
        private const val JOIN_MS = 500L
        private const val VOICED_DB = -45f
    }
}
