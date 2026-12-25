package com.omnix.assistant.presentation.account

import android.accounts.AccountManager
import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.omnix.assistant.agent.memory.copy.GOOGLE_ACCOUNT

/**
 * Окна входа: сначала Android показывает аккаунты телефона с адресами, потом Google спрашивает
 * разрешение. Возвращает действие для кнопки; с [again] вход повторяется в тот же аккаунт без выбора.
 */
@Composable
internal fun rememberGoogleSignIn(state: SignInState, viewModel: SignInViewModel): (again: String?) -> Unit {
    val accounts = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let(viewModel::choose)
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        viewModel.answered(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(state) {
        if (state is SignInState.Asking) {
            consent.launch(IntentSenderRequest.Builder(state.window).build())
            viewModel.windowShown()
        }
    }
    return { again ->
        if (again != null) {
            viewModel.choose(again)
        } else {
            try {
                accounts.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE_ACCOUNT), null, null, null, null))
            } catch (_: ActivityNotFoundException) {
                viewModel.noGoogle()
            }
        }
    }
}
