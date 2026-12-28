package com.omnix.assistant.agent.tools.communication

import android.Manifest
import com.omnix.assistant.agent.calls.AndroidPhoneLine
import com.omnix.assistant.agent.calls.CallEntry
import com.omnix.assistant.agent.calls.CallKind
import com.omnix.assistant.agent.calls.CallLogSource
import com.omnix.assistant.agent.calls.PastMoment
import com.omnix.assistant.agent.calls.PhoneLine
import com.omnix.assistant.agent.calls.SpokenPeople
import com.omnix.assistant.agent.contacts.ContactBook
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** «Кто звонил?», «есть пропущенные?», «возьми трубку», «сбрось звонок». */
@Singleton
class CallsTool @Inject constructor(
    private val log: CallLogSource,
    private val line: PhoneLine,
    private val contacts: ContactBook
) : OmniTool {

    override val toolId: String = TOOL_ID
    override val description: String =
        "Журнал звонков и идущий звонок: кто звонил (action=recent), пропущенные (missed), последний звонок (last), " +
            "взять трубку (answer), сбросить или закончить звонок (hang_up). Перезвонить — communication.call"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("description", "recent, missed, last, answer или hang_up")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(ARG_ACTION)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult =
        when ((arguments[ARG_ACTION] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) {
            ANSWER -> control { answer() }
            HANG_UP -> control { hangUp() }
            MISSED -> look { missed(it) }
            LAST -> look { last(it) }
            else -> look { recent(it) }
        }

    private fun control(act: () -> ToolExecutionResult): ToolExecutionResult =
        if (line.canControl()) act()
        else ToolExecutionResult.permissionRequired(
            "Чтобы брать и сбрасывать звонки, разрешите OMNIX управлять ими в окне на экране.",
            AndroidPhoneLine.PERMISSIONS
        )

    private fun answer(): ToolExecutionResult = when {
        !line.isRinging() -> ToolExecutionResult.failure("Сейчас никто не звонит.", NO_CALL)
        line.answer() -> ToolExecutionResult.success("Взял трубку.")
        else -> ToolExecutionResult.failure("Телефон не дал взять трубку.", "ANSWER_FAILED")
    }

    private fun hangUp(): ToolExecutionResult =
        if (line.hangUp()) ToolExecutionResult.success("Сбросил звонок.")
        else ToolExecutionResult.failure("Сейчас нет звонка, который можно закончить.", NO_CALL)

    private fun look(answer: (List<CallEntry>) -> ToolExecutionResult): ToolExecutionResult =
        if (log.hasAccess()) answer(log.latest(SCAN)).copy(staysOnPhone = true)
        else ToolExecutionResult.permissionRequired(SpokenPeople.CALLS_ACCESS, listOf(Manifest.permission.READ_CALL_LOG))

    private fun last(calls: List<CallEntry>): ToolExecutionResult {
        val call = calls.firstOrNull { it.kind != CallKind.OUTGOING } ?: return nobody("В журнале звонков вам никто не звонил.")
        val missed = if (call.kind == CallKind.MISSED) ", вы не ответили" else ""
        return ToolExecutionResult.success(
            "Последним звонил ${name(call)}, ${PastMoment.say(call.atMs)}$missed.",
            data = buildJsonObject {
                put("name", name(call))
                put("number", call.number)
            }
        )
    }

    private fun missed(calls: List<CallEntry>): ToolExecutionResult {
        // На кого уже ответили или кому перезвонили после пропущенного, тот больше не ждёт.
        val since = System.currentTimeMillis() - MISSED_DAYS_MS
        val reached = HashSet<String>()
        val waiting = calls.filter { call ->
            if (call.kind != CallKind.MISSED) reached += call.number
            call.kind == CallKind.MISSED && call.atMs >= since && (call.number.isEmpty() || call.number !in reached)
        }
        if (waiting.isEmpty()) return nobody("Пропущенных звонков нет.")
        return ToolExecutionResult.success("Пропущенные: ${list(waiting)}.")
    }

    private fun recent(calls: List<CallEntry>): ToolExecutionResult {
        val incoming = calls.filter { it.kind != CallKind.OUTGOING }
        if (incoming.isEmpty()) return nobody("В журнале звонков вам никто не звонил.")
        return ToolExecutionResult.success("Вам звонили: ${list(incoming)}.")
    }

    /** Один человек — одна запись: «Давут в 14:20, три раза». Скрытые номера — разные люди. */
    private fun list(calls: List<CallEntry>): String =
        calls.groupBy { it.number.ifEmpty { "hidden:${it.atMs}" } }.values.take(SHOWN).joinToString("; ") { same ->
            val times = if (same.size > 1) ", раз: ${same.size}" else ""
            "${name(same.first())} ${PastMoment.say(same.first().atMs)}$times"
        }

    private fun name(call: CallEntry): String = contacts.nameOf(call.number) ?: call.who

    private fun nobody(text: String) = ToolExecutionResult.success(text)

    companion object {
        const val TOOL_ID = "communication.calls"
        const val ARG_ACTION = "action"
        const val RECENT = "recent"
        const val MISSED = "missed"
        const val LAST = "last"
        const val ANSWER = "answer"
        const val HANG_UP = "hang_up"

        /** Звонка сейчас нет: обычный ответ, а не ошибка. */
        const val NO_CALL = "NO_CALL_NOW"
        private const val SCAN = 60
        private const val SHOWN = 5
        private const val MISSED_DAYS_MS = 7L * 24 * 60 * 60 * 1000
    }
}
