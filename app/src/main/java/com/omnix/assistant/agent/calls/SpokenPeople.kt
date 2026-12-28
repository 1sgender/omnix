package com.omnix.assistant.agent.calls

import android.Manifest
import com.omnix.assistant.agent.contacts.ContactBook
import com.omnix.assistant.agent.messages.sms.SmsInboxSource
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.tools.communication.ContactResolver
import com.omnix.assistant.agent.tools.communication.MessageArgs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Находит в телефоне человека, названного событием ([PhoneReference]), до подтверждения: вопрос
 * «Позвонить Давуту (+993…)?» называет того, кому и правда позвонят, а не «последнего звонившего».
 */
@Singleton
class SpokenPeople @Inject constructor(
    private val calls: CallLogSource,
    private val sms: SmsInboxSource,
    private val contacts: ContactBook
) {
    sealed interface Found {
        /** [event] — что он сделал и когда: «звонил вчера в 18:05». */
        data class Person(val number: String, val name: String?, val event: String) : Found
        data class Nobody(val why: String) : Found
        data class NeedsAccess(val why: String, val permissions: List<String>) : Found
    }

    fun find(reference: PhoneReference, nowMs: Long = System.currentTimeMillis()): Found = when (reference) {
        PhoneReference.LAST_SMS_SENDER -> smsSender(nowMs)
        else -> caller(reference, nowMs)
    }

    private fun caller(reference: PhoneReference, nowMs: Long): Found {
        if (!calls.hasAccess()) return Found.NeedsAccess(CALLS_ACCESS, listOf(Manifest.permission.READ_CALL_LOG))
        val entry = calls.latest(SCAN).firstOrNull {
            when (reference) {
                PhoneReference.LAST_MISSED -> it.kind == CallKind.MISSED
                PhoneReference.LAST_DIALED -> it.kind == CallKind.OUTGOING
                else -> it.kind != CallKind.OUTGOING
            }
        } ?: return Found.Nobody(
            when (reference) {
                PhoneReference.LAST_MISSED -> "В журнале нет пропущенных звонков."
                PhoneReference.LAST_DIALED -> "В журнале нет исходящих звонков."
                else -> "В журнале звонков вам никто не звонил."
            }
        )
        val event = (if (reference == PhoneReference.LAST_DIALED) "вы звонили " else "звонил ") + PastMoment.say(entry.atMs, nowMs)
        val number = ContactResolver.normalizeNumber(entry.number)
        if (!ContactResolver.isValidNormalizedNumber(number)) {
            return Found.Nobody("Последний раз $event, но номер скрыт.")
        }
        return Found.Person(number, contacts.nameOf(number) ?: entry.name, event)
    }

    private fun smsSender(nowMs: Long): Found {
        if (!sms.hasAccess()) return Found.NeedsAccess(SMS_ACCESS, listOf(Manifest.permission.READ_SMS))
        // «TMCELL» и короткие номера служб — не человек, которому пишут или звонят.
        val entry = sms.latest(SCAN).firstOrNull {
            ContactResolver.looksLikePhoneNumber(it.address) && ContactResolver.normalizeNumber(it.address).length >= PERSON_DIGITS
        } ?: return Found.Nobody("Среди последних SMS нет сообщений от людей.")
        return Found.Person(
            number = ContactResolver.normalizeNumber(entry.address),
            name = entry.sender.takeIf { it != entry.address },
            event = "SMS пришла ${PastMoment.say(entry.dateMs, nowMs)}"
        )
    }

    sealed interface Filled {
        data class Call(val call: ToolCall) : Filled
        data class Stop(val result: ToolExecutionResult) : Filled
    }

    /**
     * Ставит в вызов номер вместо слов «последний звонивший». Имя рядом с номером кладёт только
     * телефон: пришедшее со стороны выбрасывается, иначе подтверждение назвало бы одного, а звонок ушёл другому.
     */
    fun fill(call: ToolCall): Filled {
        if (call.toolId !in TO_PERSON) return Filled.Call(call)
        val own = if (MessageArgs.PHONE_NAME in call.arguments) {
            call.copy(arguments = JsonObject(call.arguments - MessageArgs.PHONE_NAME))
        } else {
            call
        }
        val reference = PhoneReference.parse(MessageArgs.recipient(own.arguments)) ?: return Filled.Call(own)
        return when (val found = find(reference)) {
            is Found.Person -> Filled.Call(
                own.copy(
                    arguments = JsonObject(
                        MessageArgs.withoutRecipient(own.arguments) +
                            (MessageArgs.RECIPIENT to JsonPrimitive(found.number)) +
                            (MessageArgs.PHONE_NAME to JsonPrimitive(found.name.orEmpty()))
                    )
                )
            )
            is Found.Nobody -> Filled.Stop(ToolExecutionResult.failure(found.why, NOBODY).copy(staysOnPhone = true))
            is Found.NeedsAccess -> Filled.Stop(ToolExecutionResult.permissionRequired(found.why, found.permissions))
        }
    }

    companion object {
        /** Ответ «в журнале никого нет» — обычная реплика, а не ошибка. */
        const val NOBODY = "NOBODY_IN_LOG"
        const val CALLS_ACCESS = "Чтобы посмотреть, кто звонил, разрешите OMNIX журнал звонков в окне на экране. Он остаётся на телефоне."
        const val SMS_ACCESS = "Чтобы посмотреть, кто писал, разрешите OMNIX доступ к SMS в окне на экране. Текст SMS остаётся на телефоне."
        private const val SCAN = 100
        private const val PERSON_DIGITS = 7
        private val TO_PERSON = setOf("communication.call", "communication.sms", "communication.telegram", "communication.whatsapp", "communication.auto_chat")
    }
}
