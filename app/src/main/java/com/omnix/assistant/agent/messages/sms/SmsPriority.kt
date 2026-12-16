package com.omnix.assistant.agent.messages.sms

/**
 * SMS от человека или сервисное. На «какие важные SMS пришли» OMNIX читает
 * SMS от людей, а баланс оператора, банк, рекламу и коды подтверждения
 * только считает.
 *
 * Человек пишет с обычного номера телефона. Оператор, банк и магазины —
 * с имени («TMCELL», «Halkbank») или короткого номера. Коды подтверждения
 * не читаются вслух, даже если пришли с обычного номера.
 */
object SmsPriority {

    private const val MIN_PHONE_DIGITS = 7

    private val ONE_TIME_CODE = Regex(
        "(?:код|code|kod|parol|пароль|otp)[^\\p{L}\\d]{0,20}\\d{3,8}|\\d{3,8}[^\\p{L}\\d]{0,5}(?:—|-|is|это|–)?\\s*(?:ваш|your)?\\s*(?:код|code)",
        RegexOption.IGNORE_CASE
    )

    fun isPersonal(entry: SmsEntry): Boolean {
        val address = entry.address.trim()
        if (address.any { it.isLetter() }) return false
        if (address.count { it.isDigit() } < MIN_PHONE_DIGITS) return false
        return !ONE_TIME_CODE.containsMatchIn(entry.body)
    }
}
