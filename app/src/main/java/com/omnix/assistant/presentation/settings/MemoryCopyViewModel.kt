package com.omnix.assistant.presentation.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import com.omnix.assistant.agent.memory.copy.MemoryCopyWorker
import com.omnix.assistant.agent.memory.copy.keepAccess
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject

/** Итог нажатия на экране «Сохранение памяти». */
sealed interface CopyMessage {
    data class Made(val outcome: MemoryCopies.Outcome) : CopyMessage
    data class Restored(val result: BackupMessage) : CopyMessage
}

/** [locked] — файл с телефона ключом аккаунта не открылся: нужен прежний код. */
data class CopyScreenState(val busy: Boolean = false, val message: CopyMessage? = null, val locked: Uri? = null)

/** Итог операции с копией — экран показывает его строкой. */
sealed interface BackupMessage {
    data class Imported(val added: Int, val skipped: Int, val messages: Int = 0) : BackupMessage
    data class Failed(val kind: MemoryBackupException.Kind?) : BackupMessage
}

/** «Сохранение памяти»: экран и строка в «Я» для каждого. */
@HiltViewModel
class MemoryCopyViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val copies: MemoryCopies
) : ViewModel() {

    val state: StateFlow<MemoryCopyState> = copies.state
    private val _screen = MutableStateFlow(CopyScreenState())
    val screen: StateFlow<CopyScreenState> = _screen.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            MemoryCopyWorker.schedule(context)
            copies.refresh()
        }
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { copies.setEnabled(enabled) }
    }

    fun closeLocked() = _screen.update { it.copy(locked = null) }
    fun clearMessage() = _screen.update { it.copy(message = null) }

    fun makeNow() = busy { CopyMessage.Made(copies.make()) }

    /** Сначала файл открывается ключом аккаунта; код спрашиваем, только если он не подошёл. */
    fun restore(uri: Uri, typed: CharArray?) = busy {
        val result = orFailed { copies.restoreFrom(context, uri, typed?.concatToString()) }
        if (typed == null && result == BackupMessage.Failed(MemoryBackupException.Kind.WRONG_PASSWORD)) {
            _screen.update { it.copy(locked = uri) }
            null
        } else {
            CopyMessage.Restored(result)
        }
    }

    private fun busy(action: suspend () -> CopyMessage?) {
        _screen.update { it.copy(busy = true, message = null, locked = null) }
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { action() }
            _screen.update { it.copy(busy = false, message = message) }
        }
    }
}

/** Вернуть память из файла, который выбрал человек. */
internal suspend fun MemoryCopies.restoreFrom(context: Context, uri: Uri, typed: String?): BackupMessage {
    context.keepAccess(uri)
    val open = { context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("no stream") }
    val report = restore(uri.toString(), open, typed) ?: return BackupMessage.Failed(null)
    return BackupMessage.Imported(report.added, report.skipped, report.messages)
}

/** Почему файл не открылся или не записался — строкой на экране. */
internal suspend fun orFailed(action: suspend () -> BackupMessage): BackupMessage = try {
    action()
} catch (e: MemoryBackupException) {
    BackupMessage.Failed(e.kind)
} catch (_: IOException) {
    BackupMessage.Failed(null)
} catch (_: SecurityException) {
    BackupMessage.Failed(null)
}
