package com.omnix.assistant.presentation.translator

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.omnix.assistant.agent.translator.LiveTranslatorEngine
import com.omnix.assistant.voice.conversation.TranslatorScreenRequest

/**
 * Translation is a mode of OMNIX, not a separate app (§25).
 *
 * The route feeds [TranslatorScreen] from [LiveInterpreterViewModel]: the
 * conversation, the language pair, whose earbud is whose and where the
 * translation sounds. A missing microphone grant is asked for on "Start".
 */
@Composable
fun TranslatorRoute(
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    viewModel: LiveInterpreterViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val outputToPhone by viewModel.outputToPhone.collectAsState()

    // Язык или голос могли скачать в настройках телефона: вернулись — карточка уже не нужна.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.checkOffline() }

    // После ответа start() сам проверит разрешение: без него экран скажет, что микрофона нет.
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.start()
    }

    // «Омни, переводчик [с турецким]»: экран открыт командой — сразу слушаем.
    val voiceRequest by TranslatorScreenRequest.pending.collectAsState()
    LaunchedEffect(voiceRequest) {
        val request = voiceRequest ?: return@LaunchedEffect
        TranslatorScreenRequest.consume()
        request.theirLanguage?.let(viewModel::setTheirLanguage)
        request.mic?.let(viewModel::setMic)
        if (state.running) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.start()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    TranslatorScreen(
        state = state,
        outputToPhone = outputToPhone,
        languages = LiveTranslatorEngine.SUPPORTED_LANGUAGES,
        modifier = modifier,
        onBack = onBack,
        onMyLanguage = viewModel::setMyLanguage,
        onTheirLanguage = viewModel::setTheirLanguage,
        onOutputToPhone = viewModel::setOutputToPhone,
        onMic = viewModel::setMic,
        onOffline = viewModel::setOffline,
        onToggle = {
            when {
                state.running -> viewModel.stop()
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED -> viewModel.start()
                else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onEnd = viewModel::endConversation,
        onDownloadPack = viewModel::downloadPack
    )
}
