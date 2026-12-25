package com.omnix.assistant.agent.tools.accessibility.screen

import com.omnix.assistant.agent.tools.accessibility.PolicyDecision

/** Что сейчас на экране. */
sealed interface ScreenView {
    data class Ready(val elements: List<ScreenElement>) : ScreenView

    /** Банк, пароли, экран блокировки: не читаем и не нажимаем. */
    data class Blocked(val decision: PolicyDecision.Blocked) : ScreenView

    /** Окно меняется или служба выключена. */
    data object Gone : ScreenView
}

/**
 * Руки и глаза на экране; на телефоне — служба специальных возможностей.
 * Элемент действителен до следующего [look]: после него номера уже другие.
 */
interface ScreenPort {
    fun look(): ScreenView
    suspend fun tap(element: ScreenElement): Boolean
    fun type(element: ScreenElement, text: String): Boolean
    fun submit(element: ScreenElement): Boolean
    fun scroll(down: Boolean): Boolean
    fun press(step: ScreenStep): Boolean

    suspend fun open(step: ScreenStep.Open): Opening

    /** Ждёт, пока экран изменится после последнего [look], но не дольше [maxMs]. */
    suspend fun awaitChange(maxMs: Long)
}

sealed interface Opening {
    /** [searched] — приложение открылось сразу с результатами поиска. */
    data class Opened(val searched: Boolean) : Opening
    data class Failed(val why: String) : Opening
}

sealed interface ScreenRunResult {
    data class Done(val tookMs: Long) : ScreenRunResult

    /** Дальше не вышло; [done] — сколько шагов сделано. */
    data class Stopped(val done: Int, val reason: Reason) : ScreenRunResult

    sealed interface Reason {
        data class NotFound(val label: String) : Reason
        data class NoItem(val number: Int) : Reason
        data object NoField : Reason
        data object NothingToScroll : Reason

        /** Кнопка из тех, что нажимает только человек. */
        data class NeedsPerson(val label: String) : Reason
        data object Password : Reason
        data class Private(val decision: PolicyDecision.Blocked) : Reason
        data object Interrupted : Reason
        data class NotOpened(val why: String) : Reason
        data object Rejected : Reason
    }
}

/**
 * Проходит шаги подряд. Пауз «на всякий случай» нет: следующий шаг начинается, как только на экране
 * появилось то, что для него нужно. Поэтому скорость зависит от приложения, а не от OMNIX.
 */
class ScreenRunner(
    private val port: ScreenPort,
    private val progress: ScreenProgress,
    private val now: () -> Long
) {
    private class Stop(val reason: ScreenRunResult.Reason) : RuntimeException(null, null, false, false)

    /** На эти шаги человек уже сказал «да»: до начала о них спросила политика. */
    private var agreed: List<ScreenStep> = emptyList()
    private var elements: List<ScreenElement> = emptyList()
    private var searching = false
    private var patienceMs = STILL_SCREEN_MS

    /** Список, который был на экране до поиска: подсказки и прошлые результаты — ещё не ответ. */
    private var oldItems: List<ScreenElement> = emptyList()

    suspend fun run(steps: List<ScreenStep>): ScreenRunResult {
        val startedAt = now()
        agreed = ScreenRisk.riskySteps(steps)
        elements = emptyList()
        oldItems = emptyList()
        searching = false
        patienceMs = STILL_SCREEN_MS
        progress.begin()
        try {
            steps.forEachIndexed { i, step ->
                progress.onStep(i + 1, steps.size, step)
                try {
                    stopIfInterrupted()
                    perform(step)
                } catch (stop: Stop) {
                    return ScreenRunResult.Stopped(i, stop.reason)
                }
                // После своего же нажатия экран меняется: ждём дольше, чем на неподвижном.
                patienceMs = if (step is ScreenStep.Open) OPENING_MS else TRANSITION_MS
            }
            return ScreenRunResult.Done(now() - startedAt)
        } finally {
            progress.end()
        }
    }

    private suspend fun perform(step: ScreenStep) {
        when (step) {
            is ScreenStep.Open -> open(step)
            is ScreenStep.Tap -> {
                press(step) { findOrScroll(step.labels.first()) { ScreenMatcher.find(it, step.labels) } }
                searching = step.labels.any(ScreenRisk::isSearch)
            }
            is ScreenStep.Pick -> press(step) { item(step.number) }
            is ScreenStep.Type -> type(step)
            ScreenStep.Submit -> submit(step)
            is ScreenStep.Scroll -> repeat(step.times) { i ->
                stopIfInterrupted()
                if (!port.scroll(step.down)) {
                    // Долистали до края — это не ошибка.
                    if (i == 0) stop(ScreenRunResult.Reason.NothingToScroll) else return
                }
                port.awaitChange(REACTION_MS)
            }
            ScreenStep.Back, ScreenStep.Home, ScreenStep.Recents -> {
                if (!port.press(step)) stop(ScreenRunResult.Reason.Rejected)
                port.awaitChange(REACTION_MS)
            }
        }
    }

    private suspend fun open(step: ScreenStep.Open) {
        val searched = when (val opening = port.open(step)) {
            is Opening.Failed -> stop(ScreenRunResult.Reason.NotOpened(opening.why))
            is Opening.Opened -> opening.searched
        }
        if (step.search == null || searched) return
        patienceMs = OPENING_MS
        type(ScreenStep.Type(step.search, ScreenStep.SEARCH_LABELS))
        patienceMs = TRANSITION_MS
        submit(ScreenStep.Submit)
    }

    private suspend fun type(step: ScreenStep.Type) {
        val field = if (step.into.isEmpty()) {
            await(patienceMs, ScreenMatcher::field) ?: stop(ScreenRunResult.Reason.NoField)
        } else {
            fieldNamed(step)
        }
        if (field.password) stop(ScreenRunResult.Reason.Password)
        searching = searching || isSearchField(field)
        oldItems = ScreenMatcher.items(elements)
        if (!port.type(field, step.text)) stop(ScreenRunResult.Reason.Rejected)
        port.awaitChange(REACTION_MS)
    }

    /**
     * Поле, названное в просьбе. Вместо строки поиска на экране часто лупа, а за ней — ещё одна
     * нарисованная строка: нажимаем, пока не откроется настоящая.
     */
    private suspend fun fieldNamed(step: ScreenStep.Type): ScreenElement {
        val wantsSearch = step.into.any(ScreenRisk::isSearch)
        val tapped = mutableSetOf<String>()
        while (true) {
            val opened = tapped.isNotEmpty()
            val found = await(if (opened) FIELD_MS else patienceMs) { seen ->
                ScreenMatcher.find(seen.filter { it.editable }, step.into)
                    ?: if (opened) ScreenMatcher.field(seen) else ScreenMatcher.find(seen, step.into)
            } ?: ScreenMatcher.find(elements.filter { it.label !in tapped }, step.into)?.takeIf { opened && tapped.size < FIELD_TAPS }
                // «В поиск» не нашли, а курсор стоит в чате: искать там нельзя.
                ?: ScreenMatcher.field(elements)?.takeIf { !wantsSearch }
                ?: stop(ScreenRunResult.Reason.NoField)
            if (found.editable) {
                searching = wantsSearch
                return found
            }
            press(step) { found }
            tapped += found.label
        }
    }

    private suspend fun submit(step: ScreenStep) {
        val field = await(patienceMs, ScreenMatcher::field) ?: stop(ScreenRunResult.Reason.NoField)
        // Ввод в чате отправляет сообщение: без согласия — только в строке поиска.
        if (step !in agreed && !searching && !isSearchField(field)) stop(ScreenRunResult.Reason.NeedsPerson(ENTER_KEY))
        oldItems = ScreenMatcher.items(elements)
        if (!port.submit(field)) stop(ScreenRunResult.Reason.Rejected)
        port.awaitChange(REACTION_MS)
    }

    /** Экран мог перерисоваться прямо перед нажатием — тогда ищем и нажимаем ещё раз. */
    private suspend fun press(step: ScreenStep, locate: suspend () -> ScreenElement) {
        repeat(TAP_ATTEMPTS) {
            val element = locate()
            guard(step, element)
            if (port.tap(element)) {
                port.awaitChange(REACTION_MS)
                return
            }
            port.awaitChange(REACTION_MS)
        }
        stop(ScreenRunResult.Reason.Rejected)
    }

    /**
     * Последняя проверка, уже по настоящей надписи. Просили нажать безобидное, а кнопка удаляет, платит
     * или отправляет — останавливаемся. То же, если согласились на «Купить», а на кнопке «Купить за 990».
     */
    private fun guard(step: ScreenStep, element: ScreenElement) {
        val labels = labelsOf(element)
        val limit = if (step is ScreenStep.Pick) ScreenRisk.ITEM_WORDS else ScreenRisk.BUTTON_WORDS
        val risky = labels.firstOrNull { ScreenRisk.isRisky(it, limit) }
        if (risky != null && !(step in agreed && step is ScreenStep.Tap && step.labels.any { ScreenRisk.same(it, risky) })) {
            stop(ScreenRunResult.Reason.NeedsPerson(risky))
        }
        val agreement = labels.firstOrNull(ScreenRisk::isAgreement) ?: return
        if (elements.any { it !== element && ScreenRisk.isRiskyQuestion(it.text) }) {
            stop(ScreenRunResult.Reason.NeedsPerson(agreement))
        }
    }

    private fun labelsOf(element: ScreenElement): List<String> =
        listOf(element.text, element.description).filter { it.isNotEmpty() }
            .ifEmpty { listOfNotNull(ScreenMatcher.inside(elements, element).firstOrNull { it.label.isNotEmpty() }?.label) }
            .ifEmpty { listOf(element.id.replace('_', ' ')) }

    /** Нужного нет на виду — листаем вниз, но недалеко. */
    private suspend fun findOrScroll(label: String, find: (List<ScreenElement>) -> ScreenElement?): ScreenElement {
        await(patienceMs, find)?.let { return it }
        repeat(LOOK_FURTHER) {
            if (!port.scroll(down = true)) stop(ScreenRunResult.Reason.NotFound(label))
            port.awaitChange(REACTION_MS)
            await(REACTION_MS, find)?.let { return it }
        }
        stop(ScreenRunResult.Reason.NotFound(label))
    }

    /** Пункт списка — только когда список перестал меняться: иначе вместо видео нажмётся подсказка поиска. */
    private suspend fun item(number: Int): ScreenElement {
        val changing = patienceMs != STILL_SCREEN_MS
        val startedAt = now()
        var last: List<ScreenElement> = emptyList()
        var sameSince = startedAt
        return await(patienceMs) { seen ->
            val items = ScreenMatcher.items(seen)
            if (!sameItems(items, last)) {
                last = items
                sameSince = now()
            }
            val old = oldItems.isNotEmpty() && sameItems(items, oldItems) && now() - startedAt < OLD_ITEMS_MS
            val still = !changing || now() - sameSince >= STILL_ITEMS_MS
            items.getOrNull(number - 1).takeIf { still && !old }
        } ?: stop(ScreenRunResult.Reason.NoItem(number))
    }

    private fun sameItems(a: List<ScreenElement>, b: List<ScreenElement>): Boolean =
        a.size == b.size && a.zip(b).all { (x, y) -> x.label == y.label && x.box == y.box }

    /** Смотрит на экран после каждого изменения, пока не найдёт; null — за [limitMs] не появилось. */
    private suspend fun <T : Any> await(limitMs: Long, find: (List<ScreenElement>) -> T?): T? {
        val deadline = now() + limitMs
        while (true) {
            stopIfInterrupted()
            val view = port.look()
            if (view is ScreenView.Ready) {
                elements = view.elements
                find(view.elements)?.let { return it }
            }
            val left = deadline - now()
            if (left <= 0) {
                if (view is ScreenView.Blocked) stop(ScreenRunResult.Reason.Private(view.decision))
                return null
            }
            port.awaitChange(minOf(left, LOOK_AGAIN_MS))
        }
    }

    private fun isSearchField(field: ScreenElement): Boolean =
        listOf(field.hint, field.description, field.id.replace('_', ' ')).any(ScreenRisk::isSearch)

    private fun stopIfInterrupted() {
        if (progress.interrupted) stop(ScreenRunResult.Reason.Interrupted)
    }

    private fun stop(reason: ScreenRunResult.Reason): Nothing = throw Stop(reason)

    internal companion object {
        const val STILL_SCREEN_MS = 1_200L
        const val TRANSITION_MS = 5_000L
        const val OPENING_MS = 10_000L
        const val STILL_ITEMS_MS = 400L
        const val OLD_ITEMS_MS = 2_500L
        const val REACTION_MS = 300L
        const val LOOK_AGAIN_MS = 250L
        const val FIELD_MS = 2_500L
        const val FIELD_TAPS = 2
        const val LOOK_FURTHER = 3
        const val TAP_ATTEMPTS = 2
        const val ENTER_KEY = "Ввод"
    }
}
