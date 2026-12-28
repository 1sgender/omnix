package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.calls.PhoneReference
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.communication.CallsTool
import com.omnix.assistant.agent.tools.communication.ContactsTool
import com.omnix.assistant.agent.tools.communication.MessageArgs
import com.omnix.assistant.agent.tools.device.NotificationsTool
import com.omnix.assistant.agent.tools.device.PhoneScreenTool
import com.omnix.assistant.agent.tools.productivity.CalendarTool
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Просьбы, ответ на которые уже лежит в телефоне: «кто звонил», «добавь последнего звонившего в
 * контакты», «что у меня завтра», «какие уведомления». Работают без интернета и без вопросов.
 */
internal object PhoneLookCommand {

    private const val W0 = "(?<![\\p{L}\\p{N}])"
    private const val W1 = "(?![\\p{L}\\p{N}])"

    private val WHO_CALLED_LAST = Regex(
        "^(?:а\\s+)?(?:(?:скажи|посмотри|глянь)\\s+)?кто\\s+(?:мне\\s+)?(?:(?:последн\\p{L}+|сейчас|только что)\\s+(?:мне\\s+)?(?:раз\\s+)?(?:по)?звонил|" +
            "(?:по)?звонил\\s+(?:мне\\s+)?(?:последн\\p{L}+|только что|сейчас)(?:\\s+раз)?)(?:\\s+мне)?$"
    )
    private val WHO_CALLED = Regex(
        "^(?:а\\s+)?(?:(?:скажи|посмотри|глянь)\\s+)?(?:кто\\s+(?:мне\\s+|нам\\s+)?(?:сегодня\\s+)?(?:по)?звонил(?:\\s+мне)?(?:\\s+сегодня)?|who called(?: me)?|" +
            "мне кто-нибудь звонил|мне звонили|(?:покажи|открой)\\s+(?:последние\\s+)?звонки|последние звонки|журнал звонков)$"
    )
    private val MISSED = Regex(
        "^(?:а\\s+)?(?:(?:есть ли|есть|какие|какие есть|покажи|посмотри|скажи|сколько|были|у меня есть)\\s+)?(?:у меня\\s+)?(?:есть\\s+)?" +
            "пропущенн\\p{L}+(?:\\s+(?:звонк\\p{L}+|вызов\\p{L}*))?$|^(?:any |my )?missed calls$|^jogapsyz jaňlar$"
    )
    private val CALL_BACK = Regex("^(?:перезвони|перезвонить)(?:\\s+(?:ему|ей|им|туда|обратно|пожалуйста))?$|^call (?:him |her |them )?back$")
    private val CALL_BACK_TO = Regex("^(?:пере|по)звони\\s+(.+)$|^набери\\s+(.+)$|^call\\s+(.+)$")
    private val ANSWER = Regex("^(?:ответь|ответить|возьми|прими|подними|бери)\\s+(?:на\\s+)?(?:звонок|вызов|трубку|телефон)$|^(?:answer|pick up)(?: the)?(?: call| phone)?$")
    private val HANG_UP = Regex(
        "^(?:сбрось|отклони|заверши|закончи|прерви|отбей)\\s+(?:звонок|вызов|разговор)$|^(?:положи|повесь|брось)\\s+трубку$|^(?:hang up|decline|end)(?: the)?(?: call)?$"
    )

    private val ADD_CONTACT = Regex("^(?:добавь|добавить|сохрани|сохранить|запиши|записать|занеси|внеси|add|save)$W1\\s+(.+)$")
    private val TO_CONTACTS = Regex("$W0(?:в|во)\\s+(?:мои\\s+)?(?:контакт\\p{L}*|телефонн\\p{L}+\\s+книг\\p{L}+)$W1|$W0(?:to|in)\\s+(?:my\\s+)?contacts$W1|${W0}контакт$W1")
    private val AS_NAME = Regex("$W0(?:как|под именем|с именем|назови(?:\\s+(?:его|ее))?|имя|as)\\s+(.+)$")
    private val NUMBER = Regex("(\\+?\\d[\\d\\s()-]{4,}\\d)")
    private val CONTACT_NOISE = Regex("$W0(?:номер|телефон|новый|контакт|его|ее|мне|пожалуйста|number|new|contact)$W1")

    private val CALENDAR = Regex(
        "^(?:а\\s+)?(?:(?:скажи|посмотри|глянь|покажи|открой|проверь)\\s+)?(?:(?:что|какие|есть ли|есть)\\s+)?(?:у меня\\s+)?(?:есть\\s+|там\\s+|нового\\s+)?" +
            "(?:(?:планы|события|встречи|дела)\\s+)?(?:по|в|на|из)\\s+(?:моем\\s+|моего\\s+)?календар\\p{L}+(?:\\s+(?:есть\\s+)?(?:на\\s+)?(.+))?$"
    )
    private val MY_PLANS = Regex(
        "^(?:а\\s+)?(?:какие\\s+у меня\\s+(?:планы|встречи|события)|(?:какие\\s+)?(?:планы|встречи|события)\\s+у меня|что у меня запланировано|что запланировано|мои планы|мои встречи)" +
            "(?:\\s+(?:на\\s+)?(.+))?$|^что у меня (?:на\\s+)?(сегодня|завтра|послезавтра|(?:этой |следующей )?недел\\p{L})$"
    )
    private val DAY = Regex(
        "^(?:на\\s+|в\\s+|во\\s+)?(?:(?:эт\\p{L}+|следующ\\p{L}+)\\s+)?(?:сегодня|завтра|послезавтра|недел\\p{L}+|месяц|понедельник|вторник|среду|четверг|пятницу|субботу|воскресенье)$"
    )

    private val READ_NOTIFICATIONS = Regex(
        "^(?:а\\s+)?(?:(?:какие|прочитай|прочти|покажи|посмотри|проверь|есть|что за|что в|что по|расскажи)\\s+)(?:у меня\\s+)?(?:есть\\s+)?(?:мои\\s+|новые\\s+|все\\s+|последние\\s+)?" +
            "уведомлени\\p{L}+(?:\\s+(?:есть|пришли|у меня|мне))?$|^(?:read |any |show )(?:my |new )?notifications$"
    )
    private val DISMISS_NOTIFICATIONS =
        Regex("^(?:убери|очисти|смахни|сбрось|закрой|удали|почисти)\\s+(?:все\\s+|мои\\s+)?(?:уведомлени\\p{L}+|шторку)$|^(?:clear|dismiss) (?:all )?(?:my )?notifications$")

    private val ROTATE = Regex("^(включи|выключи|отключи|убери)\\s+(?:авто\\s?поворот|автоматический поворот)(?:\\s+экрана)?$")
    private val SLEEP = Regex("^(?:пусть\\s+)?экран\\s+(?:пусть\\s+)?(?:гаснет|выключается|тухнет)\\s+через\\s+(?:(\\d{1,2})\\s+)?минут\\p{L}?$")
    private val LOCK = Regex("^(?:заблокируй|залочь|запри)(?:\\s+(?:телефон|экран|мой телефон))$|^lock (?:the |my )?(?:phone|screen)$")

    /** @param q фраза строчными буквами, без имени помощника и вежливых слов. */
    fun parse(q: String): ToolCall? {
        val text = q.replace('ё', 'е').trimEnd('?', '.', '!').trim()
        return calls(text) ?: contact(text) ?: calendar(text) ?: notifications(text) ?: screen(text)
    }

    private fun calls(q: String): ToolCall? = when {
        WHO_CALLED_LAST.matches(q) -> calls2(CallsTool.LAST)
        MISSED.matches(q) -> calls2(CallsTool.MISSED)
        WHO_CALLED.matches(q) -> calls2(CallsTool.RECENT)
        ANSWER.matches(q) -> calls2(CallsTool.ANSWER)
        HANG_UP.matches(q) -> calls2(CallsTool.HANG_UP)
        CALL_BACK.matches(q) -> call("последний звонивший")
        else -> CALL_BACK_TO.find(q)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?.takeIf { PhoneReference.parse(it) != null }?.let(::call)
    }

    private fun calls2(action: String) = ToolCall(CallsTool.TOOL_ID, buildJsonObject { put(CallsTool.ARG_ACTION, action) })

    private fun call(who: String) = ToolCall("communication.call", buildJsonObject { put(MessageArgs.RECIPIENT, who) })

    /** «Добавь в контакты последнего позвонившего мне человека [как Давут]», «сохрани номер 865123456 как Мерет». */
    private fun contact(q: String): ToolCall? {
        val body = ADD_CONTACT.find(q)?.groupValues?.get(1) ?: return null
        val number = NUMBER.find(body)
        val named = AS_NAME.find(body)
        val aboutContacts = TO_CONTACTS.containsMatchIn(body)
        val person = named?.let { body.substring(0, it.range.first) } ?: body
        val reference = person.replace(TO_CONTACTS, " ").trim().takeIf { PhoneReference.parse(it) != null }
        // «Добавь молоко в список» и «запиши номер рейса» — не про телефонную книгу.
        if (reference == null && (number == null || !aboutContacts && named == null)) return null
        if (reference != null && !aboutContacts && named == null && "номер" !in body) return null
        val name = named?.groupValues?.get(1)?.replace(TO_CONTACTS, " ")
            ?: if (reference == null && number != null) body.removeRange(number.range).replace(TO_CONTACTS, " ").replace(CONTACT_NOISE, " ") else null
        val cleanName = name?.let { if (number != null) it.replace(number.value, " ") else it }?.split(' ')
            ?.filter { it.isNotBlank() }?.joinToString(" ") { it.replaceFirstChar(Char::uppercase) }?.trim(',', ':', ' ').orEmpty()
        return ToolCall(
            ContactsTool.TOOL_ID,
            buildJsonObject {
                put(ContactsTool.ARG_ACTION, ContactsTool.ACTION_ADD)
                put(ContactsTool.ARG_NUMBER, reference ?: number?.value?.trim().orEmpty())
                if (cleanName.isNotEmpty()) put(ContactsTool.ARG_NAME, cleanName)
            }
        )
    }

    private fun calendar(q: String): ToolCall? {
        val match = CALENDAR.find(q) ?: MY_PLANS.find(q) ?: return null
        val day = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()
        if (day.isNotEmpty() && !DAY.matches(day)) return null
        return ToolCall(
            CalendarTool.TOOL_ID,
            buildJsonObject {
                put(CalendarTool.ARG_ACTION, CalendarTool.ACTION_LIST)
                put(CalendarTool.ARG_DAY, day.ifEmpty { "сегодня" })
            }
        )
    }

    private fun notifications(q: String): ToolCall? {
        val action = when {
            DISMISS_NOTIFICATIONS.matches(q) -> NotificationsTool.DISMISS
            READ_NOTIFICATIONS.matches(q) -> NotificationsTool.LIST
            else -> return null
        }
        return ToolCall(NotificationsTool.TOOL_ID, buildJsonObject { put(NotificationsTool.ARG_ACTION, action) })
    }

    private fun screen(q: String): ToolCall? {
        ROTATE.find(q)?.let { return screenCall(if (it.groupValues[1] == "включи") PhoneScreenTool.ROTATE_ON else PhoneScreenTool.ROTATE_OFF) }
        SLEEP.find(q)?.let { return screenCall(PhoneScreenTool.SLEEP, it.groupValues[1].toIntOrNull() ?: 1) }
        return if (LOCK.matches(q)) screenCall(PhoneScreenTool.LOCK) else null
    }

    private fun screenCall(action: String, minutes: Int? = null) = ToolCall(
        PhoneScreenTool.TOOL_ID,
        buildJsonObject {
            put(PhoneScreenTool.ARG_ACTION, action)
            minutes?.let { put(PhoneScreenTool.ARG_MINUTES, it) }
        }
    )
}
