package com.omnix.assistant.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.voice.wakeword.WakeWordConfig
import com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind
import com.omnix.assistant.voice.wakeword.phrase.WakePhrase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "omnix_settings")

/**
 * Порог срабатывания wake-word по умолчанию; должен совпадать с
 * [WakeWordConfig.threshold] (дефолт движка, если чтение настроек упало).
 * 0.5 откалиброван под omni_v0.2fp (training/OMNI_V0.2FP_REPORT.md); прежний
 * дефолт 0.35 подходил только модели omni_v0.1.
 */
internal const val DEFAULT_WAKE_WORD_THRESHOLD = 0.8f

/** Клампы порога: даже «максимальная чувствительность» не вырождается в
 * порог 0 (= срабатывает на каждый кадр), «минимальная» — в 1 (никогда). */
internal const val MIN_WAKE_WORD_THRESHOLD = 0.05f
internal const val MAX_WAKE_WORD_THRESHOLD = 0.95f

/**
 * Порог wake-word из настроек (слайдер «чувствительность» пишет сюда же).
 *
 * Миграция на модель omni_v0.2fp: порог хранится под НОВЫМ ключом
 * ([WAKEWORD_THRESHOLD_KEY_NAME]). Значения старых ключей (wakeword.threshold,
 * подобранный под omni_v0.1, чаще всего 0.35, и legacy wake_word_sensitivity)
 * намеренно не читаются: для новой модели они дают лишние ложные срабатывания,
 * и пользователь, никогда не трогавший слайдер, получает дефолт 0.5. Тот, кто
 * выставит порог заново, сохранит его уже под новым ключом.
 *
 * Чистая функция — тестируется в JVM-юнит-тесте без Context.
 */
internal fun resolveWakeWordThreshold(stored: Float?): Float =
    (stored ?: DEFAULT_WAKE_WORD_THRESHOLD).coerceIn(MIN_WAKE_WORD_THRESHOLD, MAX_WAKE_WORD_THRESHOLD)

/** Имя ключа порога. Версионировано: смена модели с другим масштабом скоров = новое имя. */
internal const val WAKEWORD_THRESHOLD_KEY_NAME = "wakeword.threshold.v02fp.default08"

/**
 * Near-miss захват (данные v0.2). Семантика (решение владельца 2026-09-26 —
 * старт сбора датасета v0.2: бету выпускать с записью ВКЛЮЧЁННОЙ):
 * - пользователь НИКОГДА не трогал переключатель (stored = null) →
 *   dev/staging (flavorAllowed = true) — включено по умолчанию, prod — выкл;
 * - явный выбор пользователя respected: выключивший остался выключен,
 *   включивший — включён;
 * - prod (flavorAllowed = false) — НИКОГДА не записывает, даже при
 *   устаревшем true в DataStore — защита в глубину.
 * Чистая функция — JVM-тест.
 */
internal fun resolveNearMissCapture(stored: Boolean?, flavorAllowed: Boolean): Boolean =
    flavorAllowed && (stored ?: flavorAllowed)

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private companion object {
        /** Имя по умолчанию до 2026-10-21 — обращение «Джарвиса», не имя. */
        const val LEGACY_DEFAULT_USER_NAME = "Сэр"
    }

    private object PreferencesKeys {
        val USER_NAME = stringPreferencesKey("user_name")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val SPEECH_PITCH = floatPreferencesKey("speech_pitch")
        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val HEADSET_ONLY_MODE = booleanPreferencesKey("headset_only_mode")
        // v2 (владелец 13.12): «Омни» пока срабатывает плохо — по умолчанию выключено,
        // вызов только кнопкой наушника. Новый ключ, чтобы прежнее «true» у всех
        // установленных копий не включало его обратно; включить можно в настройках голоса.
        val WAKEWORD_ENABLED = booleanPreferencesKey("wakeword.enabled.v2")
        val TRANSLATOR_TO_HEADPHONES = booleanPreferencesKey("translator.to_headphones")
        val CAPSULE_ENABLED = booleanPreferencesKey("capsule.enabled")
        val AI_MODEL_CHOICE = stringPreferencesKey("ai.model_choice")
        val WAKEWORD_THRESHOLD = floatPreferencesKey(WAKEWORD_THRESHOLD_KEY_NAME)
        val WAKEWORD_PATIENCE = intPreferencesKey("wakeword.patience_frames")
        val WAKEWORD_COOLDOWN_MS = longPreferencesKey("wakeword.cooldown_ms")
        val WAKEWORD_DEBUG = booleanPreferencesKey("wakeword.debug_logging")
        val WAKEWORD_NEAR_MISS_CAPTURE = booleanPreferencesKey("wakeword.near_miss_capture")
        /** Тест движков админом: фраза sherpa-onnx (по умолчанию) или прежняя модель «Omni». */
        // v4 (2026-11-28): умолчание — две ступени (модель «Омни» + проверка GigaAM). v3 (фраза после
        // ложных срабатываний 614) намеренно не читается, чтобы все перешли на две ступени.
        val WAKEWORD_ENGINE = stringPreferencesKey("wakeword.engine.v5")
        val WAKEWORD_PHRASE = stringPreferencesKey("wakeword.phrase")
        val LOCAL_MODEL_CONSENT = stringPreferencesKey("local_model_consent")
        val LOCAL_MODEL_DOWNLOAD_ID = longPreferencesKey("local_model_download_id")
        val LOCAL_MODEL_SPEC_ID = stringPreferencesKey("local_model_spec_id")
    }

    val userNameFlow: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            // «Сэр» — старое обращение «Джарвиса», записанное как имя по
            // умолчанию; теперь имени по умолчанию нет.
            preferences[PreferencesKeys.USER_NAME]?.takeUnless { it == LEGACY_DEFAULT_USER_NAME }.orEmpty()
        }

    val systemPromptFlow: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT] ?: AppConstants.DEFAULT_SYSTEM_PROMPT
        }

    val speechRateFlow: Flow<Float> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.SPEECH_RATE] ?: AppConstants.DEFAULT_SPEECH_RATE
        }

    val speechPitchFlow: Flow<Float> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.SPEECH_PITCH] ?: AppConstants.DEFAULT_SPEECH_PITCH
        }

    val selectedModelFlow: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.SELECTED_MODEL] ?: AppConstants.DEFAULT_MODEL
        }

    val isHeadsetOnlyModeFlow: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.HEADSET_ONLY_MODE] ?: false
        }

    /**
     * Чувствительность wake-word (0..1: выше = срабатывает легче).
     * Единый источник правды — ключ wakeword.threshold (его читает движок
     * при старте): sensitivity = 1 − threshold. Миграция старых значений —
     * в [resolveWakeWordThreshold].
     */
    val wakeWordSensitivityFlow: Flow<Float> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            1f - resolveWakeWordThreshold(preferences[PreferencesKeys.WAKEWORD_THRESHOLD])
        }

    suspend fun setUserName(name: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.USER_NAME] = name
        }
    }

    suspend fun setSystemPrompt(prompt: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SYSTEM_PROMPT] = prompt
        }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SPEECH_RATE] = rate
        }
    }

    suspend fun setSpeechPitch(pitch: Float) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SPEECH_PITCH] = pitch
        }
    }

    suspend fun setSelectedModel(model: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SELECTED_MODEL] = model
        }
    }

    suspend fun setHeadsetOnlyMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.HEADSET_ONLY_MODE] = enabled
        }
    }

    /** Пишет wakeword.threshold (инверсия чувствительности) — тот же ключ,
     * который читает движок. Кламп см. [MIN_WAKE_WORD_THRESHOLD]. */
    suspend fun setWakeWordSensitivity(sensitivity: Float) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_THRESHOLD] =
                (1f - sensitivity).coerceIn(MIN_WAKE_WORD_THRESHOLD, MAX_WAKE_WORD_THRESHOLD)
        }
    }

    /**
     * Neural wake-word конфиг (§11 ТЗ). Дефолты совпадают с [WakeWordConfig].
     * Порог — через [resolveWakeWordThreshold]: ключ [WAKEWORD_THRESHOLD_KEY_NAME],
     * при его отсутствии — дефолт под omni_v0.2fp.
     * nearMissCapture — dev/staging: включено ПО УМОЛЧАНИЮ (сбор датасета
     * v0.2, решение владельца 2026-09-26), явный off пользователя respected;
     * prod — всегда false ([resolveNearMissCapture]).
     */
    val wakeWordConfig: Flow<WakeWordConfig> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            WakeWordConfig(
                enabled = preferences[PreferencesKeys.WAKEWORD_ENABLED] ?: WAKE_WORD_DEFAULT_ON,
                threshold = resolveWakeWordThreshold(preferences[PreferencesKeys.WAKEWORD_THRESHOLD]),
                patienceFrames = preferences[PreferencesKeys.WAKEWORD_PATIENCE] ?: 2,
                cooldownMs = preferences[PreferencesKeys.WAKEWORD_COOLDOWN_MS] ?: 2000L,
                debugLogging = preferences[PreferencesKeys.WAKEWORD_DEBUG] ?: false,
                nearMissCapture = resolveNearMissCapture(
                    preferences[PreferencesKeys.WAKEWORD_NEAR_MISS_CAPTURE],
                    BuildConfig.NEAR_MISS_CAPTURE_ENABLED
                ),
                engine = WakeEngineKind.fromStorageKey(preferences[PreferencesKeys.WAKEWORD_ENGINE]),
                phrase = WakePhrase.fromStorageKey(preferences[PreferencesKeys.WAKEWORD_PHRASE]),
            )
        }

    /** Тест движков админом: чем и что слушать; действует со следующего запуска прослушивания. */
    suspend fun setWakeListening(engine: WakeEngineKind, phrase: WakePhrase) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_ENGINE] = engine.storageKey
            preferences[PreferencesKeys.WAKEWORD_PHRASE] = phrase.storageKey
        }
    }

    /**
     * Состояние near-miss переключателя для UI: явный выбор пользователя, а
     * при его отсутствии — flavor-дефолт (dev/staging: вкл — сбор v0.2,
     * prod: выкл; строка в prod всё равно не показывается — flavor-гейт
     * экрана).
     */
    val nearMissCaptureFlow: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.WAKEWORD_NEAR_MISS_CAPTURE]
                ?: BuildConfig.NEAR_MISS_CAPTURE_ENABLED
        }

    suspend fun setNearMissCapture(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_NEAR_MISS_CAPTURE] = enabled
        }
    }

    /**
     * Мастер-выключатель wake-word для UI (план пересборки фронта 2026-09-26,
     * блок «wake-word тумблер»). Дефолт true — как в WakeWordConfig движка.
     */
    val wakeWordEnabledFlow: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.WAKEWORD_ENABLED] ?: WAKE_WORD_DEFAULT_ON
        }

    /** Капсула поверх других приложений: что OMNIX слышит и делает. По умолчанию есть. */
    val capsuleEnabledFlow: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences -> preferences[PreferencesKeys.CAPSULE_ENABLED] ?: true }

    suspend fun setCapsuleEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.CAPSULE_ENABLED] = enabled
        }
    }

    /**
     * Куда звучит перевод (design v2, «Перевод в наушники»): true — в наушники,
     * false — вслух на телефоне. Общий для экрана «Наушники» и переводчика.
     */
    val translatorToHeadphonesFlow: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.TRANSLATOR_TO_HEADPHONES] ?: true
        }

    /**
     * Выбранная пользователем ИИ-модель (ключ [com.omnix.assistant.agent.decision.AiModelChoice]).
     * Пусто — выбор не делался, это «Авто».
     */
    val aiModelChoiceFlow: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences -> preferences[PreferencesKeys.AI_MODEL_CHOICE].orEmpty() }

    suspend fun setAiModelChoice(storageKey: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.AI_MODEL_CHOICE] = storageKey
        }
    }

    suspend fun setTranslatorToHeadphones(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.TRANSLATOR_TO_HEADPHONES] = enabled
        }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_ENABLED] = enabled
        }
    }

    suspend fun setWakeWordThreshold(threshold: Float) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_THRESHOLD] = threshold
        }
    }

    suspend fun setWakeWordPatience(frames: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_PATIENCE] = frames
        }
    }

    suspend fun setWakeWordCooldownMs(cooldownMs: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_COOLDOWN_MS] = cooldownMs
        }
    }

    suspend fun setWakeWordDebugLogging(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.WAKEWORD_DEBUG] = enabled
        }
    }

    /**
     * Одноразовое согласие на автозагрузку локальной модели (~521 МБ).
     * Значения — [com.omnix.assistant.agent.localai.downloader.ModelDownloadPolicy]:
     * unasked / any / wifi / later.
     */
    val localModelConsentFlow: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.LOCAL_MODEL_CONSENT] ?: "unasked"
        }

    suspend fun setLocalModelConsent(consent: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LOCAL_MODEL_CONSENT] = consent
        }
    }

    /**
     * Системный downloadId активной загрузки модели (-1 — нет).
     * Переживает перезапуск: DownloadManager помнит очередь.
     */
    val localModelDownloadIdFlow: Flow<Long> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            preferences[PreferencesKeys.LOCAL_MODEL_DOWNLOAD_ID] ?: -1L
        }

    /**
     * Модель на телефоне, для которой шли загрузка и файлы (modelId); null —
     * версия до выбора модели по памяти, тогда это была 0.5B.
     */
    val localModelSpecIdFlow: Flow<String?> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences -> preferences[PreferencesKeys.LOCAL_MODEL_SPEC_ID] }

    suspend fun setLocalModelSpecId(modelId: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LOCAL_MODEL_SPEC_ID] = modelId
        }
    }

    suspend fun setLocalModelDownloadId(downloadId: Long) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.LOCAL_MODEL_DOWNLOAD_ID] = downloadId
        }
    }

    suspend fun resetDefaults() {
        context.dataStore.edit { preferences ->
            preferences.remove(PreferencesKeys.USER_NAME)
            preferences[PreferencesKeys.SYSTEM_PROMPT] = AppConstants.DEFAULT_SYSTEM_PROMPT
            preferences[PreferencesKeys.SPEECH_RATE] = AppConstants.DEFAULT_SPEECH_RATE
            preferences[PreferencesKeys.SPEECH_PITCH] = AppConstants.DEFAULT_SPEECH_PITCH
            preferences[PreferencesKeys.SELECTED_MODEL] = AppConstants.DEFAULT_MODEL
            preferences[PreferencesKeys.HEADSET_ONLY_MODE] = false
            preferences[PreferencesKeys.WAKEWORD_ENABLED] = WAKE_WORD_DEFAULT_ON
            preferences[PreferencesKeys.TRANSLATOR_TO_HEADPHONES] = true
            preferences[PreferencesKeys.CAPSULE_ENABLED] = true
            preferences[PreferencesKeys.WAKEWORD_THRESHOLD] = DEFAULT_WAKE_WORD_THRESHOLD
            preferences[PreferencesKeys.WAKEWORD_PATIENCE] = 2
            preferences[PreferencesKeys.WAKEWORD_COOLDOWN_MS] = 2000L
            preferences[PreferencesKeys.WAKEWORD_DEBUG] = false
        }
    }
}

/** «Омни» по умолчанию выключен, пока распознавание фразы не станет надёжным (владелец 13.12). */
private const val WAKE_WORD_DEFAULT_ON = false
