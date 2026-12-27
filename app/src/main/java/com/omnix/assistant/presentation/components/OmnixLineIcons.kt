package com.omnix.assistant.presentation.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Line icons of the design v2 canvas: a 24-unit grid, 2-unit round stroke.
 * The path data is taken from the canvas as is, so the app draws exactly what
 * the canvas shows; the colour comes from the `tint` of the `Icon` that
 * renders them. Circles and rounded rects are written as arcs.
 */
// Design «Трафарет»: a 1.6-unit stroke, lighter than v2's 2 to sit with the thin mark.
private fun omnixLineIcon(name: String, vararg paths: String): ImageVector =
    omnixLineIcon(name, 1.6f, *paths)

private fun omnixLineIcon(name: String, strokeWidth: Float, vararg paths: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        paths.forEach { data ->
            addPath(
                pathData = addPathNodes(data),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
    }.build()

// ---- Tab bar ----

val OmnixChatBubbleLineIcon: ImageVector = omnixLineIcon(
    "ChatBubble",
    "M21 12a8 8 0 0 1-11.6 7.1L4 20l1-4.6A8 8 0 1 1 21 12z"
)

val OmnixHeadphonesLineIcon: ImageVector = omnixLineIcon(
    "Headphones",
    "M4 15v-3a8 8 0 0 1 16 0v3",
    // rect x=3 y=14 w=5 h=7 rx=2 and rect x=16 y=14 w=5 h=7 rx=2
    "M5 14h1a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-1a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z",
    "M18 14h1a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-1a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z"
)

val OmnixPersonLineIcon: ImageVector = omnixLineIcon(
    "Person",
    // circle cx=12 cy=8 r=4
    "M8 8a4 4 0 1 0 8 0a4 4 0 1 0-8 0",
    "M4 21a8 8 0 0 1 16 0"
)

// ---- Chat attachments ----

val OmnixPaperclipLineIcon: ImageVector = omnixLineIcon(
    "Paperclip",
    "M21.44 11.05l-9.19 9.19a6 6 0 0 1-8.49-8.49l9.19-9.19a4 4 0 0 1 5.66 5.66l-9.2 9.19a2 2 0 0 1-2.83-2.83l8.49-8.48"
)

val OmnixCameraLineIcon: ImageVector = omnixLineIcon(
    "Camera",
    "M4.5 7.5h2.6l1.5-2.3a1 1 0 0 1 .8-.4h5.2a1 1 0 0 1 .8.4l1.5 2.3h2.6a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-15a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z",
    // circle cx=12 cy=13.2 r=3.6
    "M8.4 13.2a3.6 3.6 0 1 0 7.2 0a3.6 3.6 0 1 0-7.2 0"
)

val OmnixImageLineIcon: ImageVector = omnixLineIcon(
    "Image",
    // rect x=3.5 y=4 w=17 h=16 rx=2.5
    "M6 4h12a2.5 2.5 0 0 1 2.5 2.5v11a2.5 2.5 0 0 1-2.5 2.5H6a2.5 2.5 0 0 1-2.5-2.5v-11A2.5 2.5 0 0 1 6 4z",
    // circle cx=8.7 cy=9.2 r=1.7
    "M7 9.2a1.7 1.7 0 1 0 3.4 0a1.7 1.7 0 1 0-3.4 0",
    "M3.8 17.2l4.4-4 3.2 2.8 4.4-4.6 4.7 4.6"
)

// ---- Home quick actions ----

val OmnixTranslatorLineIcon: ImageVector = omnixLineIcon(
    "Translator",
    "M4 5h8", "M8 3v2", "M5 9c1.5 3 4 5 7 6", "M11 5c-1 4-3 7-6 9",
    "M13 21l4-9 4 9", "M14.5 18h5"
)

/** Память: большая и малая искры. */
val OmnixMemoryLineIcon: ImageVector = omnixLineIcon(
    "Memory",
    "M12 3.5l1.9 5.1 5.1 1.9-5.1 1.9L12 17.5l-1.9-5.1L5 10.5l5.1-1.9z",
    "M18.5 16l.7 1.8 1.8.7-1.8.7-.7 1.8-.7-1.8-1.8-.7 1.8-.7z"
)

val OmnixAlarmLineIcon: ImageVector = omnixLineIcon(
    "Alarm",
    // circle cx=12 cy=13 r=8
    "M4 13a8 8 0 1 0 16 0a8 8 0 1 0-16 0",
    "M12 9v4l2 2", "M5 3L2 6", "M22 6l-3-3"
)

val OmnixBoltLineIcon: ImageVector = omnixLineIcon(
    "Bolt",
    "M13 2L4 14h7l-1 8 9-12h-7z"
)

/** The on-device chip in the Home status pill. */
val OmnixOnDeviceLineIcon: ImageVector = omnixLineIcon(
    "OnDevice",
    // rect x=6.5 y=2.5 w=11 h=19 rx=2.5
    "M9 2.5h6a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 0 1-2.5 2.5h-6a2.5 2.5 0 0 1-2.5-2.5v-14a2.5 2.5 0 0 1 2.5-2.5z",
    "M10.5 18.5h3"
)

/** Ноутбук: экран и подставка. */
val OmnixComputerLineIcon: ImageVector = omnixLineIcon(
    "Computer",
    "M6 5h12a1.5 1.5 0 0 1 1.5 1.5v8.5h-15v-8.5a1.5 1.5 0 0 1 1.5-1.5z",
    "M2.5 19h19"
)

/** Колонка: корпус и динамик. */
val OmnixSpeakerLineIcon: ImageVector = omnixLineIcon(
    "Speaker",
    "M8 2.5h8a2 2 0 0 1 2 2v15a2 2 0 0 1-2 2h-8a2 2 0 0 1-2-2v-15a2 2 0 0 1 2-2z",
    "M12 17.5a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
    "M12 7h.01"
)

// ---- Translator ----

val OmnixBackLineIcon: ImageVector = omnixLineIcon("Back", "M15 18l-6-6 6-6")

// ---- Chat header ----

/** История чатов. */
val OmnixMenuLineIcon: ImageVector = omnixLineIcon("Menu", "M4 7h16", "M4 12h16", "M4 17h10")

/** Новый чат: карандаш над строкой. */
val OmnixNewChatLineIcon: ImageVector = omnixLineIcon(
    "NewChat",
    "M12 20h8",
    "M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z"
)

/** Удалить: корзина. */
val OmnixTrashLineIcon: ImageVector = omnixLineIcon(
    "Trash",
    "M4 7h16",
    "M10 11v6",
    "M14 11v6",
    "M6 7l1 13h10l1-13",
    "M9 7V4h6v3"
)

val OmnixSwapLineIcon: ImageVector = omnixLineIcon("Swap", "M7 7h13l-4-4", "M17 17H4l4 4")

val OmnixPauseLineIcon: ImageVector = omnixLineIcon("Pause", 2.2f, "M9 5v14", "M15 5v14")

// Music mini-player: play and next in the same stroke as Pause.
val OmnixPlayLineIcon: ImageVector = omnixLineIcon("Play", 2.2f, "M8 5v14l11-7z")

val OmnixNextLineIcon: ImageVector = omnixLineIcon("Next", 2.2f, "M6 6v12l9-6z", "M18 6v12")

val OmnixPreviousLineIcon: ImageVector = omnixLineIcon("Previous", 2.2f, "M18 6v12l-9-6z", "M6 6v12")

/** Свернуть полноэкранный плеер: шеврон вниз. */
val OmnixChevronDownLineIcon: ImageVector = omnixLineIcon("ChevronDown", 2.2f, "M6 9l6 6 6-6")

// ---- Full-screen player: filled transport glyphs (большие кнопки читаются заливкой, не линией) ----

private fun omnixFilledIcon(name: String, vararg paths: String): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        paths.forEach { data -> addPath(pathData = addPathNodes(data), fill = SolidColor(Color.Black)) }
    }.build()

val OmnixPlayFilledIcon: ImageVector =
    omnixFilledIcon("PlayFilled", "M8.5 4.9c-.8-.5-1.8.1-1.8 1v12.2c0 .9 1 1.5 1.8 1l9.6-6.1c.7-.5.7-1.5 0-2z")
val OmnixPauseFilledIcon: ImageVector = omnixFilledIcon(
    "PauseFilled",
    "M7.5 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z",
    "M14.5 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z"
)
val OmnixNextFilledIcon: ImageVector = omnixFilledIcon(
    "NextFilled",
    "M5.8 6.3c-.7-.4-1.5.1-1.5.9v9.6c0 .8.8 1.3 1.5.9l7.4-4.8c.6-.4.6-1.3 0-1.7z",
    "M17.2 6h1.6a.9.9 0 0 1 .9.9v10.2a.9.9 0 0 1-.9.9h-1.6a.9.9 0 0 1-.9-.9V6.9a.9.9 0 0 1 .9-.9z"
)
val OmnixPreviousFilledIcon: ImageVector = omnixFilledIcon(
    "PreviousFilled",
    "M18.2 6.3c.7-.4 1.5.1 1.5.9v9.6c0 .8-.8 1.3-1.5.9l-7.4-4.8c-.6-.4-.6-1.3 0-1.7z",
    "M5.2 6h1.6a.9.9 0 0 1 .9.9v10.2a.9.9 0 0 1-.9.9H5.2a.9.9 0 0 1-.9-.9V6.9a.9.9 0 0 1 .9-.9z"
)

val OmnixMicLineIcon: ImageVector = omnixLineIcon(
    "Mic",
    2.2f,
    // rect x=9 y=3 w=6 h=11 rx=3
    "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0v-5a3 3 0 0 1 3-3z",
    "M5 11a7 7 0 0 0 14 0",
    "M12 18v3"
)

val OmnixCloseLineIcon: ImageVector = omnixLineIcon("Close", 2.2f, "M6 6l12 12", "M18 6L6 18")

// ---- Chat ----

/** "More": three filled dots (r = 1.8), the one filled glyph of the canvas. */
val OmnixMoreIcon: ImageVector = ImageVector.Builder(
    name = "More",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
).apply {
    listOf(5f, 12f, 19f).forEach { cx ->
        addPath(
            pathData = addPathNodes("M${cx - 1.8f} 12a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0-3.6 0z"),
            fill = SolidColor(Color.Black)
        )
    }
}.build()

/** Дождь в схемах: туча и три капли. */
val OmnixRainLineIcon: ImageVector = omnixLineIcon(
    "Rain", 2f,
    "M17 15a4 4 0 1 0-1.2-7.8A5.5 5.5 0 0 0 5 8.8a3.6 3.6 0 0 0 1 6.2z",
    "M8 18.5l-1 2.5", "M12.5 18.5l-1 2.5", "M17 18.5l-1 2.5"
)

val OmnixCloudLineIcon: ImageVector = omnixLineIcon(
    "Cloud",
    "M17.5 19a4.5 4.5 0 1 0-1.4-8.8A6 6 0 0 0 4 12a4 4 0 0 0 1 7.9z"
)

val OmnixSendLineIcon: ImageVector = omnixLineIcon("Send", 2.2f, "M12 19V5", "M5 12l7-7 7 7")

/** Поиск по чатам: лупа. */
val OmnixSearchLineIcon: ImageVector = omnixLineIcon(
    "Search",
    "M11 4a7 7 0 1 1 0 14a7 7 0 1 1 0-14z",
    "M20 20l-4-4"
)

/** Скопировать ответ: два листа. */
val OmnixCopyLineIcon: ImageVector = omnixLineIcon(
    "Copy",
    "M10 8h9a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1h-9a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z",
    "M5 16V5a1 1 0 0 1 1-1h10"
)

/** Поверх других приложений: один слой над другим. */
val OmnixLayersLineIcon: ImageVector = omnixLineIcon("Layers", "M12 3.5l9 5-9 5-9-5z", "M3 13.5l9 5 9-5")

/** Скопировано: галочка. */
val OmnixCheckLineIcon: ImageVector = omnixLineIcon("Check", 2.2f, "M5 12l5 5 9-10")

// ---- Me ----

val OmnixChevronLineIcon: ImageVector = omnixLineIcon("Chevron", "M9 18l6-6-6-6")

// ---- Me rows (2026-10-22: настоящие иконки вместо двухбуквенных плиток) ----

/** Голос ответа: динамик со звуковыми волнами. */
val OmnixVoiceLineIcon: ImageVector = omnixLineIcon(
    "Voice",
    "M4 9.5v5h3.5L12 18V6L7.5 9.5z",
    "M15.5 9a4 4 0 0 1 0 6",
    "M18 6.5a7.5 7.5 0 0 1 0 11"
)

/** ИИ-модель: плата с уровнями. */
val OmnixSparkLineIcon: ImageVector = omnixLineIcon(
    "Spark",
    "M7 6h10a3 3 0 0 1 3 3v6a3 3 0 0 1-3 3H7a3 3 0 0 1-3-3V9a3 3 0 0 1 3-3z",
    "M9 10v4", "M12 9v6", "M15 11v2"
)

/** Оформление: круг, разделённый на светлую и тёмную половины. */
val OmnixAppearanceLineIcon: ImageVector = omnixLineIcon(
    "Appearance",
    // circle cx=12 cy=12 r=8
    "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0",
    "M12 4v16", "M12 7.5h6", "M12 12h8", "M12 16.5h6"
)

/** Язык: буква «A» и знак перевода. */
val OmnixLanguageLineIcon: ImageVector = omnixLineIcon(
    "Language",
    "M3 18l4.5-11L12 18", "M4.6 14.2h5.8",
    "M14 9h7", "M17.5 7v2",
    "M15 9c.7 3 2.5 5.5 5.5 7", "M20 9c-.6 3-2.4 5.5-5.5 7"
)

/** Сеть, сайт: глобус с меридианами. */
val OmnixGlobeLineIcon: ImageVector = omnixLineIcon(
    "Globe",
    // circle cx=12 cy=12 r=9
    "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0",
    "M3 12h18",
    "M12 3c2.6 2.6 3.8 5.6 3.8 9s-1.2 6.4-3.8 9", "M12 3c-2.6 2.6-3.8 5.6-3.8 9s1.2 6.4 3.8 9"
)

/** Без интернета: перечёркнутый глобус. */
val OmnixOfflineLineIcon: ImageVector = omnixLineIcon(
    "Offline",
    "M6.3 5a9 9 0 0 0 12.7 12.7", "M9.2 3.45a9 9 0 0 1 11.35 11.35",
    "M3 12h9", "M16 12h5",
    "M4 3l17 17"
)

/** Wi-Fi: три дуги и точка. */
val OmnixWifiLineIcon: ImageVector = omnixLineIcon(
    "Wifi",
    "M2.5 9.5a13.5 13.5 0 0 1 19 0", "M5.8 13a8.8 8.8 0 0 1 12.4 0", "M9 16.3a4.3 4.3 0 0 1 6 0", "M12 19.5v.01"
)

/** Место: метка на карте. */
val OmnixLocationLineIcon: ImageVector = omnixLineIcon(
    "Location",
    "M12 21.5c4.5-4.6 7-8.2 7-11.5a7 7 0 1 0-14 0c0 3.3 2.5 6.9 7 11.5z",
    "M9.5 10a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"
)

/** Показать скрытое: глаз. */
val OmnixEyeLineIcon: ImageVector = omnixLineIcon(
    "Eye",
    "M2.5 12c2.4-4.4 5.6-6.5 9.5-6.5s7.1 2.1 9.5 6.5c-2.4 4.4-5.6 6.5-9.5 6.5s-7.1-2.1-9.5-6.5z",
    "M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0"
)

/** Уведомления: колокольчик. */
val OmnixBellLineIcon: ImageVector = omnixLineIcon(
    "Bell",
    "M6 16V11a6 6 0 0 1 12 0v5l2 2H4z",
    "M10 21h4"
)

/** Навесной замок: разрешения, закрытое, «только на телефоне». Щит — защита и приватность. */
val OmnixLockLineIcon: ImageVector = omnixLineIcon(
    "Lock",
    "M7 11h10a2 2 0 0 1 2 2v5.5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V13a2 2 0 0 1 2-2z",
    "M8 11V7.5a4 4 0 0 1 8 0V11",
    "M12 14.8v2"
)

// ---- Подвкладки: действия и темы строк (24.12) ----

/** Поделиться: стрелка вверх из лотка. */
val OmnixShareLineIcon: ImageVector = omnixLineIcon(
    "Share",
    "M12 15V4",
    "M8 8l4-4 4 4",
    "M5 13v5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5"
)

/** Скачать: стрелка вниз в лоток. */
val OmnixDownloadLineIcon: ImageVector = omnixLineIcon(
    "Download",
    "M12 4v11",
    "M8 11l4 4 4-4",
    "M5 20h14"
)

/** Выделить текст: буква и курсор. */
val OmnixSelectTextLineIcon: ImageVector = omnixLineIcon(
    "SelectText",
    "M4 8V6h10v2",
    "M9 6v12",
    "M7 18h4",
    "M19 5v14",
    "M17.5 5h3",
    "M17.5 19h3"
)

/** Ещё раз, обновить. */
val OmnixRefreshLineIcon: ImageVector = omnixLineIcon(
    "Refresh",
    "M20 12a8 8 0 1 1-2.3-5.7",
    "M20 4v4.5h-4.5"
)

/** Карандаш: изменить. */
val OmnixEditLineIcon: ImageVector = omnixLineIcon(
    "Edit",
    "M4 20l1-4.5L16 4.5l3.5 3.5L8.5 19z",
    "M13.5 7l3.5 3.5"
)

/** Закрепить. */
val OmnixPinLineIcon: ImageVector = omnixLineIcon(
    "Pin",
    "M9 4h6l-1 6 3 3.5H7L10 10z",
    "M12 13.5V20"
)

val OmnixBluetoothLineIcon: ImageVector = omnixLineIcon(
    "Bluetooth",
    "M7 8l10 8-5 4V4l5 4-10 8"
)

/** Ключ: код копии, пароль. */
val OmnixKeyLineIcon: ImageVector = omnixLineIcon(
    "Key",
    "M4 15.5a4 4 0 1 0 8 0a4 4 0 1 0-8 0",
    "M11 12.5L19.5 4",
    "M16 7.5l2.5 2.5"
)

val OmnixFolderLineIcon: ImageVector = omnixLineIcon(
    "Folder",
    "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"
)

val OmnixMailLineIcon: ImageVector = omnixLineIcon(
    "Mail",
    "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z",
    "M3.5 7.5l8.5 6 8.5-6"
)

/** Трубка: звонки. */
val OmnixCallLineIcon: ImageVector = omnixLineIcon(
    "Call",
    "M6 3h3l2 5-2.5 1.5a11 11 0 0 0 6 6L16 13l5 2v3a2 2 0 0 1-2 2A16 16 0 0 1 4 5a2 2 0 0 1 2-2z"
)

/** Щит с галочкой: подтверждения, защита. */
val OmnixShieldLineIcon: ImageVector = omnixLineIcon(
    "Shield",
    "M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z",
    "M9 11.5l2.2 2.2 4-4.2"
)

/** Шкала: скорость речи. */
val OmnixSpeedLineIcon: ImageVector = omnixLineIcon(
    "Speed",
    "M5 18a9 9 0 1 1 14 0",
    "M12 14l4-5"
)

val OmnixVibrationLineIcon: ImageVector = omnixLineIcon(
    "Vibration",
    "M9 4h6a1.5 1.5 0 0 1 1.5 1.5v13A1.5 1.5 0 0 1 15 20H9a1.5 1.5 0 0 1-1.5-1.5v-13A1.5 1.5 0 0 1 9 4z",
    "M4 9v6",
    "M20 9v6"
)

/** Два ползунка: чувствительность, управление. */
val OmnixTuneLineIcon: ImageVector = omnixLineIcon(
    "Tune",
    "M4 8h9",
    "M17 8h3",
    "M13 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0",
    "M4 16h3",
    "M11 16h9",
    "M7 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0"
)

val OmnixBatteryLineIcon: ImageVector = omnixLineIcon(
    "Battery",
    "M5 8h12a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2z",
    "M22 11v2",
    "M7 11v2",
    "M11 11v2"
)

val OmnixInfoLineIcon: ImageVector = omnixLineIcon(
    "Info",
    "M12 21a9 9 0 1 0 0-18a9 9 0 0 0 0 18z",
    "M12 11v5",
    "M12 8v.01"
)

/** Карта: тариф и оплата. */
val OmnixCardLineIcon: ImageVector = omnixLineIcon(
    "Card",
    "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z",
    "M3 10h18",
    "M7 15h3"
)

val OmnixDocumentLineIcon: ImageVector = omnixLineIcon(
    "Document",
    "M7 3h7l5 5v11a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
    "M14 3v5h5",
    "M9 13h6",
    "M9 17h4"
)

/** Часы: история, время. */
val OmnixClockLineIcon: ImageVector = omnixLineIcon(
    "Clock",
    "M12 21a9 9 0 1 0 0-18a9 9 0 0 0 0 18z",
    "M12 7v5l3.5 2"
)

val OmnixPlusLineIcon: ImageVector = omnixLineIcon(
    "Plus",
    "M12 5v14",
    "M5 12h14"
)

val OmnixMoonLineIcon: ImageVector = omnixLineIcon(
    "Moon",
    "M20 14a8.2 8.2 0 1 1-10-10a6.8 6.8 0 0 0 10 10z"
)

/** Человек с раскинутыми руками: специальные возможности. */
val OmnixAccessibilityLineIcon: ImageVector = omnixLineIcon(
    "Accessibility",
    "M12 5.5v.01",
    "M5 9l5 1.2v3.3L8 20",
    "M19 9l-5 1.2v3.3L16 20",
    "M10 13.5h4"
)
