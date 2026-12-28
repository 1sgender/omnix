package com.omnix.assistant.agent.tools.communication

import android.Manifest
import android.content.Context
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessageSpeech
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerReplyPlanner
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.OmnixNotificationListener
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.agent.messages.mail.MailInbox
import com.omnix.assistant.agent.messages.mail.MailReadResult
import com.omnix.assistant.agent.messages.mail.MailSpeech
import com.omnix.assistant.agent.messages.sms.SmsInbox
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** Доступ к уведомлениям: проверка и экран настройки (за интерфейсом — для JVM-тестов). */
interface NotificationAccess {
    fun isGranted(): Boolean
    fun openSettings(): Boolean

    /** Стоит ли мессенджер на телефоне. */
    fun isInstalled(app: MessengerApp): Boolean = true

    /** Открыт ли он сейчас на экране. */
    fun isOpen(app: MessengerApp): Boolean = false
}

@Singleton
class AndroidNotificationAccess @Inject constructor(
    @ApplicationContext private val context: Context
) : NotificationAccess {
    override fun isGranted(): Boolean = OmnixNotificationListener.isEnabled(context)
    override fun openSettings(): Boolean = OmnixNotificationListener.openSettings(context)
    override fun isInstalled(app: MessengerApp): Boolean =
        app.packages.any { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }
    override fun isOpen(app: MessengerApp): Boolean = OmnixAccessibilityService.activePackage() in app.packages
}

internal object MessengerToolText {
    const val ACCESS_NEEDED =
        "Чтобы я читал сообщения из Telegram, WhatsApp, imo и почты, включите OMNIX доступ к уведомлениям. " +
            "Я открыл этот экран: найдите OMNIX и включите переключатель."
    const val ACCESS_NEEDED_NO_SCREEN =
        "Чтобы я читал сообщения, включите OMNIX доступ к уведомлениям: Настройки → Уведомления → Доступ к уведомлениям."
    const val NO_TARGET =
        "Не знаю, кому ответить: нет новых сообщений, на которые можно ответить. Скажите, например, «прочитай сообщения»."
    const val SMS_ACCESS_NEEDED =
        "Чтобы читать все SMS, разрешите OMNIX доступ к SMS в окне на экране. Текст SMS остаётся на телефоне."
    const val CHAT_CLOSED =
        "Ответить через уведомление уже нельзя — чат открыли на телефоне. Откройте мессенджер."

    private val CHATS = setOf(MessengerApp.WHATSAPP, MessengerApp.IMO, MessengerApp.INSTAGRAM, MessengerApp.VIBER, MessengerApp.TELEGRAM)

    /** «Напиши в ватсап…», а его нет: доступ к уведомлениям тут не поможет (Alcatel, 24.12). */
    fun notInstalled(app: MessengerApp?, access: NotificationAccess): ToolExecutionResult? =
        if (app == null || app !in CHATS || access.isInstalled(app)) null
        else ToolExecutionResult.failure("${app.label} не установлен на этом телефоне", "APP_NOT_INSTALLED")

    /** Кому ответить, не нашлось; для названного мессенджера — почему нельзя написать первым. */
    fun noTarget(app: MessengerApp?): String =
        if (app == null || app !in CHATS || app in WRITES_FIRST) NO_TARGET
        else "${onlyReplies(app)} Такого сообщения сейчас нет. $OTHER_WAYS"

    /** Написать первым просят там, где OMNIX умеет только отвечать. */
    fun cannotStart(app: MessengerApp): String =
        if (app in WRITES_FIRST) "Не понял, кому и что написать в ${app.label}. Скажите, например: «напиши Давуту в ${app.label}: скоро буду»."
        else "${onlyReplies(app)} $OTHER_WAYS"

    private fun onlyReplies(app: MessengerApp) = "В ${app.label} я могу только ответить на новое сообщение, написать первым не умею."
    private const val OTHER_WAYS = "Могу отправить SMS, написать в Telegram или WhatsApp."

    /** Где OMNIX открывает чат по номеру и пишет первым. */
    private val WRITES_FIRST = setOf(MessengerApp.TELEGRAM, MessengerApp.WHATSAPP)

    fun isChat(app: MessengerApp): Boolean = app in CHATS

    /**
     * Мессенджер из инструмента, которого нет: `communication.imo`, `communication.viber_send`.
     * ИИ придумывает его по образцу настоящего `communication.telegram`.
     */
    fun inventedTool(toolId: String): MessengerApp? =
        if (!toolId.startsWith(TOOL_PREFIX) || toolId == WhatsAppTool.TOOL_ID) null
        else MessengerApp.fromSpoken(toolId.removePrefix(TOOL_PREFIX).replace('_', ' '))
            ?.takeIf { it in CHATS && it != MessengerApp.TELEGRAM }

    private const val TOOL_PREFIX = "communication."

    fun accessNeeded(access: NotificationAccess): ToolExecutionResult = ToolExecutionResult.userActionRequired(
        summary = if (access.openSettings()) ACCESS_NEEDED else ACCESS_NEEDED_NO_SCREEN,
        reason = "NOTIFICATION_ACCESS_REQUIRED"
    )

    fun string(arguments: JsonObject, key: String): String? =
        (arguments[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    fun app(arguments: JsonObject): MessengerApp? = string(arguments, MessengerVoiceCommand.ARG_APP)?.let { raw ->
        MessengerApp.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) || it.label.equals(raw, ignoreCase = true) }
            ?: MessengerApp.fromSpoken(raw)
    }
}

/** Просьбу написать в мессенджер ИИ понял как действие, которое не сработает: объясняет, почему так не выйдет. */
fun interface MessengerWriteCheck {
    /** Ответ человеку вместо этих действий; null — пусть выполняются. */
    fun refusal(phrase: String, toolIds: List<String>): String?

    companion object {
        val NONE = MessengerWriteCheck { _, _ -> null }
    }
}

/**
 * «Напиши в ватсап Давуту привет» без WhatsApp на телефоне предлагало «ввести в активное поле текст
 * „привет“» (Alcatel, 25.12). Печатать есть куда, только когда сам мессенджер уже открыт.
 *
 * В другой раз на ту же просьбу ИИ придумал инструмент `communication.whatsapp`, и человек увидел
 * «Инструмент … не зарегистрирован в системе».
 */
@Singleton
class OpenMessengerWriteCheck @Inject constructor(private val access: NotificationAccess) : MessengerWriteCheck {

    override fun refusal(phrase: String, toolIds: List<String>): String? {
        toolIds.firstNotNullOfOrNull(MessengerToolText::inventedTool)?.let { app ->
            return MessengerToolText.notInstalled(app, access)?.let { "${it.summary}." } ?: MessengerToolText.cannotStart(app)
        }
        if (toolIds.firstOrNull() != TYPE_TEXT) return null
        val app = MessengerApp.fromSpoken(phrase)?.takeIf { MessengerToolText.isChat(it) } ?: return null
        MessengerToolText.notInstalled(app, access)?.let { return "${it.summary}." }
        return if (access.isOpen(app)) null else MessengerToolText.cannotStart(app)
    }

    private companion object {
        const val TYPE_TEXT = "accessibility.type_text"
    }
}

/**
 * Читает вслух новые сообщения: мессенджеры — из уведомлений, SMS — весь ящик
 * телефона ([SmsInbox], доступ READ_SMS), почта — весь ящик по IMAP ([MailInbox]),
 * если он подключён. Без облака: текст сообщений не покидает телефон, если
 * инструмент вызван голосовой командой.
 */
@Singleton
class MessengerReadTool @Inject constructor(
    private val store: IncomingMessageStore,
    private val access: NotificationAccess,
    private val sms: SmsInbox,
    private val mail: MailInbox
) : OmniTool {

    override val toolId: String = MessengerVoiceCommand.READ_TOOL_ID
    override val description: String =
        "Читает новые сообщения и письма: Telegram, WhatsApp, imo, Instagram, Viber (по уведомлениям), " +
            "все SMS телефона и весь почтовый ящик, если почта подключена"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = true

    // Почтовый сервер может отвечать медленно (VPN): соединение, вход, поиск, письма.
    override val executionTimeoutMs: Long = 45_000L

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(MessengerVoiceCommand.ARG_APP) {
                put("type", "string")
                put("description", "Мессенджер: telegram, whatsapp, imo, instagram, viber, sms, gmail (почта). Пусто — все")
            }
            putJsonObject(MessengerVoiceCommand.ARG_SENDER) {
                put("type", "string")
                put("description", "Имя отправителя или группы, если спросили про конкретного человека")
            }
            putJsonObject(MessengerVoiceCommand.ARG_ALL) {
                put("type", "boolean")
                put("description", "true — повторить и уже прочитанные сообщения")
            }
            putJsonObject(MessengerVoiceCommand.ARG_IMPORTANT) {
                put("type", "boolean")
                put("description", "true — спросили про важное (в любом канале: SMS, мессенджеры, почта, или без канала — по всем сразу). Тогда читаются сообщения от людей за неделю, а реклама, банк, коды и группы только считаются. Ставь true при любом «важное/важные/важного», даже с опечаткой")
            }
        }
        put("required", buildJsonArray { })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val app = MessengerToolText.app(arguments)
        val sender = MessengerToolText.string(arguments, MessengerVoiceCommand.ARG_SENDER)
        val includeHeard = (arguments[MessengerVoiceCommand.ARG_ALL] as? JsonPrimitive)?.booleanOrNull == true
        val important = (arguments[MessengerVoiceCommand.ARG_IMPORTANT] as? JsonPrimitive)?.booleanOrNull == true

        // «Какие важные сообщения пришли» без названного канала — сводка по всем:
        // мессенджеры, SMS и почта, в каждом только письма и сообщения от людей.
        if (important && sender == null && app == null) return readImportantEverywhere()
        if (app == MessengerApp.SMS) return readSms(sender, includeHeard, important)
        if (app == MessengerApp.GMAIL && mail.isConnected()) return readMail(sender, includeHeard, important)
        if (!access.isGranted()) {
            // «Что написал Ахмед» без доступа к уведомлениям: SMS от него всё равно прочитаем.
            if (app == null && sender != null && sms.hasAccess() && sms.knowsSender(sender)) return readSms(sender, true)
            return MessengerToolText.accessNeeded(access)
        }

        if (important && sender == null) {
            val found = store.important(app, sinceMs = System.currentTimeMillis() - IMPORTANT_WINDOW_MS)
            store.markHeard(found.messages.map { it.id })
            found.messages.lastOrNull()?.let { store.rememberTarget(it) }
            return ToolExecutionResult.success(
                summary = MessageSpeech.importantChats(found.messages, found.skippedGroups),
                data = buildJsonObject { put("count", found.messages.size) }
            )
        }
        var list = store.unheard(app, sender)
        if (list.isEmpty() && (includeHeard || sender != null)) list = store.recent(app, sender, limit = HISTORY_LIMIT)
        if (list.isEmpty()) {
            // Отправитель не писал в мессенджеры, но есть в SMS — весь ящик SMS.
            if (app == null && sender != null && sms.hasAccess() && sms.knowsSender(sender)) return readSms(sender, true)
            val none = MessageSpeech.noNew(app, sender)
            return ToolExecutionResult.success(
                summary = if (app == MessengerApp.GMAIL) "$none ${MailSpeech.NOT_CONNECTED_HINT}" else none,
                data = buildJsonObject { put("count", 0) }
            )
        }
        store.markHeard(list.map { it.id })
        store.rememberTarget(list.last())
        return ToolExecutionResult.success(
            summary = MessageSpeech.describe(list),
            data = buildJsonObject { put("count", list.size) }
        )
    }

    /** Сводка важного по всем каналам; канал без доступа просто пропускается. */
    private suspend fun readImportantEverywhere(): ToolExecutionResult {
        val now = System.currentTimeMillis()
        val parts = mutableListOf<String>()
        var count = 0
        if (access.isGranted()) {
            val chats = store.important(null, sinceMs = now - IMPORTANT_WINDOW_MS)
            val personal = chats.messages.filter { it.app != MessengerApp.GMAIL || !mail.isConnected() }
            if (personal.isNotEmpty()) {
                store.markHeard(personal.map { it.id })
                store.rememberTarget(personal.last())
                parts += MessageSpeech.importantChats(personal, chats.skippedGroups)
                count += personal.size
            }
        }
        if (sms.hasAccess()) {
            val found = sms.important(now)
            if (found.messages.isNotEmpty()) {
                sms.markHeard(found.messages.map { it.id })
                parts += MessageSpeech.importantSms(SmsInbox.toSpoken(found.messages), found.skippedService)
                count += found.messages.size
            }
        }
        if (mail.isConnected()) {
            val letters = mail.read(newOnly = true)
            if (letters is MailReadResult.Messages && letters.messages.isNotEmpty()) {
                mail.markHeard(letters.messages.map { it.key })
                parts += MailSpeech.describe(letters.messages, letters.newOnly, skippedBulk = letters.skippedBulk)
                count += letters.messages.size
            }
        }
        val summary = parts.joinToString(" ").ifEmpty { "Важного ничего нет: ни в мессенджерах, ни в SMS, ни в почте." }
        return ToolExecutionResult.success(summary = summary, data = buildJsonObject { put("count", count) })
    }

    /** Весь ящик SMS телефона; без доступа — системный запрос READ_SMS и повтор команды. */
    private fun readSms(sender: String?, includeHeard: Boolean, important: Boolean = false): ToolExecutionResult {
        if (!sms.hasAccess()) {
            return ToolExecutionResult.permissionRequired(
                summary = MessengerToolText.SMS_ACCESS_NEEDED,
                permissions = listOf(Manifest.permission.READ_SMS)
            )
        }
        // «Какие важные SMS пришли»: SMS от людей за неделю, сервисные только считаем.
        if (important && sender == null) {
            val found = sms.important(System.currentTimeMillis())
            sms.markHeard(found.messages.map { it.id })
            return ToolExecutionResult.success(
                summary = MessageSpeech.importantSms(SmsInbox.toSpoken(found.messages), found.skippedService),
                data = buildJsonObject { put("count", found.messages.size) }
            )
        }
        var list = sms.unheard(sender)
        val fresh = list.isNotEmpty()
        if (!fresh && (includeHeard || sender != null)) list = sms.recent(sender)
        if (list.isEmpty()) {
            return ToolExecutionResult.success(
                summary = MessageSpeech.noNew(MessengerApp.SMS, sender),
                data = buildJsonObject { put("count", 0) }
            )
        }
        sms.markHeard(list.map { it.id })
        // Те же SMS из уведомлений больше не «новые».
        store.markHeard(store.unheard(MessengerApp.SMS).map { it.id })
        return ToolExecutionResult.success(
            summary = MessageSpeech.describe(SmsInbox.toSpoken(list), announceCount = fresh),
            data = buildJsonObject { put("count", list.size) }
        )
    }

    private suspend fun readMail(sender: String?, includeHeard: Boolean, important: Boolean): ToolExecutionResult {
        val newOnly = !includeHeard && sender == null
        val result = when (val first = mail.read(newOnly = newOnly, important = important, sender = sender)) {
            // Новых нет, но спросили про человека — последние письма от него.
            is MailReadResult.Messages ->
                if (first.messages.isEmpty() && sender != null && newOnly) mail.read(newOnly = false, sender = sender) else first
            else -> first
        }
        return when (result) {
            is MailReadResult.Messages -> {
                if (result.messages.isEmpty()) {
                    val text = if (result.newOnly) MailSpeech.noNew(sender, important) else MailSpeech.noRecent(sender)
                    return ToolExecutionResult.success(summary = text, data = buildJsonObject { put("count", 0) })
                }
                mail.markHeard(result.messages.map { it.key })
                // Те же письма из уведомлений Gmail больше не «новые».
                store.markHeard(store.unheard(MessengerApp.GMAIL).map { it.id })
                ToolExecutionResult.success(
                    summary = MailSpeech.describe(result.messages, result.newOnly, important, result.skippedBulk),
                    data = buildJsonObject { put("count", result.messages.size) }
                )
            }
            is MailReadResult.Failed -> ToolExecutionResult.failure(MailSpeech.failed(result.kind), "MAIL_${result.kind.name}")
            MailReadResult.NotConnected -> ToolExecutionResult.failure(MailSpeech.NOT_CONNECTED_HINT, "MAIL_NOT_CONNECTED")
        }
    }

    private companion object {
        const val HISTORY_LIMIT = 3
        /** «Важное» — за последнюю неделю. */
        const val IMPORTANT_WINDOW_MS = 7L * 24 * 60 * 60 * 1000
    }
}

/**
 * Отвечает в чат мессенджера через кнопку «Ответить» уведомления — как из шторки.
 * Отправка необратима: подтверждение спрашивает [com.omnix.assistant.agent.policy.ActionPolicyEngine]
 * (категория MESSAGE, как у SMS).
 */
@Singleton
class MessengerReplyTool @Inject constructor(
    private val store: IncomingMessageStore,
    private val access: NotificationAccess,
    private val whatsApp: WhatsAppTool
) : OmniTool {

    override val executionTimeoutMs: Long = whatsApp.executionTimeoutMs
    override val toolId: String = MessengerVoiceCommand.REPLY_TOOL_ID
    override val description: String =
        "Отвечает на сообщение в Telegram, WhatsApp, imo и других мессенджерах через уведомление"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    // Как у SMS: ответ уходит адресату, которого назвал пользователь, и только после
    // подтверждения; приватный режим (облако) его не блокирует.
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(MessengerVoiceCommand.ARG_MESSAGE) {
                put("type", "string")
                put("description", "Текст ответа")
            }
            putJsonObject(MessengerVoiceCommand.ARG_RECIPIENT) {
                put("type", "string")
                put("description", "Кому ответить (имя отправителя или группы). Пусто — в последний прочитанный чат")
            }
            putJsonObject(MessengerVoiceCommand.ARG_APP) {
                put("type", "string")
                put("description", "Мессенджер, если назван: telegram, whatsapp, imo, instagram, viber, sms, gmail")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(MessengerVoiceCommand.ARG_MESSAGE)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val app = MessengerToolText.app(arguments)
        MessengerToolText.notInstalled(app, access)?.let { return it }
        val message = MessageArgs.message(arguments)
        val recipient = MessageArgs.recipient(arguments)
        val target = if (access.isGranted()) resolveTarget(arguments) else null
        // «Напиши Давуту в ватсап», а он ещё не писал: открываем чат по номеру из контактов.
        if (target == null && app == MessengerApp.WHATSAPP && recipient.isNotEmpty() && message.isNotEmpty()) {
            return whatsApp.send(recipient, message)
        }
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        if (message.isEmpty()) return ToolExecutionResult.failure("Не понял, что ответить", "MISSING_MESSAGE")
        if (message.length > MAX_CHARS) {
            return ToolExecutionResult.failure("Ответ слишком длинный: максимум $MAX_CHARS символов", "MESSAGE_TOO_LONG")
        }

        target ?: return ToolExecutionResult.failure(MessengerToolText.noTarget(app), "NO_REPLY_TARGET")
        val channel = store.channelFor(target)
            ?: return ToolExecutionResult.failure(MessengerToolText.CHAT_CLOSED, "REPLY_CHANNEL_GONE")
        if (!channel.send(message)) {
            return ToolExecutionResult.failure(
                "${target.app.label} не принял ответ. Откройте чат «${target.label}» и ответьте вручную",
                "REPLY_REJECTED"
            )
        }
        store.markChatHeard(target.notificationKey)
        return ToolExecutionResult.success(
            summary = "Ответил в чат «${target.label}», ${target.app.label}",
            data = buildJsonObject {
                put("app", target.app.label)
                put("chat", target.label)
            }
        )
    }

    /**
     * Голосовая команда уже выбрала чат ([MessengerVoiceCommand.ARG_TARGET_KEY]) и
     * показала его в подтверждении; вызов облачной модели — ищем по имени.
     */
    private fun resolveTarget(arguments: JsonObject): ReplyTarget? {
        val app = MessengerToolText.app(arguments)
        val key = MessengerToolText.string(arguments, MessengerVoiceCommand.ARG_TARGET_KEY)
        val recipient = MessageArgs.recipient(arguments).ifEmpty { null }
        if (key != null) {
            val label = recipient ?: return null
            val resolvedApp = app ?: return null
            return ReplyTarget(key, resolvedApp, label)
        }
        return when (val plan = MessengerReplyPlanner(store).plan("", app, recipient)) {
            is MessengerReplyPlanner.Plan.AskText -> plan.target
            is MessengerReplyPlanner.Plan.Send -> plan.target
            MessengerReplyPlanner.Plan.NoTarget -> null
        }
    }

    private companion object {
        const val MAX_CHARS = 2_000
    }
}
