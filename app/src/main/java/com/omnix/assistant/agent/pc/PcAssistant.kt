package com.omnix.assistant.agent.pc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Выполняет команду для компьютера и отвечает одной фразой. */
fun interface PcCommands {
    suspend fun run(command: PcCommand): String

    companion object {
        /** Сборка без DI и тесты: компьютера нет. */
        val NONE = PcCommands { PcAssistant.NOT_PAIRED }
    }
}

/**
 * Команды компьютеру голосом и из чата. Вызывается только из разбора слов самого пользователя
 * ([PcCommand.parse]): среди инструментов модели этих команд нет, поэтому чужое письмо
 * или сообщение, попавшее в запрос к ИИ, не может ничего запустить на компьютере.
 */
class PcAssistant(
    private val link: PcLink,
    private val claude: PcClaude,
    private val currentConversation: () -> Long,
    private val showScreenshot: suspend (jpegBase64: String, conversationId: Long) -> Boolean
) : PcCommands {

    override suspend fun run(command: PcCommand): String = when (command) {
        is PcCommand.Open -> answer("open", buildJsonObject { put("target", command.target) }) { data ->
            "Открыл на компьютере: ${data.text("opened") ?: command.target}."
        }
        is PcCommand.Volume -> volume(command)
        is PcCommand.Media -> answer("media", action(command.action)) { "Готово." }
        is PcCommand.Power -> power(link, command.action)
        is PcCommand.Clipboard -> answer("clipboard", buildJsonObject { put("text", command.text) }) {
            "Скопировал на компьютер. Вставьте там через Ctrl+V."
        }
        PcCommand.Screenshot -> screenshot()
        PcCommand.Status -> answer("info") { data -> "Компьютер «${data.text("name")}» на связи.${claudeNow(data)}" }
        is PcCommand.ClaudeStart -> start(command)
        PcCommand.ClaudeStatus -> status()
        PcCommand.ClaudeStop -> when (val reply = claude.stop()) {
            is PcReply.Ok -> "Остановил Claude Code."
            else -> problem(reply)
        }
    }

    private suspend fun answer(op: String, args: JsonObject = EMPTY, text: (JsonObject) -> String): String =
        when (val reply = link.call(op, args)) {
            is PcReply.Ok -> text(reply.data)
            else -> problem(reply)
        }

    private suspend fun volume(command: PcCommand.Volume): String {
        val args = buildJsonObject {
            command.level?.let { put("level", it) }
            command.delta?.let { put("delta", it) }
            command.mute?.let { put("mute", it) }
        }
        return answer("volume", args) { data ->
            val muted = (data["muted"] as? JsonPrimitive)?.booleanOrNull == true
            if (muted) "Звук на компьютере выключен." else "Громкость на компьютере ${(data["level"] as? JsonPrimitive)?.intOrNull ?: 0}%."
        }
    }

    private suspend fun screenshot(): String {
        val conversation = currentConversation()
        val reply = link.call("screenshot")
        if (reply !is PcReply.Ok) return problem(reply)
        val shown = reply.data.text("jpeg")?.let { showScreenshot(it, conversation) } == true
        return if (shown) "Экран компьютера — в чате." else "Не получилось сделать снимок экрана компьютера."
    }

    private suspend fun start(command: PcCommand.ClaudeStart): String {
        val conversation = currentConversation()
        val known = claude.info()
        if (known !is PcReply.Ok) return problem(known)
        val info = PcClaudeInfo.from(known.data)
        if (!info.available) return problem(PcReply.Refused("NO_CLAUDE", ""))
        val project = PcCommand.projectIn(command.prompt, info.projects)
        return when (val reply = claude.start(command.prompt, project, command.fresh, conversation)) {
            is PcReply.Ok -> "Передал Claude Code, проект ${PcJob.from(reply.data["job"])?.project ?: "без имени"}. Ответ придёт сюда, в чат."
            else -> problem(reply, info.projects)
        }
    }

    private suspend fun status(): String {
        val conversation = currentConversation()
        val reply = claude.info()
        if (reply !is PcReply.Ok) return problem(reply)
        val job = PcClaudeInfo.from(reply.data).job ?: return "Claude Code пока ничего не делал. Скажите: «скажи Клоду, чтобы…»."
        return when (job.state) {
            PcJob.State.RUNNING -> {
                claude.resume(conversation)
                "Claude Code ещё работает: ${stepText(job.step)}."
            }
            PcJob.State.STOPPED -> "Claude Code остановлен."
            PcJob.State.DONE, PcJob.State.FAILED -> {
                claude.show(job, conversation)
                when {
                    job.state == PcJob.State.DONE -> "Claude Code закончил. Ответ — в чате."
                    job.needsLogin -> "Claude Code на компьютере вышел из аккаунта. Как войти — в чате."
                    else -> "Claude Code не справился. Подробности — в чате."
                }
            }
        }
    }

    private fun claudeNow(data: JsonObject): String {
        val job = PcJob.from((data["claude"] as? JsonObject)?.get("job"))
        return if (job?.state == PcJob.State.RUNNING) " Claude Code работает: ${stepText(job.step)}." else ""
    }

    companion object {
        private val EMPTY = JsonObject(emptyMap())
        private const val SHOWN_PROJECTS = 5

        const val CANNOT_YET =
            "На компьютере я так пока не умею. Могу открыть программу или сайт, изменить громкость, поставить на паузу, " +
                "показать экран, заблокировать или выключить компьютер."
        const val NOT_PAIRED = "Компьютер не подключён. Его подключает администратор: «Я» → «Для администратора» → «Компьютер»."

        private fun action(name: String) = buildJsonObject { put("action", name) }

        internal suspend fun power(link: PcLink, action: String): String = when (val reply = link.call("power", action(action))) {
            is PcReply.Ok -> when (action) {
                "lock" -> "Компьютер заблокирован."
                "sleep" -> "Компьютер засыпает."
                PcCommand.SHUTDOWN -> "Компьютер выключится через минуту. Передумали — скажите «отмени выключение»."
                PcCommand.RESTART -> "Компьютер перезагрузится через минуту. Передумали — скажите «отмени перезагрузку»."
                else -> "Отменил, компьютер продолжит работать."
            }
            is PcReply.Refused -> if (action == "cancel") "Компьютер и так не собирался выключаться." else problem(reply)
            else -> problem(reply)
        }

        /** «правит app.js», «выполняет: npm test». */
        fun stepText(step: String): String {
            val detail = step.substringAfter(':', "").ifBlank { null }
            return when (step.substringBefore(':')) {
                "edit" -> "правит ${detail ?: "файлы"}"
                "read" -> "читает ${detail ?: "файлы"}"
                "run" -> detail?.let { "выполняет: $it" } ?: "выполняет команду"
                "search" -> detail?.let { "ищет: $it" } ?: "ищет"
                else -> "думает"
            }
        }

        fun problem(reply: PcReply, projects: List<String> = emptyList()): String = when (reply) {
            is PcReply.Ok -> "Готово."
            PcReply.NotPaired -> NOT_PAIRED
            PcReply.Unreachable ->
                "Компьютер не отвечает. Проверьте, что он включён, на нём запущена программа OMNIX и телефон в той же сети Wi-Fi."
            PcReply.Forgotten -> "Этот телефон отключён на компьютере. Подключите его снова: «Я» → «Для администратора» → «Компьютер»."
            is PcReply.Refused -> when (reply.code) {
                "NOT_FOUND" -> "На компьютере нет программы «${reply.message}»."
                "NO_CLAUDE" -> "На компьютере не найден Claude Code. Установите его и перезапустите там программу OMNIX."
                "BUSY" -> "Claude Code ещё занят: «${reply.message}». Можно сказать «останови Клода»."
                "NO_PROJECT" -> noProject(reply.message, projects)
                "NOT_RUNNING" -> "Claude Code сейчас ничего не делает."
                else -> "Компьютер не смог это выполнить."
            }
        }

        private fun noProject(name: String, projects: List<String>): String = when {
            projects.isEmpty() -> "Откройте на компьютере папку проекта в Claude Code и подтвердите, что доверяете ей, — потом повторите."
            else -> "Проекта «$name» на компьютере нет. Есть: ${projects.take(SHOWN_PROJECTS).joinToString(", ")}."
        }
    }
}
