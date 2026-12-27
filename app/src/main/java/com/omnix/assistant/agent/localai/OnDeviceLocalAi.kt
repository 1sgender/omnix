package com.omnix.assistant.agent.localai

import android.util.Log
import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.core.dispatcher.CoroutineDispatchers
import com.omnix.assistant.data.remote.ApiErrorTexts
import com.omnix.assistant.voice.tts.SentenceBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Локальный AI поверх [LocalModelManager] / [LocalModelRuntime].
 *
 * Ответственность класса — РЕШИТЬ, берётся ли локальная модель за запрос,
 * и корректно классифицировать исход. Сам инференс делегируется runtime.
 *
 * Гарантии:
 *  - inference никогда не идёт на Main Thread (используется существующий
 *    [CoroutineDispatchers]);
 *  - `requiresWeb` локально не выполняется (пункт 12 ТЗ);
 *  - device-команды локально не выполняются (пункт 11 ТЗ);
 *  - отмена корутины пробрасывается наружу, а не превращается в Error
 *    (пункт 18 ТЗ);
 *  - текст приватного запроса не логируется (пункт 20 ТЗ).
 */
@Singleton
class OnDeviceLocalAi @Inject constructor(
    private val modelManager: LocalModelManager,
    private val promptBuilder: LocalPromptBuilder,
    private val dispatchers: CoroutineDispatchers,
    private val texts: ApiErrorTexts = ApiErrorTexts.Russian
) : LocalAi {

    private companion object {
        const val TAG = "LocalAI"

        /**
         * Очень длинный запрос локальной 1B-модели не по силам: контекст 2048
         * токенов, а качество на длинных входах резко падает. Отдаём в облако.
         */
        const val MAX_LOCAL_INPUT_CHARS = 1200

        /** Исправление опечаток — только для коротких команд. */
        const val MAX_REPAIR_CHARS = 120
        val REPAIR_CONFIG = GenerationConfig(maxTokens = 48, temperature = 0f, topK = 1)
        const val REPAIR_PROMPT =
            "Исправь опечатки в команде голосовому ассистенту. Верни только исправленную фразу, " +
                "без пояснений и кавычек. Не меняй имена, числа, время и смысл. " +
                "Если ошибок нет — верни фразу как есть."
        val REPAIR_EXAMPLES = listOf(
            "вклучи музику" to "включи музыку",
            "поствь будилник на 7" to "поставь будильник на 7",
            "пзвони маме" to "позвони маме",
            "атключи фанарик" to "отключи фонарик",
            "сделай погромчи" to "сделай погромче"
        )
        const val MIN_COMPLEX_INPUT_CHARS = 100

        /** Явные задачи, для которых качество 1B-модели заведомо недостаточно. */
        val COMPLEXITY_MARKERS = listOf(
            "проанализ", "подробн", "бизнес-план", "напиши код", "документац",
            "сравни преимущества", "инвестиционн", "финансов", "учебный план", "стратегию выхода",
            "логические ошибки"
        )
    }

    /**
     * Модель на телефоне исправляет опечатки в короткой команде (17.12): офлайн облака нет,
     * а быстрые правила узнают только точные слова. Модель не загружена — null, без ожидания.
     */
    override suspend fun repairSpelling(text: String): String? {
        if (text.isBlank() || text.length > MAX_REPAIR_CHARS) return null
        val runtime = try {
            modelManager.runtimeOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "spelling repair: model unavailable (${e.javaClass.simpleName})")
            null
        } ?: return null
        val prompt = buildString {
            append("<|im_start|>system\n").append(REPAIR_PROMPT).append("<|im_end|>\n")
            for ((typed, fixed) in REPAIR_EXAMPLES) {
                append("<|im_start|>user\n").append(typed).append("<|im_end|>\n")
                append("<|im_start|>assistant\n").append(fixed).append("<|im_end|>\n")
            }
            append("<|im_start|>user\n").append(text.trim()).append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
        return try {
            val generated = withContext(dispatchers.default) { runtime.generate(prompt = prompt, config = REPAIR_CONFIG) }
            ModelTextCleaner.clean(generated.text).lineSequence().firstOrNull { it.isNotBlank() }
                ?.trim()?.trim('"', '«', '»')?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "spelling repair failed: ${e.javaClass.simpleName}")
            null
        }
    }

    override suspend fun getReady() {
        try {
            modelManager.runtimeOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Причину человек узнает, когда задаст вопрос.
            Log.w(TAG, "model not ready ahead of the question: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun execute(request: ExecutionRequest): LocalAiResult {
        // ---------------------------------------------------------- guard: web
        // Локальная модель офлайн и не знает актуальных данных.
        if (request.requiresWeb) {
            Log.d(TAG, "unsupported: requiresWeb=true — актуальные данные локально недоступны")
            return LocalAiResult.Unsupported("Local model has no web access")
        }

        // ------------------------------------------------------- guard: image
        // Локальная модель картинок не видит: ответить по фото может только облако.
        if (com.omnix.assistant.domain.files.ChatImageCodec.hasImage(request.text)) {
            Log.d(TAG, "unsupported: к сообщению приложено фото")
            return LocalAiResult.Unsupported("Local model cannot read images")
        }
        // Файл — тоже: по презентации модель отвечала «Привет, Slide!» (скриншот владельца 22.12).
        if (com.omnix.assistant.domain.files.ChatAttachmentCodec.hasFile(request.text)) {
            Log.d(TAG, "unsupported: к сообщению приложен файл")
            return LocalAiResult.Unsupported("Local model cannot read files")
        }

        // ------------------------------------------------------- guard: device
        // Страховка второго уровня: device-команды сюда доходить не должны —
        // их забирает FastCommandRouter → DEVICE_TOOL. Если запрос всё же
        // помечен как управление устройством, локальная модель за него
        // НЕ берётся, чтобы не сгенерировать "готово, открыл Telegram".
        if (request.requiresDeviceControl) {
            Log.d(TAG, "unsupported: requiresDeviceControl=true — это работа ToolExecutor")
            return LocalAiResult.Unsupported("Local model does not execute device commands")
        }

        if (request.text.isBlank()) {
            return LocalAiResult.Unsupported("Empty request")
        }

        // ------------------------------------------------------- guard: rude
        // На мат 0.5B-модель отвечает невпопад («Иди нахуй я ебал твою команду» →
        // «Мне создала команда OMNIX», скриншот владельца 14.12). Модель не запускаем:
        // «только телефон» — спокойная фраза сразу, иначе отвечает облако.
        if (LocalReplyGuard.containsProfanity(request.text)) {
            Log.d(TAG, "rude request: local model skipped")
            if (!request.localOnly) return LocalAiResult.Unsupported("Rude request: cloud answers")
            val reply = texts.local(ApiErrorTexts.Local.LOCAL_CALM_REPLY)
            request.onSentence?.invoke(reply)
            return LocalAiResult.Success(text = reply, metrics = InferenceMetrics())
        }

        // «Авто» с сетью и не приватный запрос: разговор отвечает облако — 0.5B
        // на телефоне отвечала бессвязно (скриншот владельца 2026-10-21).
        if (request.preferCloud) {
            Log.d(TAG, "unsupported: cloud preferred for conversation (auto, online, not private)")
            return LocalAiResult.Unsupported("Cloud model preferred while online")
        }

        // Факты мира (названия, имена, даты) маленькая модель выдумывает. С облаком — пусть
        // ответит облако; «только на телефоне» — честно, что угадывать не будем.
        if (LocalReplyGuard.isFactQuestion(request.text)) {
            Log.d(TAG, "fact question: local model skipped")
            if (!request.localOnly) return LocalAiResult.Unsupported("Fact question: cloud answers")
            val reply = texts.local(ApiErrorTexts.Local.LOCAL_FACTS_NEED_CLOUD)
            request.onSentence?.invoke(reply)
            return LocalAiResult.Success(text = reply, metrics = InferenceMetrics())
        }

        // Просьбу что-то сделать модель на телефоне выполнить не может, а отвечает так, будто поговорили.
        if (LocalReplyGuard.isActionRequest(request.text)) {
            Log.d(TAG, "unsupported: просьба о действии, а не разговор")
            return LocalAiResult.Unsupported("Action request: local model only talks")
        }

        if (request.text.length > MAX_LOCAL_INPUT_CHARS) {
            Log.d(TAG, "unsupported: слишком длинный вход (${request.text.length} символов)")
            return LocalAiResult.Unsupported("Request too long for local model")
        }

        // 1B-модель подходит для коротких общих вопросов, но не для длинного
        // юридического/финансового анализа, кода и подробной документации.
        // PRIVATE/SENSITIVE оставляем локально: качество не важнее приватности.
        // Пользователь, выбравший «только на телефоне», отказался от облака сам —
        // для него этот гейт качества не действует.
        val normalized = request.text.lowercase()
        if (!request.localOnly &&
            request.effectivePrivacyLevel == com.omnix.assistant.agent.decision.PrivacyLevel.NORMAL &&
            request.text.length >= MIN_COMPLEX_INPUT_CHARS &&
            COMPLEXITY_MARKERS.any(normalized::contains)
        ) {
            Log.d(TAG, "unsupported: сложная задача требует cloud-quality model")
            return LocalAiResult.Unsupported("Request complexity exceeds local model quality target")
        }

        // ------------------------------------------------------ model lifecycle
        val runtime = try {
            modelManager.runtimeOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "model initialization failed", e)
            // Решение владельца 2026-09-21: провал инициализации — не приговор
            // запросу: уходим в облако, причина доедет до пользователя.
            return LocalAiResult.FailedToFallback(
                "Model failed to initialize: ${throwableSummary(e)}"
            )
        }

        if (runtime == null) {
            // Модель не готова — это ОЖИДАЕМЫЕ состояния (файл ~521 МБ
            // не входит в APK, а скачивается сам), поэтому Unsupported,
            // а не Error: движок спокойно уйдёт в Cloud AI.
            return when (val state = modelManager.state) {
                is LocalModelState.NotInstalled -> {
                    Log.i(TAG, "unsupported: модель не установлена (${state.expectedPath})")
                    LocalAiResult.Unsupported("Local model is not installed on this device")
                }

                is LocalModelState.Downloading -> {
                    Log.i(TAG, "unsupported: модель скачивается (${state.progressPercent}%)")
                    LocalAiResult.Unsupported(
                        "Local model is downloading (${state.progressPercent}%)"
                    )
                }

                is LocalModelState.DownloadFailed -> {
                    Log.i(TAG, "unsupported: загрузка модели не удалась (${state.reason})")
                    LocalAiResult.Unsupported("Local model download failed: ${state.reason}")
                }

                is LocalModelState.InsufficientMemory -> {
                    // Ожидаемое состояние слабого устройства, а не сбой:
                    // уходим в Cloud AI, как при NotInstalled.
                    Log.i(TAG, "unsupported: мало RAM (нужно ~${state.requiredMb} МБ) — Cloud AI")
                    LocalAiResult.Unsupported(
                        "Insufficient RAM for local model (${state.requiredMb} MB required)"
                    )
                }

                is LocalModelState.Failed -> {
                    // Решение владельца 2026-09-21: провал инициализации — не
                    // приговор запросу: облако + сообщение про офлайн-версию.
                    Log.w(TAG, "fallback: инициализация модели провалена (${state.reason})")
                    LocalAiResult.FailedToFallback(state.reason)
                }

                else -> {
                    Log.w(TAG, "error: runtime недоступен, состояние=$state")
                    LocalAiResult.Error("Local model is unavailable")
                }
            }
        }

        // ------------------------------------------------------------ inference
        val config = GenerationConfig.forRequest(request)
        val prompt = promptBuilder.build(request)

        Log.d(
            TAG,
            "inference started | runtime=${runtime.runtimeId} | source=${request.source} | " +
                "privacy=${request.effectivePrivacyLevel} | maxTokens=${config.maxTokens}"
        )

        // Что уже ушло в голос (стриминг): если позже ответ окажется негодным, показываем ровно это.
        val spoken = mutableListOf<String>()
        return try {
            // Инференс — на Default (CPU-bound), не на Main.
            val generation = withContext(dispatchers.default) {
                val sentenceCb = request.onSentence
                if (sentenceCb == null) {
                    runtime.generate(prompt = prompt, config = config)
                } else {
                    // §13 ТЗ: TTS-стриминг — предложения уходят в голос
                    // по мере генерации, не дожидаясь полного ответа.
                    // Рантайм шлёт дельты в onToken (см. MediaPipeLlmRuntime),
                    // отмена корутины останавливает генерацию там же.
                    // Повтор реплики или мат не озвучиваем — фраза отбрасывается до TTS.
                    val buffer = SentenceBuffer(onSentence = { raw ->
                        val sentence = ModelTextCleaner.clean(raw).trim()
                        if (sentence.isNotEmpty() && LocalReplyGuard.check(request.text, sentence) == LocalReplyGuard.Verdict.OK) {
                            spoken += sentence
                            sentenceCb(sentence)
                        }
                    })
                    val gen = try {
                        runtime.generate(
                            prompt = prompt,
                            config = config,
                            onToken = buffer::push
                        )
                    } catch (ce: CancellationException) {
                        // Barge-in: недосказанное не договаривать.
                        buffer.reset()
                        throw ce
                    }
                    // Хвост без точки тоже озвучить (только при успехе).
                    buffer.flush()
                    gen
                }
            }

            val text = ModelTextCleaner.clean(generation.text).trim()
            if (text.isEmpty()) {
                Log.w(TAG, "inference completed, но ответ пуст")
                return LocalAiResult.Error("Local model returned an empty response")
            }

            Log.d(TAG, "inference completed | ${generation.metrics.toLogString()}")
            when (val verdict = LocalReplyGuard.check(request.text, text)) {
                LocalReplyGuard.Verdict.OK -> LocalAiResult.Success(text = text, metrics = generation.metrics)
                else -> unusableReply(request, verdict, spoken, generation.metrics)
            }
        } catch (e: CancellationException) {
            // Отмена — не ошибка: пробрасываем, чтобы корутина свернулась штатно.
            Log.d(TAG, "inference cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "inference failed | type=${e.javaClass.simpleName}")
            LocalAiResult.Error("Local inference failed")
        }
    }

    /**
     * Офлайн-модель повторила реплику или ответила грубо (скриншот владельца 14.12).
     *  - часть ответа уже прозвучала — оставляем ровно её, без негодного хвоста;
     *  - облако разрешено — отдаём запрос ему, оно отвечает нормально;
     *  - «только на телефоне» — спокойная фраза вместо ответа модели.
     */
    private fun unusableReply(
        request: ExecutionRequest,
        verdict: LocalReplyGuard.Verdict,
        spoken: List<String>,
        metrics: InferenceMetrics
    ): LocalAiResult {
        Log.w(TAG, "local reply rejected | verdict=$verdict | spoken=${spoken.size}")
        if (spoken.isNotEmpty()) return LocalAiResult.Success(text = spoken.joinToString(" "), metrics = metrics)
        if (!request.localOnly) return LocalAiResult.Unsupported("Local reply rejected: $verdict")
        val rude = verdict == LocalReplyGuard.Verdict.PROFANITY || LocalReplyGuard.containsProfanity(request.text)
        val reply = texts.local(
            if (rude) ApiErrorTexts.Local.LOCAL_CALM_REPLY else ApiErrorTexts.Local.LOCAL_NOT_UNDERSTOOD
        )
        request.onSentence?.invoke(reply)
        return LocalAiResult.Success(text = reply, metrics = metrics)
    }
}
