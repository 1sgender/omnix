package com.omnix.assistant.core.clip

import com.omnix.assistant.core.license.ClipBindingState
import com.omnix.assistant.core.license.ClipPairInfo
import java.util.Locale

/**
 * Чистое решение «можно ли облачный ИИ» по привязанным парам OMNIX Clip.
 *
 * Источник истины — сервер: список своих пар и флаг обязательности приходят в
 * validate-ответе ([ClipBindingState]); телефон лишь сверяет адрес реально
 * подключённых наушников с этим списком. Офлайн-функции этим не гейтятся.
 *
 * ВРЕМЕННО: пара опознаётся по BT-адресу (подделывается на root-телефоне);
 * прошивка с ключом (challenge-response, ClipAttestationManager) заменит
 * сравнение адреса проверкой подписи.
 */
object ClipPairGate {
    private val HEX = Regex("[0-9A-F]{12}")
    private val PLACEHOLDERS = setOf("000000000000", "020000000000", "FFFFFFFFFFFF")

    /** `aa-bb-…`/`aabb…` → `AA:BB:CC:DD:EE:FF`; null — не адрес или заглушка Android. */
    fun normalize(raw: String?): String? {
        val compact = raw?.trim()?.uppercase(Locale.ROOT)
            ?.filterNot { it == ':' || it == '-' || it == '.' || it.isWhitespace() }
            ?: return null
        if (!HEX.matches(compact) || compact in PLACEHOLDERS) return null
        return compact.chunked(2).joinToString(":")
    }

    /** Своя пара среди подключённых сейчас устройств (null — ни одной). */
    fun connectedOwnPair(binding: ClipBindingState, connectedAddresses: Collection<String>): ClipPairInfo? {
        val connected = connectedAddresses.mapNotNull(::normalize).toSet()
        if (connected.isEmpty()) return null
        return binding.pairs.firstOrNull { normalize(it.btAddress) in connected }
    }

    /**
     * Текстовый облачный чат (base_ai): сервер пару не требует, либо у
     * аккаунта есть хотя бы одна ACTIVE-пара (человек зарегистрирован
     * наушниками). Подключение наушников для чата не нужно.
     */
    fun isCloudChatUnlocked(binding: ClipBindingState): Boolean =
        !binding.pairRequired || binding.pairs.isNotEmpty()

    /**
     * Голос и остальное облачное (переводчик, инструменты из облака,
     * серверное распознавание): сервер пару не требует, либо подключена
     * ЛЮБАЯ из ACTIVE-пар аккаунта.
     */
    fun isCloudVoiceUnlocked(binding: ClipBindingState, connectedAddresses: Collection<String>): Boolean =
        !binding.pairRequired || connectedOwnPair(binding, connectedAddresses) != null

    /**
     * Приложение и голос — только с подключённой своей парой OMNIX (решение
     * владельца 14.12): без неё вместо приложения заглушка. Сервер пару не
     * требует (флаг выключен, старый сервер) — ничего не закрыто.
     */
    fun isAppUnlocked(binding: ClipBindingState, connectedAddresses: Collection<String>): Boolean =
        !binding.pairRequired || connectedOwnPair(binding, connectedAddresses) != null

    /**
     * Голосовой режим: те же условия, что у [isAppUnlocked]. Сервер пару не требует
     * (флаг выключен 19.12 по решению владельца) — голос работает и без наушников,
     * на микрофоне телефона. [anyHeadsetConnected] оставлен для вызывающего кода.
     */
    @Suppress("UNUSED_PARAMETER")
    fun isVoiceHeadsetReady(
        binding: ClipBindingState,
        connectedAddresses: Collection<String>,
        anyHeadsetConnected: Boolean
    ): Boolean =
        if (binding.pairRequired) connectedOwnPair(binding, connectedAddresses) != null else true
}
