package com.omnix.assistant.agent.pc

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.Socket
import java.security.GeneralSecurityException

/** Чем закончилась команда компьютеру. */
sealed interface PcReply {
    data class Ok(val data: JsonObject) : PcReply

    /** Компьютер понял команду, но не выполнил: [code] из `tools/pc`, [message] — подробность. */
    data class Refused(val code: String, val message: String) : PcReply

    data object NotPaired : PcReply
    data object Unreachable : PcReply

    /** Телефон отключили на компьютере. */
    data object Forgotten : PcReply
}

sealed interface PcPairResult {
    data class Done(val device: PcDevice) : PcPairResult
    data object Cancelled : PcPairResult

    /** На компьютере не нажато «Подключить телефон». */
    data object NotWaiting : PcPairResult
    data object Unreachable : PcPairResult

    /** Код на компьютере не подтвердили, или связь оборвалась. */
    data object Failed : PcPairResult
}

/**
 * Связь с программой OMNIX на компьютере (`tools/pc`) напрямую по домашней сети: без сервера
 * и интернета. Соединение открывается на команду и закрывается после ответа; компьютер, который
 * сменил адрес, находится заново сам.
 */
class PcLink(
    private val store: PcStore,
    private val network: PcNetwork,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun device(): PcDevice? = withContext(io) { store.load() }

    suspend fun find(): List<FoundPc> = withContext(io) { network.discover() }

    suspend fun forget() = withContext(io) { store.clear() }

    suspend fun pair(host: String, port: Int, phoneName: String, confirm: suspend (String) -> Boolean): PcPairResult {
        val socket = try {
            withContext(io) { network.connect(host, port) }
        } catch (_: IOException) {
            return PcPairResult.Unreachable
        }
        return try {
            use(socket, PAIR_TIMEOUT_MS) {
                val paired = PcPairing.request(PcFrames(socket.getInputStream(), socket.getOutputStream()), phoneName, confirm)
                    ?: return@use PcPairResult.Cancelled
                val device = PcDevice(paired.pcId, paired.pcName, paired.phoneId, paired.key, host, port)
                store.clear()
                store.save(device)
                PcPairResult.Done(device)
            }
        } catch (e: PcRefusedException) {
            if (e.code == "PAIRING_CLOSED" || e.code == "BUSY") PcPairResult.NotWaiting else PcPairResult.Failed
        } catch (_: IOException) {
            PcPairResult.Failed
        } catch (_: GeneralSecurityException) {
            PcPairResult.Failed
        }
    }

    suspend fun call(op: String, args: JsonObject = JsonObject(emptyMap())): PcReply {
        val device = device() ?: return PcReply.NotPaired
        return try {
            session(device, CALL_TIMEOUT_MS) { session ->
                session.write(command(op, args))
                var reply = session.read()
                // Между делом приходят события о работе Claude Code — это не ответ.
                while (reply.containsKey("event")) reply = session.read()
                if (reply.isOk()) PcReply.Ok(reply) else PcReply.Refused(reply.text("error").orEmpty(), reply.text("message").orEmpty())
            }
        } catch (e: PcRefusedException) {
            if (e.code == "UNKNOWN_PHONE") PcReply.Forgotten else PcReply.Unreachable
        } catch (_: IOException) {
            PcReply.Unreachable
        } catch (_: GeneralSecurityException) {
            PcReply.Forgotten
        }
    }

    /**
     * Ход задания Claude Code: сразу последнее состояние, дальше каждое изменение, пока [onJob]
     * возвращает true. Тишина дольше [QUIET_MS] или обрыв — исключение, вызывающий повторит.
     */
    suspend fun watch(onJob: suspend (PcJob) -> Boolean) {
        val device = device() ?: throw IOException("not paired")
        session(device, QUIET_MS) { session ->
            session.write(command("claude.status", JsonObject(emptyMap())))
            while (true) {
                val message = session.read()
                val job = PcJob.from(message["job"]) ?: throw IOException("no job")
                if (!onJob(job)) break
            }
        }
    }

    private fun command(op: String, args: JsonObject) = buildJsonObject {
        put("id", 1)
        put("op", op)
        put("args", args)
    }

    private suspend fun <T> session(device: PcDevice, timeoutMs: Int, block: suspend (PcSession) -> T): T {
        val socket = withContext(io) { open(device) }
        return use(socket, timeoutMs) {
            block(PcSession.open(PcFrames(socket.getInputStream(), socket.getOutputStream()), device.phoneId, PcCrypto.decode(device.key)))
        }
    }

    private fun open(device: PcDevice): Socket = try {
        network.connect(device.host, device.port)
    } catch (e: IOException) {
        // Роутер выдал компьютеру другой адрес: ищем его по имени-номеру, ключ остаётся прежним.
        val moved = network.discover().firstOrNull { it.id == device.id } ?: throw e
        store.save(device.copy(host = moved.host, port = moved.port))
        network.connect(moved.host, moved.port)
    }

    /** Чтение из сокета отменой корутины не прерывается — прерывает закрытие сокета. */
    private suspend fun <T> use(socket: Socket, timeoutMs: Int, block: suspend () -> T): T = coroutineScope {
        socket.soTimeout = timeoutMs
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                socket.close()
            }
        }
        try {
            withContext(io) { block() }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            closer.cancel()
        }
    }

    private companion object {
        /** Снимок экрана на слабом ПК занимает до 25 секунд. */
        const val CALL_TIMEOUT_MS = 30_000

        /** Человек сверяет код на двух экранах; компьютер ждёт две минуты. */
        const val PAIR_TIMEOUT_MS = 125_000
        const val QUIET_MS = 45_000
    }
}
