package com.omnix.assistant.agent.memory.v2

/**
 * OMNIX Memory 2.0 — структурированный факт о пользователе.
 *
 * Факт — тройка «субъект — предикат — объект» с временем и происхождением:
 * «user — lives_in — Мары», «project:freelancetm — abandoned — TON».
 * Старые факты не удаляются при обновлении: они получают статус
 * [FactStatus.HISTORICAL] или [FactStatus.SUPERSEDED] и срок [validUntil].
 */
data class MemoryFact(
    val id: Long = 0L,
    /** Чей факт: [Subjects.USER], «person:mother», «project:freelancetm». */
    val subject: String,
    /** Что утверждается: ключ из [Predicates]. */
    val predicate: String,
    /** Значение: «Мары», «Айна», «TON». */
    val obj: String,
    /** Человеческая фраза для показа и для модели: «Живёт в Мары». */
    val text: String,
    val category: FactCategory,
    val confidence: Float,
    val importance: Float,
    val source: FactSource,
    /** ru, tk, en — на каком языке сказано. */
    val language: String,
    val sensitivity: Sensitivity,
    val status: FactStatus = FactStatus.ACTIVE,
    /** Когда OMNIX узнал. */
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    /** Когда это стало верным (время события), если известно. Не выдумывается. */
    val validFrom: Long? = null,
    /** Когда перестало быть верным. */
    val validUntil: Long? = null,
    /** id записи старой памяти (таблица memories), из которой перенесён факт. */
    val legacyId: Long? = null,
    val accessCount: Int = 0,
    val lastAccessedAt: Long = 0L
) {
    val isActive: Boolean get() = status == FactStatus.ACTIVE

    /** Без значения: для логов (текст факта в лог не пишется). */
    override fun toString(): String = "MemoryFact(id=$id, $predicate, status=$status)"
}

enum class FactStatus { ACTIVE, HISTORICAL, DISPUTED, SUPERSEDED, DELETED }

/**
 * Чувствительность: PUBLIC и PERSONAL могут попасть в облачную модель, если
 * нужны для ответа; SENSITIVE (здоровье, деньги, документы, пароли) — только
 * на телефоне.
 */
enum class Sensitivity { PUBLIC, PERSONAL, SENSITIVE }

enum class FactCategory {
    IDENTITY, LOCATION, FAMILY, PEOPLE, WORK, PROJECT, DECISION, PREFERENCE,
    HABIT, ROUTINE, GOAL, EVENT, HEALTH, POSSESSION, INSTRUCTION, NOTE
}

enum class FactSource {
    /** Пользователь сказал в разговоре. */
    USER_STATEMENT,
    /** «Запомни …» или запись на экране «Память». */
    USER_EXPLICIT,
    /** Обратная связь: «я же говорил…», «больше не предлагай…». */
    FEEDBACK,
    /** Перенесено из памяти до 2.0. */
    LEGACY,
    /** Извлечено локальной моделью (неоднозначная фраза). */
    LOCAL_LLM,
    /** Восстановлено из резервной копии. */
    BACKUP,
    /** Инструмент агента (memory.remember). */
    TOOL
}

enum class RelationType {
    BELONGS_TO, RELATED_TO, REPLACES, CAUSED_BY, DEPENDS_ON, ASSOCIATED_WITH, CONTRADICTS, CREATED_FROM
}

/** Связь «from → to»: «решение BELONGS_TO проект», «Мары REPLACES Ашхабад». */
data class MemoryRelation(
    val id: Long = 0L,
    val fromId: Long,
    val toId: Long,
    val type: RelationType,
    val createdAt: Long
)

object Subjects {
    const val USER = "user"

    fun person(role: String): String = "person:${role.lowercase()}"
    fun project(name: String): String = "project:${MemoryText.key(name)}"

    fun isProject(subject: String): Boolean = subject.startsWith("project:")
    fun isPerson(subject: String): Boolean = subject.startsWith("person:")
}

/** Сколько значений у предиката одновременно: город — одно, увлечений — много. */
enum class Cardinality { SINGLE, MULTI }

/**
 * Описание предиката: категория, чувствительность и важность по умолчанию,
 * противоположный предикат (likes ↔ dislikes).
 */
data class PredicateSpec(
    val key: String,
    val category: FactCategory,
    val cardinality: Cardinality,
    val sensitivity: Sensitivity,
    val importance: Float,
    val opposite: String? = null
)

object Predicates {
    const val NAME = "name"
    const val LIVES_IN = "lives_in"
    const val FROM = "from"
    const val WORKS_AS = "works_as"
    const val WORKS_AT = "works_at"
    const val STUDIES_AT = "studies_at"
    const val LIKES = "likes"
    const val DISLIKES = "dislikes"
    const val WAKE_TIME = "wake_time"
    const val SLEEP_TIME = "sleep_time"
    const val STRUGGLES_WITH = "struggles_with"
    const val HABIT = "habit"
    const val GOAL = "goal"
    const val OWNS = "owns"
    const val WANTS = "wants"
    const val HEALTH = "health"
    const val USES = "uses"
    const val ABANDONED = "abandoned"
    const val DECISION = "decision"
    const val IS_A = "is_a"
    const val EVENT = "event"
    const val INSTRUCTION = "instruction"
    const val NOTE = "note"
    const val BIRTHDAY = "birthday"
    const val SCENARIO = "scenario"
    /** Реакция на ответ OMNIX («мне не понравился этот план»): не правило, а сигнал. */
    const val FEEDBACK = "feedback"

    private val specs: Map<String, PredicateSpec> = listOf(
        PredicateSpec(NAME, FactCategory.IDENTITY, Cardinality.SINGLE, Sensitivity.PERSONAL, 1.0f),
        PredicateSpec(LIVES_IN, FactCategory.LOCATION, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.9f),
        PredicateSpec(FROM, FactCategory.LOCATION, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.7f),
        PredicateSpec(WORKS_AS, FactCategory.WORK, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.85f),
        PredicateSpec(WORKS_AT, FactCategory.WORK, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.85f),
        PredicateSpec(STUDIES_AT, FactCategory.WORK, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.8f),
        PredicateSpec(LIKES, FactCategory.PREFERENCE, Cardinality.MULTI, Sensitivity.PERSONAL, 0.7f, opposite = DISLIKES),
        PredicateSpec(DISLIKES, FactCategory.PREFERENCE, Cardinality.MULTI, Sensitivity.PERSONAL, 0.7f, opposite = LIKES),
        PredicateSpec(WAKE_TIME, FactCategory.ROUTINE, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.8f),
        PredicateSpec(SLEEP_TIME, FactCategory.ROUTINE, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.8f),
        PredicateSpec(STRUGGLES_WITH, FactCategory.HABIT, Cardinality.MULTI, Sensitivity.PERSONAL, 0.75f),
        PredicateSpec(HABIT, FactCategory.HABIT, Cardinality.MULTI, Sensitivity.PERSONAL, 0.7f),
        PredicateSpec(GOAL, FactCategory.GOAL, Cardinality.MULTI, Sensitivity.PERSONAL, 0.8f),
        PredicateSpec(OWNS, FactCategory.POSSESSION, Cardinality.MULTI, Sensitivity.PERSONAL, 0.6f),
        PredicateSpec(WANTS, FactCategory.GOAL, Cardinality.MULTI, Sensitivity.PERSONAL, 0.6f),
        PredicateSpec(HEALTH, FactCategory.HEALTH, Cardinality.MULTI, Sensitivity.SENSITIVE, 0.85f),
        PredicateSpec(USES, FactCategory.PROJECT, Cardinality.MULTI, Sensitivity.PUBLIC, 0.75f, opposite = ABANDONED),
        PredicateSpec(ABANDONED, FactCategory.DECISION, Cardinality.MULTI, Sensitivity.PUBLIC, 0.8f, opposite = USES),
        PredicateSpec(DECISION, FactCategory.DECISION, Cardinality.MULTI, Sensitivity.PUBLIC, 0.8f),
        PredicateSpec(IS_A, FactCategory.PROJECT, Cardinality.SINGLE, Sensitivity.PUBLIC, 0.6f),
        PredicateSpec(EVENT, FactCategory.EVENT, Cardinality.MULTI, Sensitivity.PERSONAL, 0.6f),
        PredicateSpec(INSTRUCTION, FactCategory.INSTRUCTION, Cardinality.MULTI, Sensitivity.PERSONAL, 0.95f),
        PredicateSpec(NOTE, FactCategory.NOTE, Cardinality.MULTI, Sensitivity.PERSONAL, 0.6f),
        PredicateSpec(BIRTHDAY, FactCategory.IDENTITY, Cardinality.SINGLE, Sensitivity.PERSONAL, 0.85f),
        PredicateSpec(SCENARIO, FactCategory.HABIT, Cardinality.MULTI, Sensitivity.PUBLIC, 0.9f),
        PredicateSpec(FEEDBACK, FactCategory.EVENT, Cardinality.MULTI, Sensitivity.PERSONAL, 0.3f)
    ).associateBy { it.key }

    fun spec(key: String): PredicateSpec =
        specs[key] ?: PredicateSpec(key, FactCategory.NOTE, Cardinality.MULTI, Sensitivity.PERSONAL, 0.6f)

    val all: Collection<PredicateSpec> get() = specs.values
}
