package com.omnix.assistant.agent.tools.accessibility.screen

/** Как шаги называются в вопросе «подтвердите» и в ответе. Введённый текст в ответе не повторяется. */
object ScreenWords {

    /** «нажать «Отправить»» — для вопроса перед выполнением. */
    fun todo(step: ScreenStep): String = when (step) {
        is ScreenStep.Open -> if (step.search == null) "открыть «${step.app}»" else "найти «${step.search}» в «${step.app}»"
        is ScreenStep.Tap -> "нажать «${step.labels.first()}»"
        is ScreenStep.Pick -> "открыть пункт ${step.number}"
        is ScreenStep.Type -> "ввести «${step.text.take(MAX_PREVIEW)}»"
        ScreenStep.Submit -> "нажать ввод"
        is ScreenStep.Scroll -> if (step.down) "пролистать вниз" else "пролистать вверх"
        ScreenStep.Back -> "вернуться назад"
        ScreenStep.Home -> "выйти на главный экран"
        ScreenStep.Recents -> "показать недавние приложения"
    }

    /** Ответ вслух: короткий, если шагов много, — результат и так на экране. */
    fun done(steps: List<ScreenStep>): String =
        if (steps.size > MAX_NAMED) "Готово." else steps.joinToString(", ") { did(it) }.replaceFirstChar(Char::uppercase) + "."

    private fun did(step: ScreenStep): String = when (step) {
        is ScreenStep.Open -> if (step.search == null) "открыл «${step.app}»" else "ищу «${step.search}» в «${step.app}»"
        is ScreenStep.Tap -> "нажал «${step.labels.first()}»"
        is ScreenStep.Pick -> "открыл пункт ${step.number}"
        is ScreenStep.Type -> "ввёл текст"
        ScreenStep.Submit -> "нажал ввод"
        is ScreenStep.Scroll -> if (step.down) "пролистал вниз" else "пролистал вверх"
        ScreenStep.Back -> "вернулся назад"
        ScreenStep.Home -> "вышел на главный экран"
        ScreenStep.Recents -> "показал недавние приложения"
    }

    fun why(reason: ScreenRunResult.Reason): String = when (reason) {
        is ScreenRunResult.Reason.NotFound -> "Не нашёл на экране «${reason.label}»."
        is ScreenRunResult.Reason.NoItem -> "На экране нет пункта ${reason.number}."
        ScreenRunResult.Reason.NoField -> "Не нашёл на экране, куда вводить текст."
        ScreenRunResult.Reason.NothingToScroll -> "На этом экране нечего листать."
        is ScreenRunResult.Reason.NeedsPerson -> "Дальше кнопка «${reason.label}» — нажмите её сами."
        ScreenRunResult.Reason.Password -> "Это поле пароля. Введите его сами."
        is ScreenRunResult.Reason.Private -> "Это приложение защищено: OMNIX не читает его и ничего в нём не нажимает."
        ScreenRunResult.Reason.Interrupted -> "Остановился."
        is ScreenRunResult.Reason.NotOpened -> reason.why
        ScreenRunResult.Reason.Rejected -> "Приложение не приняло нажатие."
    }

    fun code(reason: ScreenRunResult.Reason): String = when (reason) {
        is ScreenRunResult.Reason.NotFound, is ScreenRunResult.Reason.NoItem -> "ELEMENT_NOT_FOUND"
        ScreenRunResult.Reason.NoField -> "NO_EDITABLE_FIELD"
        ScreenRunResult.Reason.NothingToScroll -> "SCROLL_TARGET_NOT_FOUND"
        is ScreenRunResult.Reason.NeedsPerson -> "SCREEN_NEEDS_PERSON"
        ScreenRunResult.Reason.Password -> "PASSWORD_FIELD_PROTECTED"
        is ScreenRunResult.Reason.Private -> "APP_BLOCKED_BY_PRIVACY_POLICY"
        ScreenRunResult.Reason.Interrupted -> "STOPPED_BY_USER"
        is ScreenRunResult.Reason.NotOpened -> "APP_NOT_OPENED"
        ScreenRunResult.Reason.Rejected -> "UI_ACTION_REJECTED"
    }

    private const val MAX_NAMED = 2
    private const val MAX_PREVIEW = 60
}
