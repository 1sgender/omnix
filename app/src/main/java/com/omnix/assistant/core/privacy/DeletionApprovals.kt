package com.omnix.assistant.core.privacy

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

enum class DeletionState { NONE, WAITING, REJECTED, DONE }

/**
 * Удаление памяти и истории вручную — всем, но под присмотром админа (владелец, 23.12.2026).
 *
 * Телефон просит разрешение, админ отвечает в панели, и только тогда телефон стирает данные.
 * Исполняются лишь запросы, созданные этим телефоном: номер хранится здесь, и чужое
 * «разрешено» ничего не сотрёт. На сервер уходит только вид запроса, без содержимого.
 */
@Singleton
class DeletionApprovals @Inject constructor(
    @ApplicationContext context: Context,
    private val api: DeletionApi,
    private val eraser: DataEraser
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _states = MutableStateFlow(DeletionKind.entries.associateWith(::readState))
    val states: StateFlow<Map<DeletionKind, DeletionState>> = _states.asStateFlow()

    /** @return false — запрос не ушёл (нет связи): на телефоне ничего не изменилось. */
    suspend fun request(kind: DeletionKind): Boolean = mutex.withLock {
        if (waitingId(kind) != null) return@withLock true
        val ticket = api.create(kind) ?: return@withLock false
        save(kind, DeletionState.WAITING, ticket.id)
        true
    }

    /** Отозвать: с этой минуты запрос не исполнится, даже если сервер узнает об отзыве позже. */
    suspend fun cancel(kind: DeletionKind) {
        mutex.withLock {
            val id = waitingId(kind) ?: return
            enqueue(KEY_CANCELED, id)
            save(kind, DeletionState.NONE, null)
        }
        sync()
    }

    /** Спросить решение админа и исполнить разрешённое. Без открытых запросов в сеть не ходит. */
    suspend fun sync() {
        mutex.withLock { exchangeAndExecute() }
    }

    private suspend fun exchangeAndExecute() {
        val waiting = DeletionKind.entries.mapNotNull { kind -> waitingId(kind)?.let { kind to it } }
        if (waiting.isEmpty() && queue(KEY_DONE).isEmpty() && queue(KEY_CANCELED).isEmpty()) return
        val answers = exchange(waiting.map { it.second }.toSet()) ?: return
        waiting.forEach { (kind, id) ->
            when (answers.firstOrNull { it.id == id && it.kind == kind.name }?.status) {
                DeletionTicket.PENDING -> Unit
                DeletionTicket.APPROVED -> execute(kind, id)
                DeletionTicket.REJECTED -> save(kind, DeletionState.REJECTED, null)
                DeletionTicket.DONE -> save(kind, DeletionState.DONE, null)
                // Запроса у этого аккаунта больше нет: ждать нечего, удалять нельзя.
                else -> save(kind, DeletionState.NONE, null)
            }
        }
        if (queue(KEY_DONE).isNotEmpty()) exchange(emptySet())
    }

    private suspend fun execute(kind: DeletionKind, id: String) {
        // Не вышло — запрос остаётся разрешённым: удалим при следующей проверке.
        if (!eraseNow(kind)) return
        enqueue(KEY_DONE, id)
        save(kind, DeletionState.DONE, null)
    }

    /** Стереть сразу: телефон самого админа или уже полученное разрешение. */
    suspend fun eraseNow(kind: DeletionKind): Boolean =
        try {
            eraser.erase(kind)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(TAG, "erase failed: ${kind.name} ${failure.javaClass.simpleName}")
            false
        }

    /** Отправляет «удалено» и «отозвано»; не дошло — останется в очереди до следующего раза. */
    private suspend fun exchange(ids: Set<String>): List<DeletionTicket>? {
        val done = queue(KEY_DONE)
        val canceled = queue(KEY_CANCELED)
        val answers = api.sync(ids, done, canceled) ?: return null
        prefs.edit()
            .putStringSet(KEY_DONE, queue(KEY_DONE) - done)
            .putStringSet(KEY_CANCELED, queue(KEY_CANCELED) - canceled)
            .apply()
        return answers
    }

    private fun queue(key: String): Set<String> = prefs.getStringSet(key, null)?.toSet().orEmpty()

    // commit, а не apply: отозванный запрос не должен забыться, если приложение закроют сразу после нажатия.
    @SuppressLint("ApplySharedPref")
    private fun enqueue(key: String, id: String) {
        prefs.edit().putStringSet(key, queue(key) + id).commit()
    }

    private fun waitingId(kind: DeletionKind): String? = prefs.getString(idKey(kind), null)

    private fun readState(kind: DeletionKind): DeletionState {
        val saved = prefs.getString(stateKey(kind), null)
        return DeletionState.entries.firstOrNull { it.name == saved } ?: DeletionState.NONE
    }

    @SuppressLint("ApplySharedPref")
    private fun save(kind: DeletionKind, state: DeletionState, id: String?) {
        prefs.edit().putString(stateKey(kind), state.name).putString(idKey(kind), id).commit()
        _states.update { it + (kind to state) }
    }

    private fun idKey(kind: DeletionKind) = "id_${kind.name}"
    private fun stateKey(kind: DeletionKind) = "state_${kind.name}"

    private companion object {
        const val TAG = "DeletionApprovals"
        const val PREFS = "omnix_deletion_requests"
        const val KEY_DONE = "done_ids"
        const val KEY_CANCELED = "canceled_ids"
    }
}
