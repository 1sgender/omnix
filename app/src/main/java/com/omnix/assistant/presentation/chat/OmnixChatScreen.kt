package com.omnix.assistant.presentation.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.indication
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.State
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.omnix.assistant.presentation.components.OmnixMorph
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixSwapIcon
import com.omnix.assistant.presentation.components.omnixArrive
import com.omnix.assistant.presentation.components.omnixDimmed
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.components.pop
import com.omnix.assistant.presentation.components.unpop
import java.util.Locale
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import com.omnix.assistant.presentation.firstrun.OmnixRingMark
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Close
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.reminder.ReminderMessage
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixChevronDownLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixCopyLineIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixLockIcon
import com.omnix.assistant.presentation.components.OmnixMenuLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixMoreIcon
import com.omnix.assistant.presentation.components.OmnixNewChatLineIcon
import com.omnix.assistant.presentation.components.OmnixPaperclipLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSendLineIcon
import com.omnix.assistant.presentation.design.LocalReducedMotion
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import com.omnix.assistant.voice.audio.Haptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Чат в духе ChatGPT (отзыв владельца на v344, скриншоты ChatGPT):
 *
 * - слева выезжает меню: поиск, «Новый чат», прошлые разговоры по датам;
 * - пустой чат спрашивает «Чем могу помочь?» и предлагает три готовые просьбы;
 * - слова пользователя — в пузыре справа, ответ OMNIX — обычный текст на всю
 *   ширину с разметкой, его можно выделить и скопировать;
 * - поле ввода — «пилюля» с диктовкой и кнопкой отправки внутри.
 *
 * Отдельного голосового режима нет: голос — это сам OMNIX («Омни»).
 * Состояния, которые макет не рисует, работают как раньше: «думает», ошибка
 * (красный пузырь), вопрос о согласии на облако (C-02), метка приватности при
 * вводе (CR-17) и общий лист подтверждения.
 */
@Composable
fun OmnixChatScreen(
    state: ChatUiState,
    isOnline: Boolean,
    modifier: Modifier = Modifier,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onNewChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onCloseHistory: () -> Unit,
    onOpenConversation: (Long) -> Unit,
    onDeleteConversation: (Long) -> Unit,
    onAllowCloud: () -> Unit,
    onKeepLocal: () -> Unit,
    dictation: DictationControls = DictationControls(),
    pinnedIds: Set<Long> = emptySet(),
    onTogglePin: (Long) -> Unit = {},
    customTitles: Map<Long, String> = emptyMap(),
    onRename: (Long, String) -> Unit = { _, _ -> },
    onSwitchToFlash: () -> Unit = {},
    onAskInAuto: (String, List<Long>) -> Unit = { _, _ -> },
    modelPicker: ChatModelPickerState? = null,
    onSelectModel: (com.omnix.assistant.agent.decision.AiModelChoice) -> Unit = {},
    onOpenTariffs: () -> Unit = {},
    onAttachmentPicked: (android.net.Uri) -> Unit = {},
    onClearAttachment: () -> Unit = {},
    onImagePicked: (android.net.Uri) -> Unit = {},
    onClearImage: () -> Unit = {},
    onCancelReminder: (Long) -> Unit = {},
    onEditReminder: (Long, Int, Int) -> Unit = { _, _, _ -> },
    /**
     * «Повторить», «Ещё раз» и подсказки пустого чата: вопрос и id пары
     * «вопрос + ошибка», которую повтор заменяет ([ChatViewModel.resend]).
     * null — старый путь через поле ввода.
     */
    onResend: ((String, List<Long>) -> Unit)? = null,
    onEditMessage: (Long) -> Unit = {},
    onCancelEditing: () -> Unit = {},
    onDeleteMessage: (Long) -> Unit = {},
    onShowEarlier: () -> Unit = {},
    onStop: () -> Unit = {}
) {
    val colors = OmnixTheme.colors
    val attachPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onAttachmentPicked(uri) }
    // Системный Photo Picker (на старых телефонах сам превращается в обычный выбор файла).
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) onImagePicked(uri) }
    // Камера: снимок кладётся во временный файл приложения, права на камеру не нужны.
    val chatContext = androidx.compose.ui.platform.LocalContext.current
    var cameraUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val cameraLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { saved ->
        val target = cameraUri
        if (saved && target != null) onImagePicked(target)
    }
    var modelSheetOpen by remember { mutableStateOf(false) }
    var attachSheetOpen by remember { mutableStateOf(false) }

    // Список чатов выезжает слева, и лента уступает ему место: видно, что она осталась под ним.
    val motion = OmnixTheme.motion
    val drawer = animateFloatAsState(if (state.showHistory) 1f else 0f, motion.smooth.spec(), label = "omnixDrawer")
    Box(modifier = modifier.graphicsLayer { translationX = drawer.value * DRAWER_PUSH.toPx() }) {
        ChatThread(
            state = state,
            isOnline = isOnline,
            onInputChange = onInputChange,
            onSend = onSend,
            onNewChat = onNewChat,
            onOpenHistory = onOpenHistory,
            onAllowCloud = onAllowCloud,
            onKeepLocal = onKeepLocal,
            dictation = dictation,
            onSwitchToFlash = onSwitchToFlash,
            onAskInAuto = onAskInAuto,
            modelPicker = modelPicker,
            onOpenModelSheet = { modelSheetOpen = true },
            onAttach = { attachSheetOpen = true },
            onClearAttachment = onClearAttachment,
            onClearImage = onClearImage,
            onCancelReminder = onCancelReminder,
            onEditReminder = onEditReminder,
            onResend = onResend ?: { question, _ ->
                onInputChange(question)
                onSend()
            },
            onEditMessage = onEditMessage,
            onCancelEditing = onCancelEditing,
            onDeleteMessage = onDeleteMessage,
            onShowEarlier = onShowEarlier,
            onStop = onStop
        )
    }

    // Список чатов — панель слева на пол-экрана поверх чата (дизайн «Трафарет»).
    // Открывает и закрывает её ViewModel; тап по затемнению и «Назад» сообщаем ей.
    BackHandler(enabled = state.showHistory, onBack = onCloseHistory)
    AnimatedVisibility(
        visible = state.showHistory,
        enter = fadeIn(tween(motion.screenEnterMs)),
        exit = fadeOut(tween(motion.screenExitMs))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onCloseHistory
                )
        )
    }
    AnimatedVisibility(
        visible = state.showHistory,
        enter = slideInHorizontally(motion.smooth.spec(IntOffset.VisibilityThreshold)) { -it },
        exit = slideOutHorizontally(motion.smooth.spec(IntOffset.VisibilityThreshold)) { -it }
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val panelShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(maxOf(maxWidth * HISTORY_PANEL_FRACTION, HISTORY_PANEL_MIN_WIDTH))
                    .clip(panelShape)
                    .background(colors.surface)
                    // Панель «глотает» тапы, чтобы они не доходили до затемнения.
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .statusBarsPadding()
            ) {
                ChatDrawerContent(
                    conversations = state.conversations,
                    currentConversationId = state.currentConversationId,
                    onNewChat = onNewChat,
                    onOpen = onOpenConversation,
                    onDelete = onDeleteConversation,
                    pinnedIds = pinnedIds,
                    onTogglePin = onTogglePin,
                    customTitles = customTitles,
                    onRename = onRename
                )
            }
        }
    }

    if (attachSheetOpen) {
        ChatAttachSheet(
            onDismiss = { attachSheetOpen = false },
            onTakePhoto = {
                val target = com.omnix.assistant.data.files.ChatImageStore.newCameraUri(chatContext)
                cameraUri = target
                try {
                    cameraLauncher.launch(target)
                } catch (_: android.content.ActivityNotFoundException) {
                    // Нет приложения камеры: остаётся галерея.
                }
            },
            onPickPhoto = {
                photoPicker.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            onPickFile = { attachPicker.launch(arrayOf("*/*")) }
        )
    }
    // Лист выбора модели: заголовок «Omnix ▾» в шапке → «Кто отвечает».
    if (modelSheetOpen && modelPicker != null) {
        ChatModelSheet(
            state = modelPicker,
            onSelect = onSelectModel,
            onOpenTariffs = onOpenTariffs,
            onDismiss = { modelSheetOpen = false }
        )
    }

    // Confirmation reuses the one shared sheet: the tap path and the voice
    // path resolve the same pending call in the executor (§17).
    state.pendingConfirmation?.let { pending ->
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = pending.promptMessage,
                detail = null,
                confirmLabel = stringResource(R.string.omnix_confirm_confirm),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = onConfirm,
            onCancel = onCancel
        )
    }
}

@Composable
private fun ChatThread(
    state: ChatUiState,
    isOnline: Boolean,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onNewChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onAllowCloud: () -> Unit,
    onKeepLocal: () -> Unit,
    dictation: DictationControls,
    onSwitchToFlash: () -> Unit,
    onAskInAuto: (String, List<Long>) -> Unit,
    modelPicker: ChatModelPickerState?,
    onOpenModelSheet: () -> Unit,
    onAttach: () -> Unit,
    onClearAttachment: () -> Unit,
    onClearImage: () -> Unit,
    onCancelReminder: (Long) -> Unit,
    onEditReminder: (Long, Int, Int) -> Unit,
    onResend: (String, List<Long>) -> Unit,
    onEditMessage: (Long) -> Unit,
    onCancelEditing: () -> Unit,
    onDeleteMessage: (Long) -> Unit,
    onShowEarlier: () -> Unit,
    onStop: () -> Unit
) {
    val colors = OmnixTheme.colors
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // The thinking row closes the list while a round trip is in flight; the
    // confirmation paths replace it with their own surfaces. Only in the
    // conversation that is waiting: «Новый чат» mid-request shows no dots.
    val waitingHere = (state.sendingConversationId ?: state.currentConversationId) == state.currentConversationId
    // Модель на телефоне уже пишет: вместо точек — начало её ответа.
    val live = state.liveAnswer?.takeIf { waitingHere }
    val showThinking = state.isSending && waitingHere && live == null &&
        state.pendingConfirmation == null &&
        state.pendingCloudConsent == null
    val localOnly = state.localOnlyAnswer
    val rowCount = state.messages.size + listOf(showThinking, live != null, localOnly != null).count { it }

    // Открыт другой разговор (или чат только что открыт) — сразу в конец, без
    // долгой анимации через всю ленту; новое сообщение в том же — плавно.
    // Разговор берём из самих сообщений: они приходят позже смены разговора.
    var scrolledThread by remember { mutableStateOf<Long?>(null) }
    var seenMessage by remember { mutableLongStateOf(0L) }
    var readingLive by remember { mutableStateOf(false) }
    val threadId = state.messages.firstOrNull()?.conversationId
    val lastMessage = state.messages.lastOrNull()
    val earlierRows = if (state.hasEarlier) 1 else 0
    val fresh = remember { FreshMessages() }
    fresh.observe(threadId, lastMessage?.id ?: 0L, state.isSending)
    val motion = OmnixTheme.motion
    val answerPeekPx = with(LocalDensity.current) { ANSWER_PEEK.roundToPx() }
    LaunchedEffect(threadId, lastMessage?.id, showThinking, localOnly, live) {
        if (rowCount == 0) return@LaunchedEffect
        val lastIndex = earlierRows + rowCount - 1
        val lastId = lastMessage?.id ?: 0L
        if (threadId != scrolledThread) {
            scrolledThread = threadId
            seenMessage = lastId
            listState.scrollToItem(lastIndex)
            return@LaunchedEffect
        }
        if (showThinking) {
            readingLive = false
            // Ответ уже в ленте, точки вот-вот исчезнут: прокрутит следующий шаг.
            val answerArrived = lastMessage?.role != MessageRole.USER && lastId > seenMessage
            if (!answerArrived) listState.animateScrollToItem(lastIndex)
            return@LaunchedEffect
        }
        if (live != null) {
            // Новое предложение не должно уйти под поле ввода, но и начало ответа, который читают,
            // не дёргаем: отлистали — лента стоит.
            val visible = listState.layoutInfo.visibleItemsInfo
            val follows = !readingLive || visible.lastOrNull()?.index == lastIndex && visible.first().index < lastIndex
            readingLive = true
            seenMessage = lastId
            if (follows) listState.animateScrollToItem(lastIndex, -answerPeekPx)
            return@LaunchedEffect
        }
        // Удалили сообщение — лента остаётся на месте.
        if (lastId <= seenMessage && localOnly == null) return@LaunchedEffect
        seenMessage = lastId
        val answered = lastMessage?.role != MessageRole.USER
        // Сохранённый ответ встал на место своего начала: человек его уже читает.
        val continuesLive = readingLive && answered
        readingLive = false
        if (continuesLive) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        // Пока OMNIX думал, пользователь ушёл читать выше: не выдёргиваем его вниз.
        if (answered && lastVisible < lastIndex - 2) return@LaunchedEffect
        // Ответ показываем с начала (над ним виден край вопроса): длинный не
        // приходится отматывать вверх. Короткий лента сама прижмёт к низу.
        listState.animateScrollToItem(lastIndex, if (answered) -answerPeekPx else 0)
    }
    val farFromEnd by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last != null && listState.canScrollForward &&
                (last.index < info.totalItemsCount - 1 || last.offset + last.size > info.viewportEndOffset * 1.25f)
        }
    }
    // Подгрузили раннюю страницу: читатель остаётся на том сообщении, где был.
    var earlierAnchor by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.messages.firstOrNull()?.id) {
        val index = state.messages.indexOfFirst { it.id == earlierAnchor }
        if (index > 0) {
            earlierAnchor = null
            listState.scrollToItem(earlierRows + index)
        }
    }
    var menuFor by remember { mutableStateOf<Message?>(null) }
    BackHandler(enabled = state.editingMessageId != null, onBack = onCancelEditing)

    // Клавиатура выезжает и сжимает ленту снизу (imePadding): сдвигаем ленту
    // на столько же, чтобы последнее сообщение не пряталось под клавиатурой.
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    LaunchedEffect(listState, imeInsets, density) {
        var lastImeBottom = imeInsets.getBottom(density)
        snapshotFlow { imeInsets.getBottom(density) }.collect { bottom ->
            val grown = bottom - lastImeBottom
            lastImeBottom = bottom
            if (grown > 0 && listState.layoutInfo.totalItemsCount > 0) {
                listState.scrollBy(grown.toFloat())
            }
        }
    }

    // Для «Ещё раз»: к каждому ответу — последний вопрос пользователя перед ним.
    val repeatTargets = remember(state.messages) { chatRepeatTargets(state.messages) }
    // «Повторить» в том же «Локально» даст тот же отказ: вместо неё — «Включить «Авто»».
    val localRefusal = stringResource(R.string.api_err_on_device_declined)
        .takeIf { modelPicker?.choice == com.omnix.assistant.agent.decision.AiModelChoice.ON_DEVICE }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .imePadding()
    ) {
        ChatHeader(
            isOnline = isOnline,
            modelPicker = modelPicker,
            onOpenModelSheet = onOpenModelSheet,
            onOpenHistory = onOpenHistory,
            onNewChat = onNewChat
        )

        if (rowCount == 0) {
            EmptyChat(
                modifier = Modifier.weight(1f),
                onSuggestion = { text -> onResend(text, emptyList()) }
            )
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val threadWidth = maxWidth - 40.dp
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    if (state.hasEarlier) {
                        item(key = "omnix-earlier") {
                            EarlierRow(
                                onClick = {
                                    earlierAnchor = state.messages.firstOrNull()?.id
                                    onShowEarlier()
                                }
                            )
                        }
                    }
                    itemsIndexed(state.messages, key = { _, message -> "msg-${message.id}" }) { index, message ->
                        val previous = state.messages.getOrNull(index - 1)
                        val arrived = remember { fresh.claim(message.id, answer = message.role == MessageRole.ASSISTANT) }
                        Column(
                            modifier = Modifier.omnixArrive(arrived, origin = if (message.role == MessageRole.USER) MineOrigin else TheirsOrigin),
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            // Чат один и длинный: дни разделяет дата.
                            if (previous == null || !sameDay(previous.timestamp, message.timestamp)) {
                                DayLabel(message.timestamp)
                            }
                            if (message.role == MessageRole.REMINDER) {
                                val reminderId = ReminderMessage.decode(message.text)
                                ReminderCard(
                                    reminder = reminderId?.let { state.reminders[it] },
                                    onEdit = { hour, minute -> reminderId?.let { onEditReminder(it, hour, minute) } },
                                    onCancel = { reminderId?.let(onCancelReminder) }
                                )
                            } else {
                                val repeat = repeatTargets[message.id]
                                MessageRow(
                                    message = message,
                                    fromCloud = message.id in state.cloudMessageIds,
                                    adminLabel = state.adminLabels[message.id],
                                    flashFallback = message.id in state.flashFallbackIds,
                                    tier = state.answeredTiers[message.id],
                                    reserveNote = state.reserveNotes[message.id],
                                    onSwitchToFlash = if (message.id in state.proQuotaIds) onSwitchToFlash else null,
                                    threadWidth = threadWidth,
                                    onRepeat = repeat?.let { { onResend(it.question, it.replaceIds) } },
                                    onAskInAuto = repeat?.takeIf { message.text == localRefusal }?.let { { onAskInAuto(it.question, it.replaceIds) } },
                                    editing = message.id == state.editingMessageId,
                                    onEdit = { onEditMessage(message.id) },
                                    busy = state.isSending,
                                    onOpenMenu = { menuFor = message }
                                )
                            }
                        }
                    }
                    // Не хранится в истории (чтение экрана): только в ленте.
                    if (localOnly != null) {
                        item(key = "omnix-local-only") {
                            val arrived = remember(localOnly) { fresh.claimNote(localOnly) }
                            Box(Modifier.omnixArrive(arrived, origin = TheirsOrigin)) {
                                MessageRow(
                                    message = Message(
                                        role = MessageRole.ASSISTANT,
                                        text = localOnly,
                                        timestamp = 0L
                                    ),
                                    fromCloud = false,
                                    threadWidth = threadWidth
                                )
                            }
                        }
                    }
                    if (live != null) {
                        item(key = "omnix-live") {
                            val arrived = remember { fresh.claimLive() }
                            Box(Modifier.omnixArrive(arrived, origin = TheirsOrigin)) {
                                MessageRow(
                                    message = Message(role = MessageRole.ASSISTANT, text = live, timestamp = 0L),
                                    fromCloud = false,
                                    threadWidth = threadWidth
                                )
                            }
                        }
                    }
                    if (showThinking) {
                        item(key = "omnix-thinking") { ThinkingRow() }
                    }
                }
                JumpToEndButton(
                    visible = farFromEnd,
                    onClick = { scope.launch { listState.glideToEnd(motion.smooth.spec()) } },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                )
            }
        }

        ConsentAndBadge(state = state, onAllowCloud = onAllowCloud, onKeepLocal = onKeepLocal)

        ChatComposer(
            text = state.inputText,
            isSending = state.isSending,
            onTextChange = onInputChange,
            onSend = onSend,
            dictationPhase = state.dictation,
            dictationProblem = state.dictationProblem,
            dictation = dictation,
            attachment = state.attachment,
            attachmentError = state.attachmentError,
            attachmentProcessing = state.attachmentProcessing,
            onAttach = onAttach,
            onClearAttachment = onClearAttachment,
            imageId = state.pendingImageId,
            imageProcessing = state.imageProcessing,
            imageError = state.imageError,
            onClearImage = onClearImage,
            editingMessageId = state.editingMessageId,
            onCancelEditing = onCancelEditing,
            onStop = onStop
        )
    }

    menuFor?.let { message ->
        val isUser = message.role == MessageRole.USER
        ChatMessageMenu(
            message = message,
            callbacks = ChatMessageCallbacks(
                onEdit = if (isUser && !state.isSending) { { onEditMessage(it.id) } } else null,
                onSendAgain = if (isUser && !state.isSending) { { onResend(it.text, emptyList()) } } else null,
                onDelete = { onDeleteMessage(it.id) }
            ),
            onDismiss = { menuFor = null }
        )
    }
}

/** Плавно в самый конец: последний ответ бывает длиннее экрана, поэтому после него — ещё и его хвост. */
private suspend fun LazyListState.glideToEnd(spec: FiniteAnimationSpec<Float>) {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0) return
    if (layoutInfo.visibleItemsInfo.lastOrNull()?.index != last) animateScrollToItem(last)
    val info = layoutInfo
    val tail = info.visibleItemsInfo.lastOrNull()?.let { it.offset + it.size + info.afterContentPadding - info.viewportEndOffset } ?: 0
    if (tail > 0) animateScrollBy(tail.toFloat(), spec)
}

/** «Показать более ранние» над длинным чатом. */
@Composable
private fun EarlierRow(onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        ErrorAction(text = stringResource(R.string.omnix_chat_show_earlier), onClick = onClick)
    }
}

/** Дата между сообщениями разных дней: «Сегодня», «Вчера», «21 декабря». */
@Composable
private fun DayLabel(timestamp: Long) {
    val today = stringResource(R.string.omnix_chat_today)
    val yesterday = stringResource(R.string.omnix_chat_yesterday)
    val label = remember(timestamp, today, yesterday) { chatDayLabel(timestamp, System.currentTimeMillis(), today, yesterday) }
    Text(
        text = label,
        style = TextStyle(fontFamily = OmnixSans, fontSize = 12.sp),
        color = OmnixTheme.colors.textTertiary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

private fun sameDay(first: Long, second: Long): Boolean = chatDay(first) == chatDay(second)

private fun chatDay(timestamp: Long): java.time.LocalDate =
    java.time.Instant.ofEpochMilli(timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

internal fun chatDayLabel(timestamp: Long, now: Long, today: String, yesterday: String): String {
    val day = chatDay(timestamp)
    val current = chatDay(now)
    return when {
        day == current -> today
        day == current.minusDays(1) -> yesterday
        else -> {
            val pattern = if (day.year == current.year) "d MMMM" else "d MMMM yyyy"
            java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(day)
        }
    }
}

/** Круглая кнопка «вниз»: появляется, когда лента отмотана от конца. */
@Composable
private fun JumpToEndButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val label = stringResource(R.string.omnix_chat_jump_down)
    AnimatedVisibility(visible, modifier, enter = OmnixTheme.motion.pop(), exit = OmnixTheme.motion.unpop()) {
        Box(
            modifier = Modifier
                .omnixTap(onClick = onClick)
                .size(44.dp)
                .background(colors.surfaceElevated)
                .border(BorderStroke(1.dp, colors.border), CircleShape)
                .clearAndSetSemantics {
                    contentDescription = label
                    role = Role.Button
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(OmnixChevronDownLineIcon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ChatHeader(
    isOnline: Boolean,
    modelPicker: ChatModelPickerState?,
    onOpenModelSheet: () -> Unit,
    onOpenHistory: () -> Unit,
    onNewChat: () -> Unit
) {
    val colors = OmnixTheme.colors
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeaderIconButton(
                icon = OmnixMenuLineIcon,
                label = stringResource(R.string.omnix_chat_history_open),
                onClick = onOpenHistory
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val title = stringResource(R.string.omnix_chat_title)
                if (modelPicker != null) {
                    // Офлайн отвечает только телефон; иначе под заголовком текущая модель.
                    val subtitle = if (isOnline) {
                        modelName(modelPicker.choice)
                    } else {
                        stringResource(R.string.omnix_chat_subtitle_on_device)
                    }
                    ChatModelTitle(
                        picker = modelPicker,
                        title = title,
                        subtitle = subtitle.uppercase(Locale.getDefault()),
                        onClick = onOpenModelSheet
                    )
                } else {
                    Text(
                        text = title,
                        style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HeaderIconButton(
                icon = OmnixNewChatLineIcon,
                label = stringResource(R.string.omnix_chat_new),
                onClick = onNewChat
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.border)
        )
    }
}

@Composable
private fun HeaderIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .omnixTap(pressedScale = 0.86f, onClick = onClick)
            .size(48.dp)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = OmnixTheme.colors.textPrimary, modifier = Modifier.size(22.dp))
    }
}

/** «Чем могу помочь?» по центру и три готовые просьбы над полем ввода. */
@Composable
private fun EmptyChat(modifier: Modifier, onSuggestion: (String) -> Unit) {
    val colors = OmnixTheme.colors
    val suggestions = listOf(
        stringResource(R.string.omnix_chat_suggestion_1),
        stringResource(R.string.omnix_chat_suggestion_2),
        stringResource(R.string.omnix_chat_suggestion_3),
        stringResource(R.string.omnix_chat_suggestion_4),
        stringResource(R.string.omnix_chat_suggestion_5)
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.omnix_chat_empty_title),
                    style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 31.sp),
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.omnixArrive()
                )
                Text(
                    text = stringResource(R.string.omnix_chat_empty_hint),
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 14.sp, lineHeight = 20.sp),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .omnixArrive(delayMs = ARRIVE_STEP_MS)
                        .padding(top = 12.dp)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            suggestions.forEachIndexed { index, text ->
                Text(
                    text = text,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 14.sp, lineHeight = 19.sp),
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .omnixArrive(delayMs = ARRIVE_STEP_MS * (index + 2))
                        .omnixTap(SuggestionShape, pressedScale = 0.95f) { onSuggestion(text) }
                        .widthIn(max = 220.dp)
                        .border(BorderStroke(1.dp, colors.border), SuggestionShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                )
            }
        }
    }
}

/**
 * Одно сообщение. Пользователь — пузырь справа, до 78 % ширины. OMNIX —
 * текст на всю ширину с разметкой, под ним «Скопировать» и, если ответ из
 * облака, подпись. Ошибка — красноватый пузырь со значком.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    message: Message,
    fromCloud: Boolean,
    threadWidth: Dp,
    adminLabel: String? = null,
    flashFallback: Boolean = false,
    tier: com.omnix.assistant.agent.decision.AiTier? = null,
    reserveNote: com.omnix.assistant.core.license.ReserveNote? = null,
    onSwitchToFlash: (() -> Unit)? = null,
    onAskInAuto: (() -> Unit)? = null,
    onRepeat: (() -> Unit)? = null,
    editing: Boolean = false,
    onEdit: (() -> Unit)? = null,
    /** Ответ ещё идёт: менять и повторять вопрос нельзя. Кнопки гаснут, но место держат — соседние не прыгают. */
    busy: Boolean = false,
    onOpenMenu: (() -> Unit)? = null
) {
    val colors = OmnixTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val menuLabel = stringResource(R.string.omnix_chat_more)
    // Долгое нажатие в любом месте сообщения открывает его меню.
    val menuOnLongPress = if (onOpenMenu != null) {
        Modifier.combinedClickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onLongClickLabel = menuLabel,
            onLongClick = {
                Haptics.tick(context)
                onOpenMenu()
            },
            onClick = {}
        )
    } else {
        Modifier
    }
    val isUser = message.role == MessageRole.USER
    val isError = message.role == MessageRole.ERROR
    val sender = stringResource(if (isUser) R.string.omnix_chat_you else R.string.omnix_chat_omnix)
    // Админу (тест моделей) подпись называет модель; выбран Pro, а ответил
    // Flash — «Ответил Flash»; остальным — «Ответ из облака».
    val caption = adminLabel ?: when {
        flashFallback -> stringResource(R.string.omnix_tier_answered_flash)
        fromCloud -> stringResource(R.string.omnix_chat_from_cloud)
        else -> null
    }
    val spoken = remember(message.text) { if (isUser) message.text else spokenAnswer(message.text) }
    val description = if (caption != null && !isUser) "$sender: ${spoken.trimEnd('.')}. $caption" else "$sender: $spoken"

    if (isUser) {
        // Файл из сообщения не показываем целиком: имя файла и вопрос.
        // Фото лежит в сообщении ссылкой: в ленте миниатюра, ссылка не видна.
        val image = remember(message.text) { com.omnix.assistant.domain.files.ChatImageCodec.decode(message.text) }
        val decoded = remember(message.text) { com.omnix.assistant.domain.files.ChatAttachmentCodec.decode(image.question) }
        val shown = decoded.question
        val fileLabel = decoded.fileName?.let { name -> listOfNotNull(name, fileSizeLabel(decoded.sizeBytes ?: -1)).joinToString(", ") }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = listOfNotNull("$sender:", fileLabel, shown.ifEmpty { null }).joinToString(" ") },
            contentAlignment = Alignment.CenterEnd
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                image.imageIds.forEach { id -> ChatImageThumb(imageId = id, size = 180.dp) }
                decoded.fileName?.let { name ->
                    ChatFileCard(
                        name = name,
                        kind = decoded.kind,
                        sizeBytes = decoded.sizeBytes ?: -1,
                        maxWidth = threadWidth * 0.78f
                    )
                }
                if (shown.isNotEmpty()) {
                    UserBubble(
                        text = shown,
                        key = message.id,
                        editing = editing,
                        modifier = Modifier.widthIn(max = threadWidth * 0.82f),
                        clickModifier = menuOnLongPress
                    )
                }
                if (onOpenMenu != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (shown.isNotEmpty()) {
                            CopyButton(text = shown)
                            if (onEdit != null) {
                                SmallIconButton(
                                    icon = Icons.Outlined.Edit,
                                    label = stringResource(R.string.omnix_chat_edit),
                                    enabled = !busy,
                                    onClick = onEdit
                                )
                            }
                        }
                        SmallIconButton(icon = OmnixMoreIcon, label = menuLabel, onClick = onOpenMenu)
                    }
                }
            }
        }
        return
    }

    if (isError) {
        // Спокойное сообщение в ленте: без плашки, тонкая линия слева как
        // единственный акцент, текст обычного размера и приглушённого цвета.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(androidx.compose.foundation.layout.IntrinsicSize.Min)
                .then(menuOnLongPress),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(colors.stateError.copy(alpha = 0.65f))
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = threadWidth * 0.9f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = message.text,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 14.sp, lineHeight = 20.sp),
                    color = colors.textSecondary,
                    modifier = Modifier.semantics { contentDescription = description }
                )
                val retry = onRepeat.takeIf { !busy }
                if (retry != null || onSwitchToFlash != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (retry != null && onAskInAuto != null) {
                            ErrorAction(text = stringResource(R.string.omnix_tier_switch_to_auto), onClick = onAskInAuto)
                        } else if (retry != null) {
                            ErrorAction(text = stringResource(R.string.omnix_chat_retry), onClick = retry)
                        }
                        // Кончился лимит Pro: одно нажатие — и дальше отвечает Flash.
                        if (onSwitchToFlash != null) {
                            ErrorAction(text = stringResource(R.string.omnix_tier_switch_to_flash), onClick = onSwitchToFlash)
                        }
                    }
                }
            }
        }
        return
    }

    // Снимок экрана компьютера: сообщение только из картинки, по нажатию — во весь экран.
    val picture = remember(message.text) { com.omnix.assistant.domain.files.ChatImageCodec.decode(message.text) }
    if (picture.imageIds.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AssistantAvatar()
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                picture.imageIds.forEach { id -> ChatPicture(imageId = id, menuLabel = menuLabel, onOpenMenu = onOpenMenu) }
            }
        }
        return
    }

    val answerText = remember(message.text) { message.visibleText() }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AssistantAvatar()
        // Длинный ответ копируется сразу сверху: до кнопки под ним не нужно листать.
        if (message.text.length > LONG_ANSWER_CHARS) CopyButton(text = answerText)
    }
    Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ChatMarkdown(
            text = message.text,
            style = BubbleText,
            color = colors.textPrimary,
            codeBackground = colors.surfaceElevated,
            accent = colors.accentBrand,
            modifier = Modifier
                .fillMaxWidth()
                .then(menuOnLongPress)
                .semantics { contentDescription = description }
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CopyButton(text = answerText)
            if (onOpenMenu != null) SmallIconButton(icon = OmnixMoreIcon, label = menuLabel, onClick = onOpenMenu)
            if (onRepeat != null) {
                Text(
                    text = stringResource(R.string.omnix_chat_repeat),
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 12.sp),
                    color = colors.textSecondary,
                    modifier = Modifier
                        .omnixTap(enabled = !busy, onClick = onRepeat)
                        .omnixDimmed(busy)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
            // Моно-метка «чем отвечено»; не дублирует «Ответил Flash» и подпись админа.
            if (tier != null && adminLabel == null && !flashFallback) {
                Text(
                    text = if (tier == com.omnix.assistant.agent.decision.AiTier.PRO) "PRO" else "FLASH",
                    style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
                    color = colors.textTertiary
                )
            }
            if (caption != null) {
                if (fromCloud) {
                    Icon(OmnixCloudLineIcon, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(12.dp))
                }
                Text(
                    text = caption,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 11.sp),
                    color = colors.textTertiary
                )
            }
        }
        if (reserveNote != null) {
            Text(
                text = reserveNoteText(reserveNote),
                style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp, lineHeight = 18.sp),
                color = colors.textSecondary
            )
        }
    }
    }
}

/**
 * Пузырь пользователя. Длинный текст свёрнут до нескольких строк: один вопрос
 * не занимает весь экран, целиком он открывается по «Показать полностью».
 */
@Composable
private fun UserBubble(text: String, key: Long, editing: Boolean, modifier: Modifier, clickModifier: Modifier) {
    val colors = OmnixTheme.colors
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var overflows by remember(key, text) { mutableStateOf(text.length > COLLAPSED_CHARS) }
    Column(
        modifier = modifier
            .clip(UserBubbleShape)
            .background(colors.actionPrimary)
            .then(if (editing) Modifier.border(BorderStroke(2.dp, colors.accentBrand), UserBubbleShape) else Modifier)
            .then(clickModifier)
            .animateContentSize(OmnixTheme.motion.smooth.spec(IntSize.VisibilityThreshold))
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = if (expanded) text else text.take(COLLAPSED_CHARS),
            style = BubbleText,
            color = colors.onActionPrimary,
            maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded && it.hasVisualOverflow) overflows = true }
        )
        if (overflows) {
            Text(
                text = stringResource(if (expanded) R.string.omnix_chat_show_less else R.string.omnix_chat_show_full),
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = colors.onActionPrimary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(vertical = 10.dp)
            )
        }
    }
}

/** Маленькая кнопка под сообщением: 32dp, как «Скопировать». */
@Composable
private fun SmallIconButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .omnixTap(pressedScale = 0.86f, enabled = enabled, onClick = onClick)
            .size(32.dp)
            .omnixDimmed(!enabled)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (!enabled) disabled()
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = OmnixTheme.colors.textSecondary, modifier = Modifier.size(16.dp))
    }
}

/** Круглый аватар OMNIX слева от ответа: знак на тёмной подложке (макет «Чат»). */
@Composable
private fun AssistantAvatar() {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(OmnixTheme.colors.surfaceElevated),
        contentAlignment = Alignment.Center
    ) {
        OmnixRingMark(width = 14.dp, height = 15.dp)
    }
}

@Composable
internal fun CopyButton(text: String, size: Dp = 32.dp) {
    val colors = OmnixTheme.colors
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val label = stringResource(if (copied) R.string.omnix_chat_copied else R.string.omnix_chat_copy)
    Box(
        modifier = Modifier
            .omnixTap(pressedScale = 0.86f) {
                clipboard.setText(AnnotatedString(text))
                copied = true
            }
            .size(size)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        OmnixSwapIcon(if (copied) OmnixCheckLineIcon else OmnixCopyLineIcon, tint = colors.textSecondary, size = 16.dp)
    }
}

/**
 * Пауза между отправкой и ответом: по трём точкам бежит волна — точка подпрыгивает и светлеет.
 * Волну читает только слой каждой точки: экран не пересобирается на каждый кадр.
 */
@Composable
private fun ThinkingRow() {
    val color = OmnixTheme.colors.textPrimary
    val label = stringResource(R.string.omnix_chat_thinking)
    // Без движения волны нет вовсе: бесконечный цикл нулевой длины роняет приложение (деление на ноль).
    val phase = if (LocalReducedMotion.current) null else thinkingPhase()
    Row(
        modifier = Modifier
            .omnixArrive(origin = TheirsOrigin)
            .padding(vertical = 8.dp)
            .clearAndSetSemantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        repeat(THINKING_DOTS) { index ->
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .graphicsLayer {
                        val wave = phase?.let { (sin((it.value - index * DOT_LAG) * 2 * PI).toFloat() + 1f) / 2f } ?: STILL_WAVE
                        alpha = DOT_DIM + (1f - DOT_DIM) * wave
                        if (phase != null) translationY = -DOT_HOP.toPx() * wave
                    }
                    .background(color, CircleShape)
            )
        }
    }
}

@Composable
private fun thinkingPhase(): State<Float> = rememberInfiniteTransition(label = "omnixThinking").animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(tween(OmnixTheme.motion.thinkingPulseMs.coerceAtLeast(1), easing = LinearEasing)),
    label = "omnixThinkingPhase"
)

private const val THINKING_DOTS = 3
private const val DOT_LAG = 0.16f
private const val DOT_DIM = 0.3f
private const val STILL_WAVE = 0.5f
private val DOT_HOP = 4.dp
private const val ARRIVE_STEP_MS = 50
private val MineOrigin = TransformOrigin(1f, 1f)
private val TheirsOrigin = TransformOrigin(0f, 0f)

/**
 * Consent first, privacy badge under it: the badge is a warning about text
 * that is still editable, the consent card is a decision that is already
 * pending. They never appear at the same time — the input is empty while
 * consent is pending.
 */
@Composable
private fun ConsentAndBadge(state: ChatUiState, onAllowCloud: () -> Unit, onKeepLocal: () -> Unit) {
    val level = state.privacyClassification.level
    val showBadge = state.inputText.isNotBlank() && (level == PrivacyLevel.PRIVATE || level == PrivacyLevel.SENSITIVE)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OmnixPresence(state.pendingCloudConsent) { pending ->
            CloudConsentCard(
                promptMessage = pending.promptMessage,
                onAllow = onAllowCloud,
                onKeepLocal = onKeepLocal
            )
        }
        OmnixPresence(level.takeIf { showBadge }) { shown ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                PrivacyBadge(level = shown)
            }
        }
    }
}

/**
 * C-02: the cloud consent question, asked in writing exactly as the voice
 * layer asks it aloud. "Keep on device" is as prominent as the request —
 * the decline path is never a faint link (§36).
 */
@Composable
private fun CloudConsentCard(
    promptMessage: String,
    onAllow: () -> Unit,
    onKeepLocal: () -> Unit
) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(CardShape)
            .background(colors.surface)
            .border(BorderStroke(OmnixHairline, colors.border), CardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = promptMessage, style = BubbleText, color = colors.textPrimary)
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_chat_consent_allow),
            onClick = onAllow,
            modifier = Modifier.fillMaxWidth()
        )
        OmnixSecondaryButton(
            text = stringResource(R.string.omnix_chat_consent_keep_local),
            onClick = onKeepLocal,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * CR-17: the debounced classification, shown while the text can still be
 * edited. Quiet by design — it is information, not an alarm.
 */
@Composable
private fun PrivacyBadge(level: PrivacyLevel) {
    val colors = OmnixTheme.colors
    val label = stringResource(
        if (level == PrivacyLevel.SENSITIVE) R.string.omnix_privacy_badge_sensitive else R.string.omnix_privacy_badge_private
    )
    val hint = stringResource(R.string.omnix_privacy_badge_hint)
    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$label. $hint" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OmnixLockIcon(color = colors.textSecondary, size = 13.dp)
        Text(
            text = label,
            style = TextStyle(fontFamily = OmnixSans, fontSize = 12.sp),
            color = colors.textSecondary
        )
    }
}

/**
 * Поле ввода как в ChatGPT: одна «пилюля», внутри — текст, микрофон и круглая кнопка отправки
 * (появляется, когда есть текст). Enter переносит строку, отправляет кнопка. Пока человек
 * говорит, слова появляются в поле, а вместо кнопок бежит волна его голоса ([DictationBar]);
 * отправляет он сам. Поле растёт до шести строк и остаётся редактируемым, пока идёт запрос;
 * двойную отправку отсекает ViewModel.
 */
@Composable
private fun ChatComposer(
    text: String,
    isSending: Boolean,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    dictationPhase: DictationPhase,
    dictationProblem: String?,
    dictation: DictationControls,
    attachment: PendingAttachmentUi? = null,
    attachmentError: com.omnix.assistant.domain.files.FileTextExtractor.Reason? = null,
    attachmentProcessing: AttachmentWork? = null,
    onAttach: () -> Unit = {},
    onClearAttachment: () -> Unit = {},
    imageId: String? = null,
    imageProcessing: Boolean = false,
    imageError: com.omnix.assistant.domain.files.ChatImageRules.Reject? = null,
    onClearImage: () -> Unit = {},
    editingMessageId: Long? = null,
    onCancelEditing: () -> Unit = {},
    onStop: () -> Unit = {}
) {
    val colors = OmnixTheme.colors
    // Поле помнит курсор: текст, пришедший снаружи (правка, диктовка, «Поделиться»),
    // ставит его в конец, а набранное с клавиатуры не трогает.
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val typed = remember { ArrayDeque<String>() }
    LaunchedEffect(text) {
        val echo = typed.indexOf(text)
        if (echo >= 0) repeat(echo + 1) { typed.removeFirst() } else typed.clear()
        if (typed.isEmpty() && field.text != text) field = TextFieldValue(text, TextRange(text.length))
    }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(editingMessageId) {
        if (editingMessageId != null) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val hasText = text.isNotBlank() || attachment != null || imageId != null
    val motion = OmnixTheme.motion
    val room = motion.snappy.spec(IntSize.VisibilityThreshold)
    val dictating = dictationPhase != DictationPhase.OFF
    val focusManager = LocalFocusManager.current
    LaunchedEffect(dictating) {
        // Клавиатура голосу не нужна: без неё видна переписка.
        if (dictating) focusManager.clearFocus()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
    OmnixPresence(editingMessageId) { EditingStrip(onCancel = onCancelEditing) }
    OmnixMorph(Triple(imageId, imageProcessing, imageError)) { (id, processing, error) -> ImageStrip(id, processing, error, onClearImage) }
    OmnixMorph(Triple(attachment, attachmentError, attachmentProcessing)) { (file, error, processing) ->
        AttachmentStrip(file, error, processing, onClearAttachment)
    }
    OmnixPresence(dictationProblem) { ComposerProblem(it) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp)
            .heightIn(min = 52.dp)
            .clip(ComposerShape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), ComposerShape)
            .padding(6.dp)
    ) {
    Row(verticalAlignment = Alignment.Bottom) {
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp, end = if (dictating) 12.dp else 0.dp, top = 8.dp, bottom = 8.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (field.text.isEmpty()) {
                Text(
                    text = stringResource(if (dictating) R.string.omnix_chat_dictation_hint else R.string.omnix_chat_input_hint),
                    style = FieldText,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = field,
                onValueChange = { next ->
                    val changed = next.text != field.text
                    field = next
                    if (changed) {
                        typed.addLast(next.text)
                        onTextChange(next.text)
                    }
                },
                singleLine = false,
                readOnly = dictating,
                textStyle = FieldText.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.textPrimary),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default
                ),
                modifier = Modifier
                    .testTag(CHAT_COMPOSER_FIELD_TAG)
                    .focusRequester(focus)
                    .fillMaxWidth()
                    // Высота ограничена, дальше поле прокручивается само.
                    .heightIn(max = 220.dp)
            )
        }

        AnimatedVisibility(
            visible = !dictating,
            enter = motion.pop() + expandHorizontally(room, expandFrom = Alignment.Start, clip = false),
            exit = motion.unpop() + shrinkHorizontally(room, shrinkTowards = Alignment.Start, clip = false)
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                AttachButton(onAttach)
                MicButton(onClick = dictation.onStart)
                SendButton(
                    visible = hasText || isSending,
                    sending = isSending,
                    onClick = if (isSending) onStop else onSend
                )
            }
        }
    }
    OmnixPresence(dictationPhase.takeIf { dictating }) { phase -> DictationBar(phase, dictation) }
    }
    }
}

/** Скрепка: открывает [ChatAttachSheet]; выбранное уйдёт со следующим сообщением. */
@Composable
private fun AttachButton(onClick: () -> Unit) {
    val attachLabel = stringResource(R.string.omnix_chat_attach)
    Box(
        modifier = Modifier
            .omnixTap(pressedScale = 0.86f, onClick = onClick)
            .size(40.dp)
            .clearAndSetSemantics {
                contentDescription = attachLabel
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = OmnixPaperclipLineIcon,
            contentDescription = null,
            tint = OmnixTheme.colors.textSecondary,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun MicButton(onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val label = stringResource(R.string.omnix_chat_dictation_start)
    Box(
        modifier = Modifier
            .omnixTap(onClick = onClick)
            .size(40.dp)
            .background(colors.actionPrimary)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(OmnixMicLineIcon, contentDescription = null, tint = colors.onActionPrimary, modifier = Modifier.size(20.dp))
    }
}

/**
 * «Отправить», а пока OMNIX отвечает — «Остановить». Кнопка вырастает, когда есть что отправить, и
 * поле уступает ей место; после отправки стрелка улетает вверх, на её месте остаётся квадрат.
 */
@Composable
private fun RowScope.SendButton(visible: Boolean, sending: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val label = stringResource(if (sending) R.string.omnix_chat_stop else R.string.omnix_chat_send)
    val fill by animateColorAsState(
        if (sending) colors.surfaceElevated else colors.textPrimary,
        tween(motion.contentFadeMs),
        label = "omnixSendFill"
    )
    val room = motion.snappy.spec(IntSize.VisibilityThreshold)
    AnimatedVisibility(
        visible = visible,
        enter = motion.pop() + expandHorizontally(room, clip = false),
        exit = motion.unpop() + shrinkHorizontally(room, clip = false)
    ) {
        AnimatedContent(
            targetState = sending,
            modifier = Modifier
                .padding(start = 4.dp)
                .omnixTap(enabled = visible, onClick = onClick)
                .size(40.dp)
                .drawBehind { drawRect(fill) }
                .clearAndSetSemantics {
                    contentDescription = label
                    role = Role.Button
                },
            transitionSpec = {
                val leave = if (targetState) {
                    fadeOut(tween(motion.contentFadeMs)) + slideOutVertically(motion.snappy.spec(IntOffset.VisibilityThreshold)) { -it }
                } else {
                    motion.unpop()
                }
                motion.pop() togetherWith leave
            },
            contentAlignment = Alignment.Center,
            label = "omnixSend"
        ) { stop ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (stop) {
                    Box(Modifier.size(13.dp).background(colors.textPrimary, RoundedCornerShape(3.dp)))
                } else {
                    Icon(OmnixSendLineIcon, contentDescription = null, tint = colors.background, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Над полем ввода: правится отправленное сообщение, ответы после него заменятся. */
@Composable
private fun EditingStrip(onCancel: () -> Unit) {
    val colors = OmnixTheme.colors
    val cancelLabel = stringResource(R.string.omnix_chat_edit_cancel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(Icons.Outlined.Edit, contentDescription = null, tint = colors.accentBrand, modifier = Modifier.size(16.dp))
        Text(
            text = stringResource(R.string.omnix_chat_editing),
            style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp, lineHeight = 18.sp),
            color = colors.textSecondary,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .omnixTap(pressedScale = 0.86f, onClick = onCancel)
                .size(40.dp)
                .clearAndSetSemantics {
                    contentDescription = cancelLabel
                    role = Role.Button
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Close, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

/** Над полем ввода: чип приложенного файла или причина, почему файл не принят. */
@Composable
private fun AttachmentStrip(
    attachment: PendingAttachmentUi?,
    error: com.omnix.assistant.domain.files.FileTextExtractor.Reason?,
    processing: AttachmentWork?,
    onClear: () -> Unit
) {
    val colors = OmnixTheme.colors
    if (attachment != null) {
        val removeLabel = stringResource(R.string.omnix_chat_attach_remove)
        Column {
            Row(
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = fileKindIcon(attachment.kind),
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
                androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = attachment.name,
                    style = FieldText,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 200.dp)
                )
                fileSizeLabel(attachment.sizeBytes)?.let { size ->
                    Text(
                        text = " · $size",
                        style = FieldText,
                        color = colors.textTertiary,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .omnixTap(pressedScale = 0.86f, onClick = onClear)
                        .size(36.dp)
                        .clearAndSetSemantics {
                            contentDescription = removeLabel
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (attachment.truncated) {
                Text(
                    text = stringResource(R.string.omnix_chat_attach_truncated),
                    style = FieldText,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(start = 20.dp, top = 2.dp)
                )
            }
        }
    } else if (processing != null) {
        Text(
            text = stringResource(
                when (processing) {
                    AttachmentWork.READING -> R.string.omnix_chat_attach_reading
                    AttachmentWork.TRANSCRIBING -> R.string.omnix_chat_attach_transcribing
                }
            ),
            style = FieldText,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 20.dp, top = 6.dp)
        )
    } else if (error != null) {
        ComposerProblem(
            stringResource(
                when (error) {
                    com.omnix.assistant.domain.files.FileTextExtractor.Reason.TOO_LARGE -> R.string.omnix_chat_attach_too_large
                    com.omnix.assistant.domain.files.FileTextExtractor.Reason.UNSUPPORTED -> R.string.omnix_chat_attach_unsupported
                    com.omnix.assistant.domain.files.FileTextExtractor.Reason.EMPTY -> R.string.omnix_chat_attach_empty
                    com.omnix.assistant.domain.files.FileTextExtractor.Reason.UNREADABLE -> R.string.omnix_chat_attach_unreadable
                    com.omnix.assistant.domain.files.FileTextExtractor.Reason.TRANSCRIPTION_FAILED ->
                        R.string.omnix_chat_attach_transcription_failed
                }
            )
        )
    }
}

/** Над полем ввода: файл, фото или голос не получились, и почему. */
@Composable
private fun ComposerProblem(text: String) {
    val colors = OmnixTheme.colors
    Text(
        text = text,
        style = FieldText.copy(fontSize = 14.sp, lineHeight = 20.sp),
        color = colors.stateError,
        softWrap = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp)
            .clip(ErrorShape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.stateError.copy(alpha = 0.4f)), ErrorShape)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    )
}

/** Поле ввода чата; в боковом меню есть второе поле — поиск. */
internal const val CHAT_COMPOSER_FIELD_TAG = "chat-composer-field"

/** Свёрнутый вопрос: столько строк видно в пузыре; длиннее — «Показать полностью». */
private const val COLLAPSED_LINES = 8
private const val COLLAPSED_CHARS = 1_200

/** Ответ длиннее экрана: вторая кнопка «Скопировать» у начала. */
private const val LONG_ANSWER_CHARS = 700

/** Над началом ответа остаётся край вопроса. */
private val ANSWER_PEEK = 64.dp

/** Заведомо больше любого сообщения: прокрутка упирается в конец ленты. */

private const val HISTORY_PANEL_FRACTION = 0.5f
private val DRAWER_PUSH = 56.dp
private val HISTORY_PANEL_MIN_WIDTH = 280.dp
private val BubbleText = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp, lineHeight = 24.sp)
private val FieldText = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp, lineHeight = 22.sp)
private val UserBubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
private val ErrorShape = RoundedCornerShape(16.dp)
private val SuggestionShape = RoundedCornerShape(16.dp)
private val ComposerShape = RoundedCornerShape(28.dp)
private val CardShape = RoundedCornerShape(20.dp)

/** Лёгкое действие под сообщением об ошибке: тонкая пилюля, ≥48dp зона нажатия. */
@Composable
private fun ErrorAction(text: String, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val touch = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(touch, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.Medium, fontSize = 13.sp),
            color = colors.textPrimary,
            modifier = Modifier
                .omnixPressScale(touch, 0.94f)
                .clip(CircleShape)
                .indication(touch, LocalIndication.current)
                .border(BorderStroke(1.dp, colors.border), CircleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

/** Миниатюра фото из сообщения: читается из файла приложения, не из базы. */
@Composable
private fun ChatImageThumb(imageId: String, size: Dp) {
    val colors = OmnixTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember(context) { com.omnix.assistant.data.files.ChatImageStore(context.applicationContext) }
    val bitmap by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, imageId) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            store.thumbnail(imageId, 512)
        }
    }
    val label = stringResource(R.string.omnix_chat_image_description)
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceElevated)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Crossfade(bitmap, animationSpec = tween(OmnixTheme.motion.contentFadeMs), label = "omnixThumb") { loaded ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loaded != null) {
                    androidx.compose.foundation.Image(
                        bitmap = loaded.asImageBitmap(),
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Image,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}

/** Картинка в ответе OMNIX: во всю ширину, по нажатию открывается целиком с увеличением. */
@Composable
private fun ChatPicture(imageId: String, menuLabel: String, onOpenMenu: (() -> Unit)?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember(context) { com.omnix.assistant.data.files.ChatImageStore(context.applicationContext) }
    val bitmap by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, imageId) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.thumbnail(imageId, 1_600) }
    }
    var full by remember { mutableStateOf(false) }
    val image = bitmap?.asImageBitmap()
    if (image == null) {
        ChatImageThumb(imageId = imageId, size = 180.dp)
        return
    }
    val label = stringResource(R.string.omnix_chat_image_description)
    androidx.compose.foundation.Image(
        bitmap = image,
        contentDescription = label,
        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { full = true }
    )
    if (onOpenMenu != null) SmallIconButton(icon = OmnixMoreIcon, label = menuLabel, onClick = onOpenMenu)
    if (full) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { full = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            var scale by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
            var shift by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
            val transform = androidx.compose.foundation.gestures.rememberTransformableState { zoom, pan, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                shift = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else shift + pan
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black)
                    .transformable(transform)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { full = false },
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.foundation.Image(
                    bitmap = image,
                    contentDescription = label,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .omnixArrive(fromScale = 0.88f)
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = shift.x, translationY = shift.y)
                )
            }
        }
    }
}

/** Над полем ввода: превью выбранного фото, «готовлю фото…» или причина отказа. */
@Composable
private fun ImageStrip(
    imageId: String?,
    processing: Boolean,
    error: com.omnix.assistant.domain.files.ChatImageRules.Reject?,
    onClear: () -> Unit
) {
    val colors = OmnixTheme.colors
    if (imageId != null) {
        val removeLabel = stringResource(R.string.omnix_chat_image_remove)
        Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
            ChatImageThumb(imageId = imageId, size = 72.dp)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .omnixTap(pressedScale = 0.86f, onClick = onClear)
                    .size(28.dp)
                    .background(colors.surface)
                    .clearAndSetSemantics {
                        contentDescription = removeLabel
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    } else if (processing) {
        Text(
            text = stringResource(R.string.omnix_chat_image_processing),
            style = FieldText,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 20.dp, top = 6.dp)
        )
    } else if (error != null) {
        ComposerProblem(
            stringResource(
                when (error) {
                    com.omnix.assistant.domain.files.ChatImageRules.Reject.UNSUPPORTED -> R.string.omnix_chat_image_unsupported
                    com.omnix.assistant.domain.files.ChatImageRules.Reject.TOO_LARGE -> R.string.omnix_chat_image_too_large
                    com.omnix.assistant.domain.files.ChatImageRules.Reject.UNREADABLE -> R.string.omnix_chat_image_unreadable
                }
            )
        )
    }
}

/** Значок по типу файла. */
private fun fileKindIcon(kind: com.omnix.assistant.domain.files.FileKind?): androidx.compose.ui.graphics.vector.ImageVector =
    when (kind) {
        com.omnix.assistant.domain.files.FileKind.PDF -> Icons.Outlined.PictureAsPdf
        com.omnix.assistant.domain.files.FileKind.XLSX,
        com.omnix.assistant.domain.files.FileKind.SPREADSHEET_TEXT -> Icons.Outlined.TableChart
        com.omnix.assistant.domain.files.FileKind.PPTX -> Icons.Outlined.Slideshow
        com.omnix.assistant.domain.files.FileKind.AUDIO -> Icons.Outlined.Audiotrack
        com.omnix.assistant.domain.files.FileKind.IMAGE -> Icons.Outlined.Image
        com.omnix.assistant.domain.files.FileKind.TEXT -> Icons.Outlined.Article
        else -> Icons.Outlined.Description
    }

/** «1,2 МБ» по правилам языка системы; null — размер неизвестен. */
@Composable
private fun fileSizeLabel(sizeBytes: Long): String? {
    if (sizeBytes < 0) return null
    val context = androidx.compose.ui.platform.LocalContext.current
    return android.text.format.Formatter.formatShortFileSize(context, sizeBytes)
}

/** Карточка файла в пузыре сообщения: значок, имя, тип и размер. */
@Composable
private fun ChatFileCard(
    name: String,
    kind: com.omnix.assistant.domain.files.FileKind?,
    sizeBytes: Long,
    maxWidth: Dp
) {
    val colors = OmnixTheme.colors
    val extension = name.substringAfterLast('.', "").uppercase().take(6)
    val details = listOfNotNull(extension.ifEmpty { null }, fileSizeLabel(sizeBytes)).joinToString(" · ")
    Row(
        modifier = Modifier
            .widthIn(max = maxWidth)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceElevated)
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fileKindIcon(kind),
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        Column {
            Text(
                text = name,
                style = FieldText,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (details.isNotEmpty()) {
                Text(
                    text = details,
                    style = FieldText.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = colors.textTertiary,
                    maxLines = 1
                )
            }
        }
    }
}
