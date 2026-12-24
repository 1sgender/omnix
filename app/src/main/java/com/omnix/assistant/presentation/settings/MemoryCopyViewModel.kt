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

/** Итог нажатия на экране «Копия памяти». */
sealed interface CopyMessage {
    data class Made(val outcome: MemoryCopies.Outcome) : CopyMessage
    data class Restored(val result: BackupMessage) : CopyMessage
}

data class CopyScreenState(val busy: Boolean = false, val message: CopyMessage? = null, val code: String? = null)

/** Итог операции с копией — экран показывает его строкой. */
sealed interface BackupMessage {
    data class Imported(val added: Int, val skipped: Int, val messages: Int = 0) : BackupMessage
    data class Failed(val kind: MemoryBackupException.Kind?) : BackupMessage
}

/** «Копия памяти»: экран в «Я» для каждого и карточки на главной. */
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

    fun setEnabled(enabled: Boolean) = quietly { copies.setEnabled(enabled) }
    fun showCode() = quietly { copies.code().let { code -> _screen.update { it.copy(code = code) } } }
    fun hideCode() = _screen.update { it.copy(code = null) }
    fun codeWrittenDown() = quietly {
        copies.codeWrittenDown()
        hideCode()
    }
    fun remindLater() = quietly { copies.remindLater() }
    fun closeOffer() = quietly { copies.closeOffer() }
    fun disconnectCloud() = quietly { copies.setCloud(null) }
    fun clearMessage() = _screen.update { it.copy(message = null) }

    fun makeNow() = busy { CopyMessage.Made(copies.make()) }

    fun setPassword(password: CharArray) = busy {
        copies.setPassword(password.concatToString())
        hideCode()
        null
    }

    fun chooseCloud(uri: Uri) = busy {
        context.keepAccess(uri)
        CopyMessage.Made(copies.setCloud(uri.toString()))
    }

    fun restore(uri: Uri, typed: CharArray) = busy {
        CopyMessage.Restored(orFailed { copies.restoreFrom(context, uri, typed.concatToString()) })
    }

    private fun quietly(action: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { action() }
    }

    private fun busy(action: suspend () -> CopyMessage?) {
        _screen.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { action() }
            _screen.update { it.copy(busy = false, message = message) }
        }
    }
}

/** Вернуть память из файла, который выбрал человек. */
internal suspend fun MemoryCopies.restoreFrom(context: Context, uri: Uri, typed: String): BackupMessage {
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
