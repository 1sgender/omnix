package com.omnix.assistant.presentation.account

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark
import com.omnix.assistant.presentation.firstrun.SetupButton
import com.omnix.assistant.presentation.firstrun.StepBody

/** Вход обязателен (решение владельца 25.12.2026): без него приложение не открывается. */
@Composable
fun SignInRoute(onFinished: () -> Unit, viewModel: SignInViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val signIn = rememberGoogleSignIn(state, viewModel)
    LaunchedEffect(state) {
        // Новому человеку вспоминать нечего — сразу дальше.
        if ((state as? SignInState.Done)?.remembered == false) onFinished()
    }
    SignInScreen(state = state, onSignIn = { signIn(null) }, onContinue = onFinished)
}

@Composable
fun SignInScreen(state: SignInState, onSignIn: () -> Unit, onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val back = state as? SignInState.Done
    val working = state is SignInState.Working || state is SignInState.Asking
    Box(modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp)) {
        StepBody(
            visual = { OmnixRingMark(color = colors.textPrimary, width = 200.dp, height = 200.dp) },
            title = stringResource(if (back != null) R.string.omnix_signin_back_title else R.string.omnix_signin_title),
            body = when {
                back != null -> stringResource(R.string.omnix_signin_back_body, back.facts, back.messages)
                working -> stringResource(R.string.omnix_signin_working)
                else -> stringResource(R.string.omnix_signin_body)
            },
            actions = {
                OmnixPresence((state as? SignInState.Ready)?.problem) { problem ->
                    Text(
                        text = stringResource(problem),
                        style = OmnixTheme.typography.callout,
                        color = colors.stateError,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                SetupButton(
                    text = stringResource(
                        when {
                            back != null -> R.string.omnix_signin_continue
                            working -> R.string.omnix_copy_busy
                            else -> R.string.omnix_signin_action
                        }
                    ),
                    filled = !working,
                    onClick = {
                        when {
                            back != null -> onContinue()
                            !working -> onSignIn()
                        }
                    }
                )
            }
        )
    }
}
