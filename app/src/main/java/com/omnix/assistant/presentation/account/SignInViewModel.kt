package com.omnix.assistant.presentation.account

import android.app.PendingIntent
import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.copy.GoogleAccess
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** Вход в Google-аккаунт: что сейчас на экране. */
sealed interface SignInState {
    /** Ждём, пока человек нажмёт кнопку; [problem] — почему не вышло в прошлый раз. */
    data class Ready(@StringRes val problem: Int? = null) : SignInState
    data object Working : SignInState

    /** Google просит разрешения своим окном. */
    data class Asking(val window: PendingIntent) : SignInState
    data class Done(val facts: Int, val messages: Int) : SignInState {
        val remembered: Boolean get() = facts > 0 || messages > 0
    }
}

@HiltViewModel
class SignInViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val access: GoogleAccess,
    private val copies: MemoryCopies
) : ViewModel() {

    private val _state = MutableStateFlow<SignInState>(SignInState.Ready())
    val state: StateFlow<SignInState> = _state.asStateFlow()
    private var chosen: String? = null

    /** Человек выбрал аккаунт. */
    fun choose(account: String) {
        chosen = account
        enter(account, asked = false)
    }

    /** Окно Google показано: при повороте экрана второе не открываем. */
    fun windowShown() {
        _state.value = SignInState.Working
    }

    /** Окно Google закрылось: [allowed] — человек разрешил. */
    fun answered(allowed: Boolean) {
        val account = chosen
        if (allowed && account != null) enter(account, asked = true) else _state.value = SignInState.Ready()
    }

    fun noGoogle() {
        _state.value = SignInState.Ready(R.string.omnix_signin_no_google)
    }

    fun seen() {
        _state.value = SignInState.Ready()
    }

    private fun enter(account: String, asked: Boolean) {
        _state.value = SignInState.Working
        viewModelScope.launch {
            _state.value = when (val answer = access.ask(account)) {
                is GoogleAccess.Answer.Token -> bring(account)
                // Разрешение только что дали, а Google просит снова: второй раз по кругу не ходим.
                is GoogleAccess.Answer.Consent -> if (asked) SignInState.Ready(R.string.omnix_signin_failed) else SignInState.Asking(answer.window)
                GoogleAccess.Answer.NoConnection -> SignInState.Ready(R.string.omnix_signin_offline)
                GoogleAccess.Answer.NoGoogle -> SignInState.Ready(R.string.omnix_signin_no_google)
                GoogleAccess.Answer.Refused -> SignInState.Ready(R.string.omnix_signin_failed)
            }
        }
    }

    private suspend fun bring(account: String): SignInState = try {
        val welcome = withContext(Dispatchers.IO) { copies.signIn(account) }
        if (welcome == null) {
            SignInState.Ready(R.string.omnix_signin_failed)
        } else {
            MemoryCopyWorker.saveSoon(context)
            SignInState.Done(welcome.facts, welcome.messages)
        }
    } catch (_: IOException) {
        SignInState.Ready(R.string.omnix_signin_offline)
    }
}
