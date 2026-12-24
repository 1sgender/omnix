package com.omnix.assistant.agent.decision

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.pc.PcCommand
import com.omnix.assistant.agent.planner.ExecutionPlan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Проверка команд ИИ (24.12, решение владельца): быстрые правила предлагают действие, а ИИ
 * говорит, об этом ли просит человек. Правила ловят слова, а не смысл: «я дома телефон забыл»
 * и «почему включается фонарик» для них — команды.
 */

/** Действие, которое правила собрали из фразы. */
data class CommandGuess(
    /** Что произойдёт: этот текст видит только ИИ. */
    val action: String,
    /** Вызов, параметры которого ИИ может исправить; null — он отвечает только «да» или «нет». */
    val call: ToolCall? = null
) {
    companion object {
        fun of(call: ToolCall): CommandGuess = CommandGuess(
            action = buildJsonObject {
                put("tool", call.toolId)
                put("arguments", call.arguments)
            }.toString(),
            call = call
        )

        /** Сценарий телефона запускают и фразой без просьбы: «спокойной ночи», «я за рулём». */
        fun of(plan: ExecutionPlan): CommandGuess = CommandGuess(
            action = "сценарий «${plan.goal}»: " +
                plan.steps.joinToString("; ") { it.description.ifBlank { it.toolCall.toolId } } +
                ". Сценарий запускают и обычной фразой без просьбы, например «спокойной ночи», «я за рулём», «я пришёл домой»."
        )

        /** Команды компьютеру ИИ только подтверждает: менять их он не вправе. */
        fun of(command: PcCommand): CommandGuess = CommandGuess(
            action = when (command) {
                is PcCommand.Open -> "открыть на компьютере: ${command.target}"
                is PcCommand.Volume -> "громкость на компьютере"
                is PcCommand.Media -> "управлять музыкой или видео на компьютере: ${command.action}"
                is PcCommand.Power -> "питание компьютера: ${command.action}"
                is PcCommand.Clipboard -> "скопировать текст в буфер компьютера: ${command.text}"
                PcCommand.Screenshot -> "показать снимок экрана компьютера"
                PcCommand.Status -> "сказать, на связи ли компьютер"
                is PcCommand.ClaudeStart -> "передать программе Claude Code на компьютере задание: ${command.prompt}"
                PcCommand.ClaudeStatus -> "сказать, что сейчас делает Claude Code на компьютере"
                PcCommand.ClaudeStop -> "остановить задание Claude Code на компьютере"
            }
        )
    }
}

sealed interface CommandVerdict {
    /** Для журнала: имя класса в сборке для телефона сокращается до одной буквы. */
    val label: String

    data object Confirmed : CommandVerdict {
        override val label = "confirmed"
    }

    data class Corrected(val call: ToolCall) : CommandVerdict {
        override val label get() = "corrected"
    }

    data object NotACommand : CommandVerdict {
        override val label = "not-a-command"
    }

    /** ИИ не ответил или ответил непонятно: команда выполняется по правилам, как раньше. */
    data object NoAnswer : CommandVerdict {
        override val label = "no-answer"
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parse(raw: String, guess: CommandGuess, requiredArguments: Set<String> = emptySet()): CommandVerdict {
            val from = raw.indexOf('{')
            val to = raw.lastIndexOf('}')
            if (from < 0 || to <= from) return NoAnswer
            val answer = runCatching { json.parseToJsonElement(raw.substring(from, to + 1)) as? JsonObject }.getOrNull()
                ?: return NoAnswer
            (answer["ok"] as? JsonPrimitive)?.booleanOrNull?.let { return if (it) Confirmed else NotACommand }
            val calls = (answer["tool_calls"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            val original = guess.call
            if (calls.isEmpty() || original == null) return NoAnswer
            // Другой инструмент или несколько действий сразу — просьба не та, что поняли правила.
            val name = (calls.first()["tool"] as? JsonPrimitive)?.contentOrNull
            if (calls.size > 1 || name != original.toolId) return NotACommand
            val arguments = calls.first()["arguments"] as? JsonObject ?: return Confirmed
            if (arguments.isEmpty() || arguments == original.arguments) return Confirmed
            val kept = original.arguments.filterKeys { it in requiredArguments }
            return Corrected(original.copy(arguments = JsonObject(kept + arguments)))
        }
    }
}

/**
 * Сервер молчит (слабый VPN, старая версия, лимит) — проверка на время отключается, иначе
 * каждая команда ждала бы впустую.
 */
class CommandCheckGate(private val clock: () -> Long) {
    private var misses = 0
    private var pausedUntil = Long.MIN_VALUE

    @Synchronized
    fun isOpen(): Boolean = clock() >= pausedUntil

    @Synchronized
    fun onAnswer() {
        misses = 0
    }

    @Synchronized
    fun onSilence() {
        if (++misses < MAX_MISSES) return
        misses = 0
        pausedUntil = clock() + PAUSE_MS
    }

    private companion object {
        const val MAX_MISSES = 2
        const val PAUSE_MS = 5 * 60_000L
    }
}
