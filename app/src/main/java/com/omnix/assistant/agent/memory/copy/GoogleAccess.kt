package com.omnix.assistant.agent.memory.copy

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Разрешение человека на скрытую папку OMNIX в его Google-аккаунте. Другие файлы Диска, почту и
 * контакты это разрешение не открывает.
 */
interface GoogleAccess {
    suspend fun ask(account: String): Answer

    sealed interface Answer {
        data class Token(val value: String) : Answer

        /** Человек ещё не разрешил: Google сам покажет своё окно. */
        data class Consent(val window: PendingIntent) : Answer
        data object NoConnection : Answer

        /** На телефоне нет сервисов Google. */
        data object NoGoogle : Answer
        data object Refused : Answer
    }
}

class PlayGoogleAccess @Inject constructor(@ApplicationContext private val context: Context) : GoogleAccess {

    override suspend fun ask(account: String): GoogleAccess.Answer = suspendCancellableCoroutine { cont ->
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(HIDDEN_FOLDER)))
            .setAccount(Account(account, GOOGLE_ACCOUNT))
            .build()
        Identity.getAuthorizationClient(context).authorize(request)
            .addOnSuccessListener { cont.resume(answerTo(it)) }
            .addOnFailureListener { cont.resume(refusal(it)) }
            .addOnCanceledListener { cont.resume(GoogleAccess.Answer.Refused) }
    }

    private fun answerTo(result: AuthorizationResult): GoogleAccess.Answer {
        val window = result.pendingIntent
        val token = result.accessToken
        return when {
            result.hasResolution() && window != null -> GoogleAccess.Answer.Consent(window)
            token != null -> GoogleAccess.Answer.Token(token)
            else -> GoogleAccess.Answer.Refused
        }
    }

    private fun refusal(e: Exception): GoogleAccess.Answer {
        val code = (e as? ApiException)?.statusCode
        Log.w("OmnixCopy", "google: ${e.javaClass.simpleName} $code")
        return when (code) {
            CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> GoogleAccess.Answer.NoConnection
            CommonStatusCodes.API_NOT_CONNECTED -> GoogleAccess.Answer.NoGoogle
            else -> GoogleAccess.Answer.Refused
        }
    }

    private companion object {
        const val HIDDEN_FOLDER = "https://www.googleapis.com/auth/drive.appdata"
    }
}

const val GOOGLE_ACCOUNT = "com.google"
