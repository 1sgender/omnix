package com.omnix.assistant.core.network.road

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Вход в открытый путь: SOCKS5 на самом телефоне с одноразовым паролем. */
class RoadEntrance(val port: Int, val user: String, val password: String)

/** Соединение с серверами VPN. Вызовы ждут ответа сети, на главном потоке их делать нельзя. */
interface RoadEngine {
    val available: Boolean

    /** Отвечает ли сервер. Открытый путь не трогает, можно проверять несколько серверов сразу. */
    fun probe(server: String, timeoutMs: Int): Boolean

    /** Открывает путь через сервер вместо прежнего. */
    fun open(server: String): RoadEntrance?

    fun close()
}

/** Библиотека `native/road`. Имена функций ищет сама система: переименовать их можно только вместе с ней. */
internal class RoadNative {
    external fun probe(link: String, timeoutMs: Int): String
    external fun open(link: String): String
    external fun close(): String
}

@Singleton
class NativeRoadEngine @Inject constructor() : RoadEngine {

    private val native: RoadNative? by lazy {
        try {
            System.loadLibrary("omnix_road")
            RoadNative()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    @Volatile
    private var opened = false

    override val available: Boolean get() = native != null

    override fun probe(server: String, timeoutMs: Int): Boolean =
        native?.let { RoadAnswer.parse(it.probe(server, timeoutMs)).ok } ?: false

    override fun open(server: String): RoadEntrance? {
        val native = native ?: return null
        opened = true
        return RoadAnswer.parse(native.open(server)).entrance()
    }

    override fun close() {
        if (!opened) return
        opened = false
        native?.close()
    }
}

/** Ответ библиотеки на любой из трёх вызовов. */
@Serializable
internal data class RoadAnswer(
    val ok: Boolean = false,
    val socks: String = "",
    val user: String = "",
    val pass: String = ""
) {
    fun entrance(): RoadEntrance? {
        val port = socks.substringAfterLast(':', "").toIntOrNull() ?: return null
        return RoadEntrance(port, user, pass)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): RoadAnswer = try {
            json.decodeFromString(serializer(), text)
        } catch (_: SerializationException) {
            RoadAnswer()
        }
    }
}
