package com.omnix.assistant.agent.pc

import java.net.URLEncoder

/** Что человек просит сделать на компьютере. */
sealed interface PcCommand {
    /** Сайт или программа: «открой хром на компьютере». */
    data class Open(val target: String) : PcCommand
    /** Без параметров — вопрос «какая громкость на компьютере». */
    data class Volume(val level: Int? = null, val delta: Int? = null, val mute: Boolean? = null) : PcCommand
    data class Media(val action: String) : PcCommand
    data class Power(val action: String) : PcCommand
    data class Clipboard(val text: String) : PcCommand
    data object Screenshot : PcCommand
    data object Status : PcCommand

    /** Задание для Claude Code. [fresh] — новый разговор, а не продолжение прошлого. */
    data class ClaudeStart(val prompt: String, val fresh: Boolean) : PcCommand
    data object ClaudeStatus : PcCommand
    data object ClaudeStop : PcCommand

    companion object {
        const val SHUTDOWN = "shutdown"
        const val RESTART = "restart"
        const val VOLUME_STEP = 10

        private const val PC = "(?:компьютер\\p{L}*|комп\\p{L}{0,2}|пк|ноутбук\\p{L}*|ноут\\p{L}{0,2}|pc|computer|laptop|komp[ýy]uter\\p{L}*|noutbuk\\p{L}*)"
        private const val END = "(?![\\p{L}\\p{N}])"
        private const val START = "(?<![\\p{L}\\p{N}])"
        private const val CLAUDE = "(?:клод\\p{L}{0,2}|клауд\\p{L}{0,2}|claude|klod\\p{L}{0,2})(?:[\\s-]+(?:код\\p{L}{0,2}|code|kod\\p{L}{0,2}))?$END"

        /** «на компьютере», «на моём ноутбуке», «kompýuterde». */
        private val ON_PC = Regex(
            "$START(?:(?:на|с|в)\\s+(?:(?:моем|мой|этом|нашем)\\s+)?$PC|on\\s+(?:the\\s+|my\\s+)?$PC|(?:komp[ýy]uterde|komp[ýy]uterda|noutbukda))$END"
        )

        private val CLAUDE_START = listOf(
            Regex("^(?:скажи|попроси|передай|поручи|дай задание|дай задачу|поставь задачу|напиши)\\s+$CLAUDE[\\s,:—-]*(?:чтобы?\\s+(?:он\\s+)?)?(.+)$"),
            Regex("^пусть\\s+$CLAUDE[\\s,]+(.+)$"),
            Regex("^(?:задание|задача)\\s+(?:для\\s+)?$CLAUDE[\\s,:—-]+(.+)$"),
            Regex("^(?:tell|ask)\\s+$CLAUDE[\\s,:]+(?:to\\s+)?(.+)$"),
            // «Клод код, почини тесты»: просто «Клод …» может быть и вопросом о художнике.
            Regex("^(?:клод|клауд|claude|klod)[\\s-]+(?:код|code|kod)$END[\\s,:—-]+(.+)$"),
            Regex("^(?:claude|klod)\\S*\\s+a[ýy]t\\S*[\\s,:]+(.+)$")
        )
        private val CLAUDE_STATUS = Regex(
            "^(?:(?:что|как|ну что|ну как)\\s+(?:там\\s+)?(?:у\\s+|с\\s+)?$CLAUDE(?:\\s+(?:там|сделал|ответил|делает|пишет|дела))?" +
                "|что\\s+(?:сделал|делает|ответил|пишет|написал)\\s+$CLAUDE" +
                "|$CLAUDE\\s+(?:уже\\s+)?(?:закончил|готов|сделал|ответил|доделал|работает|всё|все)" +
                "|(?:закончил|доделал)\\s+$CLAUDE" +
                "|(?:is\\s+)?claude(?: code)?\\s+(?:done|finished|ready))$"
        )
        private val CLAUDE_STOP = Regex("^(?:(?:останови|прерви|отмени|прекрати|стоп|stop|хватит)\\s+(?:задание\\s+|работу\\s+)?$CLAUDE|$CLAUDE[\\s,]+(?:стоп|хватит|остановись|stop))$")
        private val FRESH = Regex("^(?:(?:начни\\s+)?(?:новый (?:чат|разговор|диалог)|с чистого листа)|new chat)[\\s,.:;—-]+")

        private val SCREEN = Regex("^(?:(?:сделай|пришли|покажи|дай|скинь)\\s+)?(?:скриншот|скрин|снимок экрана)(?:\\s+экрана)?$|^(?:покажи|что)\\s+(?:сейчас\\s+)?(?:на\\s+)?экран\\p{L}?$|^screenshot$")
        private val PC_SCREEN = Regex("^(?:(?:сделай|пришли|покажи|дай|скинь)\\s+)?(?:скриншот|скрин|снимок экрана|экран)\\s+(?:с\\s+)?$PC$|^что\\s+(?:сейчас\\s+)?на экране\\s+(?:у\\s+)?$PC$")

        private val POWER_OBJECT = Regex("^(заблокируй|выключи|отключи|перезагрузи|перезапусти|усыпи|lock|shut down|turn off|restart|sleep)\\s+(?:(?:мой|the|my)\\s+)?$PC$")
        private val POWER_VERBS = mapOf(
            "заблокируй" to "lock", "lock" to "lock", "выключи" to SHUTDOWN, "отключи" to SHUTDOWN, "shut down" to SHUTDOWN,
            "turn off" to SHUTDOWN, "перезагрузи" to RESTART, "перезапусти" to RESTART, "restart" to RESTART, "усыпи" to "sleep", "sleep" to "sleep"
        )
        private val POWER_CANCEL = Regex("^(?:отмени|останови)\\s+(?:выключение|перезагрузку|отключение)(?:\\s+$PC)?$|^не выключай\\s+$PC$")
        private val STATUS = Regex("^(?:что с|как там)\\s+(?:(?:моим|мой)\\s+)?$PC$|^$PC\\s+(?:включ[её]н|на связи|работает|подключ[её]н|в сети)$")

        private const val VOLUME_ASK_WORDS = "(?:(?:какая|какой|сколько|насколько|узнай|проверь|скажи|покажи|what is the|what's the)\\s+)?(?:(?:сейчас|там)\\s+)?(?:уровень\\s+)?(?:громкост\\p{L}*|volume)"
        private val VOLUME_ASK = Regex("^$VOLUME_ASK_WORDS(?:\\s+(?:сейчас|какая|стоит))*$")
        private val PC_VOLUME_ASK = Regex("^$VOLUME_ASK_WORDS\\s+(?:у\\s+)?$PC$")
        private val VOLUME_TO = Regex("^(?:(?:поставь|сделай|установи|set)\\s+)?(?:громкость|звук|volume)\\D{0,12}?(\\d{1,3})(?:\\s*(?:%|процент\\p{L}*))?$")
        private val VOLUME_MAX = Regex("^(?:(?:поставь|сделай|включи)\\s+)?(?:(?:громкость|звук)\\s+)?(?:на\\s+)?(?:полную|максимум|максимальн\\p{L}+)(?:\\s+громкость)?$")
        private val LOUDER = Regex("^(?:сделай\\s+)?(?:по)?громче$|^(?:прибавь|добавь|увеличь)(?:\\s+(?:громкость|звук))?$|^louder$")
        private val QUIETER = Regex("^(?:сделай\\s+)?(?:по)?тише$|^(?:убавь|уменьши)(?:\\s+(?:громкость|звук))?$|^quieter$")
        private val MUTE = Regex("^(?:выключи|убери|отключи)\\s+звук$|^без звука$|^mute$")
        private val UNMUTE = Regex("^(?:включи|верни)\\s+звук$|^unmute$")

        private val PLAY = Regex("^(?:пауза|на паузу|поставь (?:на паузу|паузу)|останови (?:музыку|видео|песню)|продолжи|играй|включи (?:музыку|видео)|pause|play)(?:\\s+(?:музыку|видео))?$")
        private val NEXT = Regex("^(?:включи\\s+|поставь\\s+)?следующ\\p{L}+(?:\\s+(?:трек|песн\\p{L}|видео|музык\\p{L}))?$|^next$")
        private val PREVIOUS = Regex("^(?:включи\\s+|поставь\\s+)?предыдущ\\p{L}+(?:\\s+(?:трек|песн\\p{L}|видео|музык\\p{L}))?$|^previous$")

        private val YOUTUBE = Regex("^(?:найди|включи|открой|покажи)\\s+(?:на|в)\\s+(?:ютуб\\p{L}?|youtube)\\s+(.+)$")
        private val GOOGLE = Regex("^(?:найди|загугли|погугли|поищи)\\s+(?:(?:в|на)\\s+(?:гугл\\p{L}?|google|интернете)\\s+)?(.+)$")
        private val OPEN = Regex("^(?:открой|запусти|включи|open|start|launch|run)\\s+(?:(?:программу|приложение|сайт|the)\\s+)?(.+)$")
        private val OPEN_TK = Regex("^(.+?)\\s+(?:a[çc]|i[şs]let)$")
        private val COPY = Regex("^(?:скопируй|отправь|перекинь|скинь|copy)\\s+(?:текст[\\s:,]+)?(.+)$")

        /** Просьба сделать что-то на компьютере или null: фраза не о нём. */
        fun parse(rawText: String): PcCommand? {
            val original = rawText.trim().trimEnd('.', '!', '?').trim()
            val q = original.lowercase().replace('ё', 'е')
            if (q.length != original.length) return null
            return claude(q, original) ?: about(q) ?: onPc(q, original)
        }

        /**
         * В фразе сказано «на компьютере»: даже непонятую, её нельзя выполнять на телефоне
         * (23.12: «какая громкость на компьютере?» прибавила громкость телефону).
         */
        fun isAboutPc(text: String): Boolean = ON_PC.containsMatchIn(text.lowercase().replace('ё', 'е'))

        private fun claude(q: String, original: String): PcCommand? {
            if (CLAUDE_STATUS.matches(q)) return ClaudeStatus
            if (CLAUDE_STOP.matches(q)) return ClaudeStop
            val range = CLAUDE_START.firstNotNullOfOrNull { it.find(q)?.groups?.get(1)?.range } ?: return null
            val prompt = original.substring(range)
            val fresh = FRESH.find(q.substring(range))
            return ClaudeStart(prompt.drop(fresh?.value?.length ?: 0).trim().replaceFirstChar { it.uppercase() }, fresh != null)
        }

        /** Компьютер назван сам: «заблокируй компьютер», «что на экране ноутбука». */
        private fun about(q: String): PcCommand? = when {
            PC_SCREEN.matches(q) -> Screenshot
            POWER_CANCEL.matches(q) -> Power("cancel")
            STATUS.matches(q) -> Status
            PC_VOLUME_ASK.matches(q) -> Volume()
            else -> POWER_OBJECT.find(q)?.let { Power(POWER_VERBS.getValue(it.groupValues[1])) }
        }

        /** «… на компьютере»: остальное — обычная команда. */
        private fun onPc(q: String, original: String): PcCommand? {
            val place = ON_PC.find(q) ?: return null
            val rest = cut(q, place.range)
            val said = cut(original, place.range)
            return when {
                SCREEN.matches(rest) -> Screenshot
                VOLUME_ASK.matches(rest) -> Volume()
                VOLUME_MAX.matches(rest) -> Volume(level = 100)
                LOUDER.matches(rest) -> Volume(delta = VOLUME_STEP)
                QUIETER.matches(rest) -> Volume(delta = -VOLUME_STEP)
                MUTE.matches(rest) -> Volume(mute = true)
                UNMUTE.matches(rest) -> Volume(mute = false)
                PLAY.matches(rest) -> Media("play")
                NEXT.matches(rest) -> Media("next")
                PREVIOUS.matches(rest) -> Media("previous")
                else -> VOLUME_TO.find(rest)?.let { Volume(level = it.groupValues[1].toInt().coerceAtMost(100)) }
                    ?: search(YOUTUBE, rest, said, "https://www.youtube.com/results?search_query=")
                    ?: tail(OPEN, rest, said)?.let(::Open)
                    ?: tail(OPEN_TK, rest, said)?.let(::Open)
                    ?: search(GOOGLE, rest, said, "https://www.google.com/search?q=")
                    ?: tail(COPY, rest, said)?.let(::Clipboard)
            }
        }

        private fun search(shape: Regex, q: String, original: String, site: String): PcCommand? =
            tail(shape, q, original)?.let { Open(site + URLEncoder.encode(it, "UTF-8")) }

        private fun tail(shape: Regex, q: String, original: String): String? =
            shape.find(q)?.groups?.get(1)?.range?.let { original.substring(it).trim(' ', ',', ':', '«', '»', '"') }?.takeIf { it.isNotEmpty() }

        /** Вырезает «на компьютере»; q и original режутся одинаково, поэтому позиции совпадают. */
        private fun cut(text: String, place: IntRange): String {
            val before = text.substring(0, place.first).trimEnd(' ', ',')
            val after = text.substring(place.last + 1).trimStart(' ', ',', ':')
            return if (before.isEmpty() || after.isEmpty()) before + after else "$before $after"
        }

        /**
         * Проект, названный в задании: «в проекте омникс почини тесты». Сравнение на слух:
         * «омникс» и omnix-fix-list — одно и то же. null — проект не назван.
         */
        fun projectIn(prompt: String, projects: List<String>): String? {
            val q = prompt.lowercase().replace('ё', 'е')
            val said = Regex("${START}проект\\p{L}{0,2}[\\s«\"]+([\\p{L}\\p{N}_.-]+(?:\\s+[\\p{L}\\p{N}_.-]+)?)").find(q)?.groupValues?.get(1) ?: return null
            val words = said.split(' ')
            for (name in listOf(sound(said), sound(words.first()))) {
                if (name.length < MIN_NAME) continue
                projects.firstOrNull { sound(it) == name }?.let { return it }
                projects.firstOrNull { sound(it).startsWith(name) }?.let { return it }
            }
            return null
        }

        private const val MIN_NAME = 3
        private val LATIN = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y",
            'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
            'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch", 'ы' to "y", 'э' to "e", 'ю' to "yu", 'я' to "ya",
            'x' to "ks", 'c' to "k", 'q' to "k", 'w' to "v"
        )

        private fun sound(name: String): String =
            name.lowercase().filter { it.isLetterOrDigit() }.map { LATIN[it] ?: if (it == 'ь' || it == 'ъ') "" else it.toString() }.joinToString("")
    }
}
