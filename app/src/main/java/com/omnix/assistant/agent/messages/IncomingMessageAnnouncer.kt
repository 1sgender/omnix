package com.omnix.assistant.agent.messages

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.omnix.assistant.agent.messages.autochat.AutoChatState
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.orchestrator.VoiceInteractionOrchestrator
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Настройка «Читать новые сообщения вслух» (в наушниках). */
@Singleton
class MessengerSettings @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _announce = MutableStateFlow(prefs.getBoolean(KEY_ANNOUNCE, true))

    val announceFlow: StateFlow<Boolean> = _announce.asStateFlow()
    val announceEnabled: Boolean get() = _announce.value

    fun setAnnounce(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ANNOUNCE, enabled).apply()
        _announce.value = enabled
    }

    private companion object {
        const val PREFS = "omnix_messenger"
        const val KEY_ANNOUNCE = "announce_in_headset"
    }
}

/**
 * Смотрит ли пользователь в телефон. Сообщения читаются вслух, только когда нет: при
 * включённом экране их видно и так (просьба владельца 22.12).
 */
@Singleton
class ScreenGate @Inject constructor(@ApplicationContext private val context: Context) {

    fun isScreenOn(): Boolean = context.getSystemService(PowerManager::class.java)?.isInteractive ?: false

    /**
     * Экран погашен, либо его на миг зажгло само уведомление: телефон при этом заблокирован, а в
     * момент прихода сообщения ([wasOff]) экран не горел.
     */
    fun maySpeak(wasOff: Boolean): Boolean = decide(wasOff, isScreenOn(), isLocked())

    private fun isLocked(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false

    companion object {
        fun decide(wasOff: Boolean, screenOn: Boolean, locked: Boolean): Boolean = !screenOn || (wasOff && locked)
    }
}

/**
 * «OMNIX пишет первым»: новое сообщение в мессенджере звучит в наушнике само —
 * «Мама в Telegram: «Ты где?». Ответить?» — и следующая фраза становится ответом
 * (с обычным подтверждением перед отправкой).
 *
 * Говорит только в наушниках, при выключенном экране и когда OMNIX свободен: несколько сообщений подряд
 * собираются в одну фразу, один чат — не чаще раза в [CHAT_COOLDOWN_MS]. Что не
 * прозвучало, остаётся новым: «прочитай сообщения» прочитает его позже.
 */
@Singleton
class IncomingMessageAnnouncer @Inject constructor(
    private val settings: MessengerSettings,
    private val bluetooth: BluetoothAudioRouter,
    private val orchestrator: Lazy<VoiceInteractionOrchestrator>,
    private val store: IncomingMessageStore,
    private val screen: ScreenGate,
    private val autoChat: AutoChatState
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pending = ArrayList<IncomingMessage>()
    private val lastAnnouncedAt = HashMap<String, Long>()
    private var flushJob: Job? = null

    /** Экран не горел, когда пришло первое сообщение пачки. */
    private var arrivedInDark = false

    fun onNewMessages(added: List<IncomingMessage>) {
        if (!settings.announceEnabled) return
        val now = System.currentTimeMillis()
        // История чата, пришедшая вместе с новым уведомлением, вслух не читается.
        // Чат, в котором OMNIX сейчас отвечает сам, — тоже: иначе он читал бы и отвечал одновременно.
        val fresh = added.filter { now - it.postedAt < FRESH_MS && !autoChat.handles(it) }
        if (fresh.isEmpty()) return
        val dark = !screen.isScreenOn()
        synchronized(pending) {
            if (pending.isEmpty()) arrivedInDark = dark
            pending.addAll(fresh)
        }
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(DEBOUNCE_MS)
            flush()
        }
    }

    private fun flush() {
        val batch = synchronized(pending) { pending.toList().also { pending.clear() } }
        if (batch.isEmpty() || !settings.announceEnabled) return
        if (!screen.maySpeak(arrivedInDark)) return
        // Свежая проверка выходов: флаг роутера мог не обновиться, если служба голоса спала.
        if (!bluetooth.checkHeadsetConnection()) return

        val stillNew = store.unheard().mapTo(HashSet()) { it.id }
        val now = System.currentTimeMillis()
        val toSay = batch.filter { it.id in stillNew }
            .filter { now - (lastAnnouncedAt[it.notificationKey] ?: 0L) > CHAT_COOLDOWN_MS }
            .takeLast(MAX_ANNOUNCED)
        if (toSay.isEmpty()) return

        val chats = toSay.map { it.notificationKey }.distinct()
        val last = toSay.last()
        val target = ReplyTarget(last.notificationKey, last.app, last.conversation ?: last.sender)
        val offerReply = chats.size == 1 && store.channelFor(target) != null
        val text = MessageSpeech.announce(toSay, offerReply)

        if (orchestrator.get().announceProactively(text)) {
            store.markHeard(toSay.map { it.id })
            store.rememberTarget(last)
            if (offerReply) store.armReplyDialog(target)
            chats.forEach { lastAnnouncedAt[it] = now }
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 1_500L
        const val FRESH_MS = 3 * 60 * 1000L
        const val CHAT_COOLDOWN_MS = 30_000L
        const val MAX_ANNOUNCED = 3
    }
}
