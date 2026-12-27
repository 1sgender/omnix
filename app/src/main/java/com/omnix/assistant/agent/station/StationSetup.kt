package com.omnix.assistant.agent.station

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.security.SecureRandom

/** Что телефон делает с колонкой; порядок — порядок шагов на экране. */
enum class StationStep { SIGN_IN, CONNECT, WAKE_WORD, ASSISTANT, VOICE }

sealed interface StationOutcome {
    /** [spoke] — колонка вслух ответила голосом OMNIX. */
    data class Done(val spoke: Boolean) : StationOutcome

    /** На колонке уже есть пароль, и телефон его не знает. */
    data class NeedsPassword(val wrong: Boolean) : StationOutcome

    /** Первый пароль колонка принимает только полчаса после включения. */
    data object NeedsRestart : StationOutcome
    data object TooManyTries : StationOutcome

    /** Колонка не видит сервер OMNIX: нужен VPN на самой колонке. */
    data object NeedsVpn : StationOutcome
    data object VpnRefused : StationOutcome

    /** Колонка не скачала недостающую часть своей программы. */
    data object NoDownload : StationOutcome
    data class Refused(val problem: StationProblem) : StationOutcome

    /** Колонка перестала отвечать. */
    data object Lost : StationOutcome

    /** Причина словами самой колонки. */
    data class Failed(val reason: String) : StationOutcome
}

/** Дополнение OMNIX и слово «Омни», которые телефон кладёт на колонку. */
interface StationPackage {
    /** Архив дополнения для YaJarvis. */
    fun plugin(): ByteArray
    fun wakeWord(): ByteArray
}

/** Пароли настроек колонок: их придумал телефон или ввёл человек. */
interface StationStore {
    /** Последний подошедший пароль: у колонок одного дома он обычно общий. */
    var lastPassword: String?
    fun password(stationId: String): String?
    fun savePassword(stationId: String, password: String)
    fun forget(stationId: String)

    class InMemory : StationStore {
        private val passwords = HashMap<String, String>()
        override var lastPassword: String? = null
        override fun password(stationId: String): String? = passwords[stationId]
        override fun savePassword(stationId: String, password: String) {
            passwords[stationId] = password
        }
        override fun forget(stationId: String) {
            passwords.remove(stationId)
        }
    }
}

/**
 * Превращает колонку с YaJarvis в OMNIX: всё, что человек иначе делал бы в её настройках руками.
 * Каждый шаг можно повторить: уже сделанное колонка узнаёт и не удваивает.
 */
class StationSetup(
    private val network: StationNetwork,
    private val api: StationApi,
    private val files: StationPackage,
    private val store: StationStore,
    private val io: CoroutineDispatcher,
    /** Пауза между повторами; в тестах — ноль. */
    private val pauseMs: Long = 3_000
) {
    private class Stop(val outcome: StationOutcome) : Exception()

    /**
     * [password] — пароль, который ввёл человек; [vpn] — ссылка VPN для колонки, если без него
     * она не видит сервер.
     */
    suspend fun run(
        station: FoundStation,
        password: String? = null,
        vpn: String? = null,
        onStep: (StationStep) -> Unit = {}
    ): StationOutcome = withContext(io) {
        val panel = StationPanel(network, station, io)
        try {
            onStep(StationStep.SIGN_IN)
            val accepted = signIn(panel, password)
            onStep(StationStep.CONNECT)
            connect(panel, accepted, vpn)
            onStep(StationStep.WAKE_WORD)
            val word = wakeWord(panel)
            onStep(StationStep.ASSISTANT)
            assistant(panel, word)
            onStep(StationStep.VOICE)
            StationOutcome.Done(spoke = greet(panel))
        } catch (stop: Stop) {
            stop.outcome
        } catch (_: IOException) {
            StationOutcome.Lost
        }
    }

    /** Возвращает пароль, с которым колонка пустила. */
    private suspend fun signIn(panel: StationPanel, typed: String?): String {
        val fresh = panel.get("/api/state").status == PASSWORD_NOT_SET
        val password = typed ?: store.lastPassword ?: if (fresh) newPassword() else throw Stop(StationOutcome.NeedsPassword(wrong = false))
        val reply = panel.post(if (fresh) "/api/setup" else "/api/login", buildJsonObject { put("password", password) })
        when (reply.status) {
            200 -> Unit
            401 -> throw Stop(StationOutcome.NeedsPassword(wrong = typed != null))
            403 -> throw Stop(StationOutcome.NeedsRestart)
            429 -> throw Stop(StationOutcome.TooManyTries)
            else -> throw Stop(StationOutcome.Failed(reply.error))
        }
        store.lastPassword = password
        return password
    }

    private suspend fun connect(panel: StationPanel, password: String, vpn: String?) {
        val model = (panel.get("/api/state").required().body["speaker"] as? JsonObject)?.text("model").orEmpty()
        if (vpn != null) useVpn(panel, vpn.trim())
        retried { panel.file("POST", "/api/plugins/upload", files.plugin()) }.required()
        val invite = when (val answer = api.invite(model)) {
            is StationAnswer.Ok -> answer.value
            is StationAnswer.Refused -> throw Stop(StationOutcome.Refused(answer.problem))
        }
        panel.post("/api/plugins/$PLUGIN/settings", buildJsonObject { put("code", invite.code) }).required()
        enable(panel, PLUGIN)
        repeat(CHECKS) { attempt ->
            // Сразу после включения дополнение ещё запускается, а сеть на колонке просыпается не с первого раза.
            if (attempt > 0) delay(pauseMs)
            val reply = panel.post("/api/plugins/$PLUGIN/actions/check")
            val said = reply.body.text("message")
            if (said == CONNECTED) {
                store.savePassword(invite.id, password)
                return
            }
            if (attempt == CHECKS - 1) {
                throw Stop(if (NO_CONNECTION in said) StationOutcome.NeedsVpn else StationOutcome.Failed(said.ifEmpty { reply.error }))
            }
        }
    }

    /** [link] — ссылка сервера (vless://…) или подписки (https://…), та же, что в приложении VPN на телефоне. */
    private suspend fun useVpn(panel: StationPanel, link: String) {
        module(panel, "vpn")
        val reply = if (link.startsWith("http", ignoreCase = true)) subscription(panel, link) else panel.put("/api/vless", buildJsonObject { put("link", link) })
        if (!reply.ok) throw Stop(StationOutcome.VpnRefused)
        // Дополнения по умолчанию ходят мимо VPN.
        panel.put("/api/settings", buildJsonObject { putJsonObject("vpn") { put("plugins", true) } }).required()
    }

    private suspend fun subscription(panel: StationPanel, url: String): PanelReply {
        val added = panel.post("/api/vpn/subscriptions", buildJsonObject { put("url", url) }, StationPanel.LONG_MS)
        // Подписку уже добавляли в прошлый раз: берём её же.
        val list = (added.body["subscription"] as? JsonObject) ?: panel.get("/api/state").body.objects("vpn_subscriptions").lastOrNull() ?: return added
        val node = list.objects("nodes").firstOrNull { it.flag("supported") } ?: return added
        return panel.post("/api/vpn/subscriptions/${list.text("id")}/select", buildJsonObject { put("node_id", node.text("id")) }, StationPanel.LONG_MS)
    }

    /** Возвращает номер слова «Омни» на колонке. */
    private suspend fun wakeWord(panel: StationPanel): String {
        module(panel, "training")
        val known = panel.get("/api/train/wake/profiles").required().body.objects("profiles").firstOrNull { it.text("phrase") == WORD }
        val profile = known ?: panel.file("PUT", "/api/train/wake/profiles?phrase=$WORD_IN_URL", files.wakeWord()).required().body["profile"] as? JsonObject
        return profile?.text("id").orEmpty().ifEmpty { throw Stop(StationOutcome.Failed("")) }
    }

    private suspend fun assistant(panel: StationPanel, word: String) {
        val profiles = panel.get("/api/state").required().body.objects("profiles")
        // Помощника уже создавали: громкость, свет и свои слова, которые человек настроил сам, не трогаем.
        val before = profiles.firstOrNull { it.text("llm_engine") == PLUGIN } ?: profiles.firstOrNull { it.text("name").equals(NAME, ignoreCase = true) }
        val words = (before?.get("wake_words") as? JsonArray).orEmpty() + JsonPrimitive("profile:$word")
        val saved = panel.put("/api/profile", buildJsonObject {
            before?.forEach { (key, value) -> put(key, value) }
            put("name", before?.text("name") ?: NAME)
            put("mode", "classic")
            put("engine", "classic")
            for (engine in listOf("stt_engine", "llm_engine", "tts_engine")) put(engine, PLUGIN)
            put("wake_words", JsonArray(words.distinct()))
        }).required()
        panel.post("/api/active", buildJsonObject { put("id", saved.body.text("id")) }).required()
        // Знакомство в настройках колонки больше не нужно.
        panel.post("/api/onboarded").required()
    }

    /** Настоящий вопрос вслух: человек сразу слышит, что всё получилось. */
    private suspend fun greet(panel: StationPanel): Boolean = try {
        panel.post("/api/say", buildJsonObject {
            put("text", GREETING)
            put("speak", true)
            put("wait", true)
        }, StationPanel.LONG_MS).ok
    } catch (_: IOException) {
        false
    }

    /** Часть программы колонки, которую она скачивает сама. */
    private suspend fun module(panel: StationPanel, id: String) {
        val installed = panel.get("/api/plugins").required().body.objects("installed").any { it.text("id") == id }
        if (!installed) {
            val body = buildJsonObject {
                put("id", id)
                put("repo", "newfpv/YaJarvis")
            }
            val reply = retried { panel.post("/api/plugins/install", body, StationPanel.LONG_MS) }
            if (!reply.ok) throw Stop(StationOutcome.NoDownload)
            reply.body.text("reboot_from").takeIf { it.isNotEmpty() }?.let { awaitReboot(panel, it) }
        }
        enable(panel, id)
    }

    private suspend fun enable(panel: StationPanel, id: String) {
        retried { panel.post("/api/plugins/$id/enable", buildJsonObject { put("on", true) }) }.required()
    }

    private suspend fun awaitReboot(panel: StationPanel, before: String) {
        repeat(REBOOT_CHECKS) {
            delay(pauseMs)
            val now = try {
                panel.get("/healthz").body.text("boot_id")
            } catch (_: IOException) {
                ""
            }
            if (now.isNotEmpty() && now != before) return
        }
        throw Stop(StationOutcome.Lost)
    }

    /** Колонка меняет дополнения по одному и просит подождать. */
    private suspend fun retried(call: suspend () -> PanelReply): PanelReply {
        repeat(BUSY_CHECKS) {
            val reply = call()
            if (BUSY !in reply.error) return reply
            delay(pauseMs)
        }
        return call()
    }

    private fun PanelReply.required(): PanelReply = if (ok) this else throw Stop(StationOutcome.Failed(error))

    companion object {
        const val PLUGIN = "omnix"
        const val NAME = "OMNIX"
        const val WORD = "Омни"

        /** Слова из `assets/station/main.lua`: колонка передаёт от дополнения только текст. */
        const val CONNECTED = "Колонка подключена к OMNIX."
        const val NO_CONNECTION = "Нет связи с сервером OMNIX"

        private const val WORD_IN_URL = "%D0%9E%D0%BC%D0%BD%D0%B8"
        private const val BUSY = "Подождите завершения"
        private const val GREETING = "Поздоровайся и одной короткой фразой скажи, что ты OMNIX и готов помогать."
        private const val PASSWORD_NOT_SET = 428
        private const val CHECKS = 3
        private const val BUSY_CHECKS = 10
        private const val REBOOT_CHECKS = 80

        private const val PASSWORD_LENGTH = 8

        /** Без похожих знаков (0 и o, 1 и l): пароль иногда переписывают с экрана. */
        private const val PASSWORD_CHARS = "abcdefghjkmnpqrstuvwxyz23456789"

        private fun newPassword(): String = SecureRandom().let { random ->
            String(CharArray(PASSWORD_LENGTH) { PASSWORD_CHARS[random.nextInt(PASSWORD_CHARS.length)] })
        }
    }
}
