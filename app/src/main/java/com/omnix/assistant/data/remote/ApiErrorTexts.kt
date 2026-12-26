package com.omnix.assistant.data.remote

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.downloader.isUpdateDownloading
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Тексты ошибок облака для пользователя: показываются в чате и озвучиваются.
 *
 * Раньше они были зашиты по-русски в [OmnixApiClient], и туркменский или английский
 * пользователь при сбое сети слышал русскую фразу (аудит 13.12). В приложении работает
 * [AndroidApiErrorTexts] на ресурсах всех языков; [Russian] — для JVM-тестов без Android.
 */
interface ApiErrorTexts {

    /** Сообщение по machine-readable коду сервера (`QUOTA_EXCEEDED`, `HTTP_502`…). */
    fun forCode(code: String): String

    /** Сетевой сбой с конкретной причиной: нет интернета, DNS, SSL, таймаут. */
    fun network(e: IOException): String

    fun local(kind: Local): String

    enum class Local {
        RESPONSE_TOO_LARGE, REQUEST_FAILED, STT_FAILED, EMPTY_RESPONSE, CANCELLED,
        OFFLINE, PRIVACY_BLOCKED, ON_DEVICE_DECLINED, ON_DEVICE_UNAVAILABLE, EMPTY_REQUEST,

        /** Офлайн-модель ответила грубостью — вместо её ответа спокойная фраза. */
        LOCAL_CALM_REPLY,

        /** Офлайн-модель повторила реплику пользователя вместо ответа. */
        LOCAL_NOT_UNDERSTOOD,

        /** Голосом расслышали две-три буквы: действовать по ним нельзя. Вопрос в конце — OMNIX слушает дальше. */
        HEARD_ONLY_A_SCRAP,

        /** Вопрос о фактах без облака: маленькая модель выдумывает названия, имена и даты. */
        LOCAL_FACTS_NEED_CLOUD,

        /** Облако молчит — ответ дала модель на телефоне (решение владельца 14.12). */
        CLOUD_SILENT_LOCAL_ANSWER,

        /** Нет связи с облаком, а файл или фото умеет разбирать только оно. */
        CLOUD_NEEDED_FILE,

        /** Нет связи с облаком, а просят действие, которого телефон сам не понял. */
        CLOUD_NEEDED_ACTION,

        /** Нет связи с облаком, а вопрос — о фактах, которые маленькая модель выдумает. */
        CLOUD_NEEDED_FACTS
    }

    /** Русские тексты без Android-ресурсов (JVM-тесты). */
    object Russian : ApiErrorTexts {
        override fun forCode(code: String): String = when (code) {
            "UNAUTHORIZED" -> "Требуется активация. Проверьте код в настройках."
            "FORBIDDEN" -> "Операция недоступна для вашего тарифа."
            "PAYMENT_REQUIRED" -> "Тариф не активен. Продлите его в разделе «Тарифы»."
            "LICENSE_EXPIRED" -> "Срок тарифа истёк. Продлите его в разделе «Тарифы»."
            "LICENSE_REVOKED" -> "Доступ отключён. Напишите в поддержку OMNIX."
            "RATE_LIMITED" -> "Слишком много запросов. Подождите немного."
            "QUOTA_EXCEEDED" -> "Дневной лимит тарифа исчерпан. Продолжим завтра."
            "PRIVACY_POLICY_VIOLATION" ->
                "Этот запрос помечен как приватный и не может быть обработан в облаке."
            "PROVIDER_TIMEOUT" -> "Сервер AI не ответил вовремя. Попробуйте ещё раз."
            "SERVER_BUSY" -> "Сейчас много желающих. Попробуйте через несколько секунд."
            "PROVIDER_UNAVAILABLE",
            "ALL_PROVIDERS_UNAVAILABLE" -> "ИИ сейчас перегружен, попробуйте через минуту."
            "PROVIDER_ERROR" -> "Ошибка на стороне сервиса AI."
            "INVALID_REQUEST" -> "Сервер не принял запрос: проверьте текст и вложения."
            "PAYLOAD_TOO_LARGE" -> "Запрос слишком длинный."
            // Неизвестный код показываем как есть: иначе HTTP_502 не отличить от HTTP_302
            // при разборе жалоб (логов у sideload-приложения нет).
            else -> "Не удалось связаться с сервером OMNIX (код $code)."
        }

        override fun network(e: IOException): String = NetworkErrorMessages.messageFor(e)

        override fun local(kind: Local): String = when (kind) {
            Local.RESPONSE_TOO_LARGE -> "Сервер OMNIX вернул слишком большой ответ."
            Local.REQUEST_FAILED -> "Не удалось выполнить запрос."
            Local.STT_FAILED -> "Не удалось распознать речь."
            Local.EMPTY_RESPONSE -> "Сервер вернул пустой ответ."
            Local.CANCELLED -> "Запрос отменён."
            Local.OFFLINE ->
                "Нет подключения к интернету. Локальные команды (фонарик, звук, батарея, приложения, память) работают офлайн."
            Local.PRIVACY_BLOCKED ->
                "Запрос содержит приватные данные или не прошёл проверку приватности. Во внешний сервис он не отправлен."
            Local.ON_DEVICE_DECLINED ->
                "Сейчас выбрано «Локально», а для этого нужен интернет. Включите «Авто»."
            Local.ON_DEVICE_UNAVAILABLE -> "Модель на телефоне сейчас недоступна"
            Local.EMPTY_REQUEST -> "Запрос не может быть пустым."
            Local.LOCAL_CALM_REPLY -> "Давайте без грубостей. Чем могу помочь?"
            Local.LOCAL_NOT_UNDERSTOOD -> "Не совсем понял. Скажите, пожалуйста, по-другому."
            Local.HEARD_ONLY_A_SCRAP -> "Не расслышал. Можете повторить?"
            Local.LOCAL_FACTS_NEED_CLOUD ->
                "Без интернета я могу перепутать названия, имена и даты, поэтому гадать не буду. Включите «Авто» — отвечу точно."
            Local.CLOUD_SILENT_LOCAL_ANSWER -> "Сеть не отвечает, отвечаю сам."
            Local.CLOUD_NEEDED_FILE ->
                "Файлы и фото разбирает облако, а оно сейчас не отвечает. Проверьте интернет или VPN и повторите — файл прикладывать заново не нужно."
            Local.CLOUD_NEEDED_ACTION ->
                "Чтобы это сделать, мне нужно облако, а оно сейчас не отвечает. Проверьте интернет или VPN и повторите."
            Local.CLOUD_NEEDED_FACTS ->
                "Облако сейчас не отвечает, а без него я могу перепутать названия, имена и даты. Проверьте интернет или VPN и повторите — отвечу точно."
        }
    }
}

@Singleton
class AndroidApiErrorTexts @Inject constructor(
    @ApplicationContext private val context: Context
) : ApiErrorTexts {

    override fun forCode(code: String): String = when (code) {
        "UNAUTHORIZED" -> context.getString(R.string.api_err_unauthorized)
        "FORBIDDEN" -> context.getString(R.string.api_err_forbidden)
        "PAYMENT_REQUIRED" -> context.getString(R.string.api_err_payment_required)
        "LICENSE_EXPIRED" -> context.getString(R.string.api_err_license_expired)
        "LICENSE_REVOKED" -> context.getString(R.string.api_err_license_revoked)
        "RATE_LIMITED" -> context.getString(R.string.api_err_rate_limited)
        "QUOTA_EXCEEDED" -> context.getString(R.string.api_err_quota)
        "PRIVACY_POLICY_VIOLATION" -> context.getString(R.string.api_err_privacy)
        "PROVIDER_TIMEOUT" -> context.getString(R.string.api_err_provider_timeout)
        "SERVER_BUSY" -> context.getString(R.string.api_err_server_busy)
        "PROVIDER_UNAVAILABLE",
        "ALL_PROVIDERS_UNAVAILABLE" -> context.getString(R.string.api_err_provider_unavailable)
        "PROVIDER_ERROR" -> context.getString(R.string.api_err_provider_error)
        "INVALID_REQUEST" -> context.getString(R.string.api_err_invalid_request)
        "PAYLOAD_TOO_LARGE" -> context.getString(R.string.api_err_payload_too_large)
        else -> context.getString(R.string.api_err_unknown, code)
    }

    override fun network(e: IOException): String {
        val reason = context.getString(
            when (NetworkErrorMessages.kindOf(e)) {
                // Обновление через медленный VPN забирает весь интернет, и ответ не успевает прийти:
                // говорим причину, а не «сервер молчит» (Alcatel 3L, 23.12).
                NetworkErrorMessages.Kind.TIMEOUT ->
                    if (isUpdateDownloading(context)) R.string.api_err_net_busy_download else R.string.api_err_net_timeout
                NetworkErrorMessages.Kind.NO_HOST -> R.string.api_err_net_no_host
                NetworkErrorMessages.Kind.NO_CONNECTION -> R.string.api_err_net_no_connection
                NetworkErrorMessages.Kind.SECURITY -> R.string.api_err_net_ssl
                NetworkErrorMessages.Kind.INTERRUPTED -> R.string.api_err_net_other
            }
        )
        return context.getString(R.string.api_err_network, reason)
    }

    override fun local(kind: ApiErrorTexts.Local): String = context.getString(
        when (kind) {
            ApiErrorTexts.Local.RESPONSE_TOO_LARGE -> R.string.api_err_response_too_large
            ApiErrorTexts.Local.REQUEST_FAILED -> R.string.api_err_request_failed
            ApiErrorTexts.Local.STT_FAILED -> R.string.api_err_stt_failed
            ApiErrorTexts.Local.EMPTY_RESPONSE -> R.string.api_err_empty_response
            ApiErrorTexts.Local.CANCELLED -> R.string.api_err_cancelled
            ApiErrorTexts.Local.OFFLINE -> R.string.api_err_offline
            ApiErrorTexts.Local.PRIVACY_BLOCKED -> R.string.api_err_privacy_blocked
            ApiErrorTexts.Local.ON_DEVICE_DECLINED -> R.string.api_err_on_device_declined
            ApiErrorTexts.Local.ON_DEVICE_UNAVAILABLE -> R.string.api_err_on_device_unavailable
            ApiErrorTexts.Local.EMPTY_REQUEST -> R.string.api_err_empty_request
            ApiErrorTexts.Local.LOCAL_CALM_REPLY -> R.string.api_err_local_calm_reply
            ApiErrorTexts.Local.LOCAL_NOT_UNDERSTOOD -> R.string.api_err_local_not_understood
            ApiErrorTexts.Local.HEARD_ONLY_A_SCRAP -> R.string.api_err_heard_only_a_scrap
            ApiErrorTexts.Local.LOCAL_FACTS_NEED_CLOUD -> R.string.api_err_local_facts_need_cloud
            ApiErrorTexts.Local.CLOUD_SILENT_LOCAL_ANSWER -> R.string.api_err_cloud_silent_local_answer
            ApiErrorTexts.Local.CLOUD_NEEDED_FILE -> R.string.api_err_cloud_needed_file
            ApiErrorTexts.Local.CLOUD_NEEDED_ACTION -> R.string.api_err_cloud_needed_action
            ApiErrorTexts.Local.CLOUD_NEEDED_FACTS -> R.string.api_err_cloud_needed_facts
        }
    )
}
