package com.omnix.assistant.presentation.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.TrendingDown
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DirectionsBoat
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Factory
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.LocalHospital
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.LocationCity
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.Park
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Power
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terrain
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Thunderstorm
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WaterDrop
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.ui.graphics.vector.ImageVector
import com.omnix.assistant.presentation.components.OmnixRainLineIcon

/** Линейная иконка схемы и эмодзи, которые она заменяет: эмодзи в иллюстрациях не рисуются (23.12). */
private class SchemeIcon(val emoji: String, val image: () -> ImageVector)

/** Имена — те же, что в подсказке сервера DEFAULT_CHAT_SYSTEM_PROMPT. */
private val SCHEME_ICONS: Map<String, SchemeIcon> = mapOf(
    "sun" to SchemeIcon("☀🌞🌅🌄🌤") { Icons.Outlined.WbSunny },
    "moon" to SchemeIcon("🌙🌛🌜🌕🌑😴💤") { Icons.Outlined.DarkMode },
    "cloud" to SchemeIcon("☁⛅🌥🌫") { Icons.Outlined.Cloud },
    "rain" to SchemeIcon("🌧🌦☔") { OmnixRainLineIcon },
    "storm" to SchemeIcon("⛈🌩") { Icons.Outlined.Thunderstorm },
    "snow" to SchemeIcon("❄☃⛄🌨🧊") { Icons.Outlined.AcUnit },
    "wind" to SchemeIcon("💨🌬🍃🌪") { Icons.Outlined.Air },
    "water" to SchemeIcon("💧💦🚰🧴") { Icons.Outlined.WaterDrop },
    "river" to SchemeIcon("🌊🏞🏖") { Icons.Outlined.Waves },
    "fire" to SchemeIcon("🔥🕯") { Icons.Outlined.LocalFireDepartment },
    "mountain" to SchemeIcon("⛰🏔🗻🌋🪨") { Icons.Outlined.Terrain },
    "tree" to SchemeIcon("🌳🌲🌴🎄") { Icons.Outlined.Park },
    "plant" to SchemeIcon("🌱🌿🍀🌾🪴") { Icons.Outlined.Eco },
    "flower" to SchemeIcon("🌸🌺🌻🌹🌷🌼") { Icons.Outlined.LocalFlorist },
    "animal" to SchemeIcon("🐾🐱🐈🐶🐕🐭🐰🦊🐻🐼🐯🦁🐮🐷🐴🐎🐪🐫🐑🐔🐦🐟") { Icons.Outlined.Pets },
    "earth" to SchemeIcon("🌍🌎🌏🌐🗺") { Icons.Outlined.Public },
    "person" to SchemeIcon("👤🧑👨👩🙂😊") { Icons.Outlined.Person },
    "people" to SchemeIcon("👥👪👫🤝") { Icons.Outlined.Groups },
    "child" to SchemeIcon("👶🧒👦👧") { Icons.Outlined.ChildCare },
    "heart" to SchemeIcon("❤🧡💛💚💙💜🫀💕💖") { Icons.Outlined.FavoriteBorder },
    "pulse" to SchemeIcon("💓💗🩺") { Icons.Outlined.MonitorHeart },
    "brain" to SchemeIcon("🧠🤔") { Icons.Outlined.Psychology },
    "eye" to SchemeIcon("👁👀👓") { Icons.Outlined.Visibility },
    "hand" to SchemeIcon("✋🖐👋👆👉") { Icons.Outlined.PanTool },
    "food" to SchemeIcon("🍽🍴🍕🍔🍎🍏🍞🥗🥩🍲") { Icons.Outlined.Restaurant },
    "drink" to SchemeIcon("☕🍵🥤") { Icons.Outlined.LocalCafe },
    "home" to SchemeIcon("🏠🏡") { Icons.Outlined.Home },
    "city" to SchemeIcon("🏙🏢🌆") { Icons.Outlined.LocationCity },
    "school" to SchemeIcon("🏫🎓") { Icons.Outlined.School },
    "book" to SchemeIcon("📖📚📕📗📘📙") { Icons.AutoMirrored.Outlined.MenuBook },
    "work" to SchemeIcon("💼") { Icons.Outlined.WorkOutline },
    "money" to SchemeIcon("💰💵💴💶💷💸🪙") { Icons.Outlined.Payments },
    "card" to SchemeIcon("💳") { Icons.Outlined.CreditCard },
    "cart" to SchemeIcon("🛒🛍") { Icons.Outlined.ShoppingCart },
    "bank" to SchemeIcon("🏦🏛") { Icons.Outlined.AccountBalance },
    "savings" to SchemeIcon("🐖") { Icons.Outlined.Savings },
    "chart" to SchemeIcon("📊") { Icons.Outlined.BarChart },
    "up" to SchemeIcon("📈⬆⤴") { Icons.AutoMirrored.Outlined.TrendingUp },
    "down" to SchemeIcon("📉⬇⤵") { Icons.AutoMirrored.Outlined.TrendingDown },
    "time" to SchemeIcon("⏰🕐🕒🕓🕕🕗🕘🕛⌚⏱") { Icons.Outlined.Schedule },
    "wait" to SchemeIcon("⏳⌛") { Icons.Outlined.HourglassEmpty },
    "calendar" to SchemeIcon("📅📆🗓") { Icons.Outlined.CalendarToday },
    "phone" to SchemeIcon("📱📲") { Icons.Outlined.Smartphone },
    "computer" to SchemeIcon("💻🖥") { Icons.Outlined.Computer },
    "chip" to SchemeIcon("💾🧮") { Icons.Outlined.Memory },
    "robot" to SchemeIcon("🤖") { Icons.Outlined.SmartToy },
    "battery" to SchemeIcon("🔋🪫") { Icons.Outlined.BatteryFull },
    "plug" to SchemeIcon("🔌") { Icons.Outlined.Power },
    "bolt" to SchemeIcon("⚡") { Icons.Outlined.Bolt },
    "idea" to SchemeIcon("💡") { Icons.Outlined.Lightbulb },
    "camera" to SchemeIcon("📷📸") { Icons.Outlined.PhotoCamera },
    "mic" to SchemeIcon("🎤🎙") { Icons.Outlined.Mic },
    "sound" to SchemeIcon("🔊🔉🔈📢📣") { Icons.AutoMirrored.Outlined.VolumeUp },
    "headphones" to SchemeIcon("🎧") { Icons.Outlined.Headphones },
    "music" to SchemeIcon("🎵🎶🎼🎸") { Icons.Outlined.MusicNote },
    "video" to SchemeIcon("🎬🎥📹📺") { Icons.Outlined.Videocam },
    "game" to SchemeIcon("🎮🕹🎲") { Icons.Outlined.SportsEsports },
    "chat" to SchemeIcon("💬🗨🗣💭") { Icons.Outlined.ChatBubbleOutline },
    "mail" to SchemeIcon("✉📧📩📨") { Icons.Outlined.Email },
    "call" to SchemeIcon("📞☎") { Icons.Outlined.Call },
    "bell" to SchemeIcon("🔔") { Icons.Outlined.Notifications },
    "search" to SchemeIcon("🔍🔎") { Icons.Outlined.Search },
    "lock" to SchemeIcon("🔒🔐🔓") { Icons.Outlined.Lock },
    "key" to SchemeIcon("🔑🗝") { Icons.Outlined.VpnKey },
    "shield" to SchemeIcon("🛡👮") { Icons.Outlined.Shield },
    "check" to SchemeIcon("✅☑") { Icons.Outlined.CheckCircle },
    "cancel" to SchemeIcon("❌🚫⛔🛑") { Icons.Outlined.Cancel },
    "warning" to SchemeIcon("⚠🚨") { Icons.Outlined.WarningAmber },
    "question" to SchemeIcon("❓❔") { Icons.AutoMirrored.Outlined.HelpOutline },
    "star" to SchemeIcon("⭐🌟✨") { Icons.Outlined.StarOutline },
    "flag" to SchemeIcon("🚩🏁") { Icons.Outlined.Flag },
    "place" to SchemeIcon("📍📌🧭") { Icons.Outlined.Place },
    "road" to SchemeIcon("🛣") { Icons.Outlined.Route },
    "car" to SchemeIcon("🚗🚕🚙🏎") { Icons.Outlined.DirectionsCar },
    "bus" to SchemeIcon("🚌🚎") { Icons.Outlined.DirectionsBus },
    "train" to SchemeIcon("🚆🚂🚄🚇") { Icons.Outlined.Train },
    "plane" to SchemeIcon("✈🛫🛬") { Icons.Outlined.Flight },
    "ship" to SchemeIcon("🚢⛵🛥") { Icons.Outlined.DirectionsBoat },
    "truck" to SchemeIcon("🚚🚛") { Icons.Outlined.LocalShipping },
    "rocket" to SchemeIcon("🚀🛰") { Icons.Outlined.RocketLaunch },
    "tool" to SchemeIcon("🔧🔨🛠🪛") { Icons.Outlined.Build },
    "gear" to SchemeIcon("⚙") { Icons.Outlined.Settings },
    "factory" to SchemeIcon("🏭") { Icons.Outlined.Factory },
    "building" to SchemeIcon("🏗🧱") { Icons.Outlined.Construction },
    "science" to SchemeIcon("🔬🧪⚗🧬⚛") { Icons.Outlined.Science },
    "medicine" to SchemeIcon("💊💉🩹") { Icons.Outlined.Medication },
    "hospital" to SchemeIcon("🏥🚑") { Icons.Outlined.LocalHospital },
    "sport" to SchemeIcon("🏋💪⚽🏀🏆🥇") { Icons.Outlined.FitnessCenter },
    "run" to SchemeIcon("🏃🚶") { Icons.AutoMirrored.Outlined.DirectionsRun },
    "law" to SchemeIcon("⚖") { Icons.Outlined.Balance },
    "sync" to SchemeIcon("🔄🔁♻🔃") { Icons.Outlined.Sync },
    "send" to SchemeIcon("📤") { Icons.AutoMirrored.Outlined.Send },
    "download" to SchemeIcon("📥") { Icons.Outlined.Download },
    "file" to SchemeIcon("📄📃📝📋🧾") { Icons.Outlined.Description },
    "folder" to SchemeIcon("📁📂🗂") { Icons.Outlined.Folder },
    "box" to SchemeIcon("📦🎁") { Icons.Outlined.Inventory2 },
    "network" to SchemeIcon("🕸") { Icons.Outlined.Hub },
    "wifi" to SchemeIcon("📶📡") { Icons.Outlined.Wifi },
    "link" to SchemeIcon("🔗") { Icons.Outlined.Link },
    "code" to SchemeIcon("") { Icons.Outlined.Code },
    "bug" to SchemeIcon("🐛🐞🦠") { Icons.Outlined.BugReport },
    "temperature" to SchemeIcon("🌡") { Icons.Outlined.Thermostat },
    "layers" to SchemeIcon("🥞") { Icons.Outlined.Layers },
    "art" to SchemeIcon("🎨🖌") { Icons.Outlined.Palette }
)

private val NAME_PARTS = Regex("[^a-z]+")

internal fun schemeIconImage(name: String): ImageVector? = SCHEME_ICONS[name]?.image?.invoke()

/** «rain», «Rain cloud», «heavy_rain» → известное имя или null. */
internal fun schemeIconByName(raw: String): String? {
    val name = raw.trim().lowercase()
    return if (name in SCHEME_ICONS) name else name.split(NAME_PARTS).firstOrNull { it in SCHEME_ICONS }
}

/** Модель всё же поставила эмодзи → имя похожей иконки или null. */
internal fun schemeIconByEmoji(text: String): String? {
    val codes = text.codePoints().toArray()
    return SCHEME_ICONS.entries.firstOrNull { (_, icon) -> icon.emoji.codePoints().anyMatch { it in codes } }?.key
}

private const val VARIATION_SELECTOR = 0xFE0F
private const val ZERO_WIDTH_JOINER = 0x200D

/** Галочка и крестик в сравнениях несут смысл — они остаются обычными знаками. */
private fun isEmoji(code: Int): Boolean = when (code) {
    in 0x2713..0x2718 -> false
    VARIATION_SELECTOR, ZERO_WIDTH_JOINER, 0x20E3 -> true
    else -> code in 0x1F000..0x1FAFF || code in 0x2600..0x27BF || code in 0x2B00..0x2BFF || code in 0x231A..0x23FF
}

private val SPACES = Regex(" {2,}")

/** Текст иллюстрации без эмодзи: «Дождь 🌧️» → «Дождь», «✅ быстро» → «✓ быстро». */
internal fun withoutEmoji(text: String): String {
    val plain = StringBuilder()
    text.replace("✅", "✓").replace("❌", "✗").codePoints().forEach { if (!isEmoji(it)) plain.appendCodePoint(it) }
    return plain.replace(SPACES, " ").trim()
}
