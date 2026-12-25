# Memory: три уровня и retrieval перед LLM

> **С 16.12.2026 — OMNIX Memory 2.0.** Долгосрочная память: факты с историей,
> связи, гибридный поиск (e5-small + слова + понятия RU/TK/EN), шифрование
> AES-256-GCM с ключом из Android Keystore, переносимая копия. Описание ниже —
> прежняя архитектура (она остаётся запасным путём). Актуально:
> [аудит](memory2/OMNIX_MEMORY_2_AUDIT.md) ·
> [бенчмарк](memory2/OMNIX_MEMORY_2_BENCHMARK.md) ·
> [отчёт о реализации](memory2/OMNIX_MEMORY_2_IMPLEMENTATION_REPORT.md).

**Ревизия:** `main` · Принцип: **в LLM не отправляется всё** — перед моделью
стоит стадия retrieval: `Query → Memory retrieval → Relevant memories only →
AI`. Это уменьшает и latency (меньше токенов, меньше round-trip «модель
просит тул, чтобы вспомнить»), и стоимость (токены = деньги на cloud-полосе).

## Три уровня

```
Conversation Memory      последние N реплик диалога (окно 10, Room `messages`)
        ↓                → request.history → messages[] провайдера
Session Memory           WorkingMemory: слоты диалога (приложение/контакт/
        ↓                человек/место/тема), анафора, LRU-кэш TTL 30 мин
Long-term Memory         OmniMemoryManager: Room memories/facts/preferences,
                         hybrid retrieval (cosine + TF-IDF + importance +
                         recency + frequency), дедупликация, forget
```

| Уровень | Реализация | Как попадает в LLM | Ограничитель |
|---|---|---|---|
| Conversation | `MessageRepository.getRecentMessages(limit=10)` (SendPromptUseCase) | `ExecutionRequest.history` → `AIRepository` → `messages[]` | окно 10, не вся история |
| Session | `WorkingMemory` ( WorkingMemory.kt): `getWorkingContextSummary()`; вопрос уходит к ИИ дословно, `resolveContextualQuery` подставляет имя только в «напиши ему» сразу после звонка | сводка слотов внутри retrieval-блока | слоты, LRU-128, TTL 30 мин |
| Long-term | `OmniMemoryManager.recall()` | `buildPromptMemoryContext(query)` → `ExecutionRequest.memoryContext` | top-3, бюджет ~180 слов / ≤800 симв. |

## Retrieval-стадия (главный фикс)

`buildPromptMemoryContext()` существовал, но **не вызывался ни разу** в
продакшене — long-term память доходила до модели только если LLM сам решал
вызвать `RecallMemoryTool` (лишний round-trip: PLAN → tool → второй AI-вызов).
Теперь:

```
SendPromptUseCase:
  FollowUp.searchText(вопрос, история) ──► memoryManager.buildMemoryContexts(about)
                         │  top-3 по гибридному скору; пусто = пусто (не заглушка)
                         ▼
  ExecutionRequest.memoryContext (≤1600 символов: факты до 800 + цитаты прошлых разговоров)
                         │
        ┌────────────────┴─────────────────┐
        ▼ CLOUD                            ▼ LOCAL
RepositoryCloudAiExecutor:        OmniLocalPromptBuilder:
+блок к systemPrompt               +блок перед запросом
(токены = деньги → bounded)        (офлайн-модель знает факты:
                                   «как зовут дочь?» без сети)
```

Инструмент `RecallMemoryTool` остаётся для явных вопросов «что ты помнишь о…».

## Копия памяти (24.12.2026)

Решение владельца: копия делается сама, вместе с историей чата, и включена с самого начала.

- `agent/memory/copy/MemoryCopies` — вся логика; `MemoryCopyWorker` — раз в сутки около 03:00, первая
  копия через 10 минут после установки.
- Места: `Загрузки/OMNIX/omnix-memory-ДАТА.omnixmem` (MediaStore, без разрешений, переживает удаление
  приложения, хранятся две последние) и файл, который человек сам создал в Google Drive или другом облаке
  (Storage Access Framework, доступ только к этому файлу).
- Формат — прежний `OMNIXMEM` (`MemoryBackupCodec`, AES-256-GCM, PBKDF2 600 000). Схема 3 добавляет строки
  `M` (реплики чата) и `T` (скрытое в разговорах); без них пишется прежняя схема.
- Код из 16 знаков придумывает `CopyCode`; человек записывает его или ставит свой пароль. На сервер код и
  файл не уходят, в логи не пишутся.
- Возврат: сначала реплики (без повторов, номера меняются на новые), сразу за ними скрытое, потом факты и
  дневник. Пока скрытое не встало на место, `HiddenMemory.usable = false`: память в ответах не участвует.
- Стирание с разрешения админа (`PhoneDataEraser`) удаляет копии телефона и перезаписывает облако; без связи —
  при следующей попытке (`eraseDue`). Копии, сделанные до переустановки, Android приложению не показывает:
  стереть OMNIX может только ту, из которой память возвращали.
- Экран «Я → Копия памяти» и список скрытого в «Приватности» видны каждому; раздел «Память» — только админу.

## Приватность и бюджет

- `memoryContext` **включён в privacy-классификацию**
  (`withContextualClassification`): память выведена из реплик пользователя —
  приватный факт в памяти не уходит в облако под «безобидным» запросом
  (тест: «пароль от роутера» в памяти → isCloudRestricted).
- Клип: 800 символов ≈ 200 токенов — на фоне экономии от отсутствия
  full-history/full-memory выгрузки; локальная модель (контекст 2048) тоже
  выдерживает.
- Экранный контекст в память не пишется (ScreenContentPrivacy: плейсхолдер в
  истории) — retrieval его не поднимет.
- Server-side Cost Control продолжает работать поверх: history ≥ 4000 симв.
  → класс HARD.

## NOT MEASURED

Качество retrieval (p@3) на реальном корпусе пользователя и субъективная
достаточность top-3 — проверять на устройстве через историю запросов и
`VoiceLatencyMetrics` (сегмент AI).
