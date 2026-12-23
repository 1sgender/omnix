package com.omnix.assistant.agent.pc

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Задание Claude Code на компьютере. [step] — «edit:app.js», «run:npm test»; [text] — последний ответ;
 * [needsLogin] — Claude Code там вышел из аккаунта.
 */
data class PcJob(
    val id: String,
    val project: String,
    val prompt: String,
    val state: State,
    val step: String,
    val text: String,
    val needsLogin: Boolean = false
) {
    enum class State { RUNNING, DONE, FAILED, STOPPED }

    companion object {
        fun from(json: JsonElement?): PcJob? {
            val job = json as? JsonObject ?: return null
            return PcJob(
                id = job.text("id") ?: return null,
                project = job.text("project").orEmpty(),
                prompt = job.text("prompt").orEmpty(),
                state = State.entries.firstOrNull { it.name.equals(job.text("state"), ignoreCase = true) } ?: return null,
                step = job.text("step").orEmpty(),
                text = job.text("text").orEmpty(),
                needsLogin = job.text("reason") == "LOGIN"
            )
        }
    }
}

/** Claude Code на компьютере: установлен ли, какие проекты доступны и что он сейчас делает. */
data class PcClaudeInfo(val available: Boolean, val projects: List<String>, val job: PcJob?) {
    companion object {
        fun from(json: JsonObject): PcClaudeInfo = PcClaudeInfo(
            available = (json["available"] as? JsonPrimitive)?.booleanOrNull == true,
            projects = (json["projects"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
            job = PcJob.from(json["job"])
        )
    }
}

/** Что видит пользователь: уведомление, пока Claude Code работает, и итог в чате. */
interface PcClaudeView {
    fun onRunning(job: PcJob)
    suspend fun onFinished(job: PcJob, conversationId: Long)
    fun onLost()
}

/**
 * Задания для Claude Code: отправляет на компьютер и следит, пока он не закончит. Связь может
 * пропадать (телефон ушёл из дома, компьютер уснул) — работа на компьютере при этом идёт,
 * а итог приходит, когда связь вернётся.
 */
class PcClaude(
    private val link: PcLink,
    private val store: PcStore,
    private val view: PcClaudeView,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _job = MutableStateFlow<PcJob?>(null)
    val job: StateFlow<PcJob?> = _job.asStateFlow()
    private var watching: Job? = null

    suspend fun info(): PcReply = link.call("claude.status").also { reply ->
        if (reply is PcReply.Ok) _job.value = PcClaudeInfo.from(reply.data).job
    }

    /** [project] null — выбранный на экране «Компьютер» или последний на компьютере. */
    suspend fun start(prompt: String, project: String?, fresh: Boolean, conversationId: Long): PcReply {
        val chosen = project ?: withContext(dispatcher) { store.project }
        val reply = link.call(
            "claude.start",
            buildJsonObject {
                put("prompt", prompt)
                chosen?.let { put("project", it) }
                put("fresh", fresh)
            }
        )
        val job = (reply as? PcReply.Ok)?.let { PcJob.from(it.data["job"]) } ?: return reply
        _job.value = job
        follow(job.id, conversationId)
        return reply
    }

    suspend fun stop(): PcReply = link.call("claude.stop")

    /** Продолжает следить за заданием, о котором узнали заново: приложение перезапускалось. */
    fun resume(conversationId: Long) {
        val running = _job.value?.takeIf { it.state == PcJob.State.RUNNING } ?: return
        if (watching?.isActive != true) follow(running.id, conversationId)
    }

    private fun follow(jobId: String, conversationId: Long) {
        watching?.cancel()
        watching = scope.launch {
            var failures = 0
            while (failures < MAX_FAILURES) {
                try {
                    link.watch { job ->
                        failures = 0
                        onJob(job, jobId, conversationId)
                    }
                    return@launch
                } catch (_: IOException) {
                    failures++
                } catch (_: GeneralSecurityException) {
                    break
                }
                delay(RETRY_MS)
            }
            view.onLost()
        }
    }

    /** true — задание ещё идёт. */
    private suspend fun onJob(job: PcJob, jobId: String, conversationId: Long): Boolean {
        _job.value = job
        // На компьютере уже другое задание: его ведёт тот, кто его дал.
        if (job.id != jobId) {
            view.onLost()
            return false
        }
        if (job.state == PcJob.State.RUNNING) {
            view.onRunning(job)
            return true
        }
        show(job, conversationId)
        return false
    }

    /** Итог задания — в чат, один раз. */
    suspend fun show(job: PcJob, conversationId: Long) {
        if (store.shownJob == job.id) return
        store.shownJob = job.id
        view.onFinished(job, conversationId)
    }

    private companion object {
        const val RETRY_MS = 6_000L

        /** Около получаса без связи: дальше итог — по вопросу «что там у Клода?». */
        const val MAX_FAILURES = 300
    }
}
