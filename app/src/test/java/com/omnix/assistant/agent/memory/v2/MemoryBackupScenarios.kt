package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.BenchCategory.BACKUP
import com.omnix.assistant.agent.memory.v2.Predicates as P
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Экспорт и импорт: перенос на «новый телефон», неверный пароль, порча и подмена файла. */
object MemoryBackupScenarios {

    /** В тестах — минимум итераций PBKDF2, чтобы прогон шёл секунды, а не минуты. */
    private const val ITER = 100_000
    private val PASSWORD = "correct horse battery".toCharArray()

    private suspend fun export(run: Scenario.Run, journal: String? = null): ByteArray {
        val payload = MemoryBackupService(run.memory.store) { run.now }.snapshot(journal, MemoryPreferences(), "multilingual-e5-small-int8")
        return ByteArrayOutputStream().also { MemoryBackupCodec.write(payload, PASSWORD, it, ITER) }.toByteArray()
    }

    private fun failsWith(bytes: ByteArray, kind: MemoryBackupException.Kind, password: CharArray = PASSWORD): Boolean = try {
        MemoryBackupCodec.read(ByteArrayInputStream(bytes), password)
        false
    } catch (e: MemoryBackupException) {
        e.kind == kind
    }

    fun register(b: ScenarioBook) = with(b) {
        scenario("BAK-01", BACKUP, "mix") {
            say("Меня зовут Аман"); say("Я живу в Ашхабаде"); say("Я переехал в Мары", daysLater = 30)
            say("Мой проект называется FreelanceTM"); say("В FreelanceTM мы используем TON"); say("Я решил отказаться от TON в FreelanceTM")
            say("Men palow halaýaryn"); say("I have diabetes")
            custom(CheckKind.BACKUP, "новый телефон получает те же факты, историю и связи") { run ->
                val file = export(run)
                val target = OmniMemory2(InMemoryMemoryStore(), nowMs = { run.now })
                val report = MemoryBackupService(target.store).restore(MemoryBackupCodec.read(ByteArrayInputStream(file), PASSWORD))
                val before = run.memory.store.count(MemoryStore.ALL_STATUSES)
                val after = target.store.count(MemoryStore.ALL_STATUSES)
                val beforeRel = run.memory.store.allRelations().size
                before == after && report.added == before && target.store.allRelations().size == beforeRel &&
                    target.store.find(null, P.LIVES_IN, MemoryStore.PAST).any { it.obj == "Ашхабад" } &&
                    Scenario.folded(target.contexts("Где я сейчас живу?").cloud).contains("мары") &&
                    target.store.find(null, P.HEALTH, MemoryStore.CURRENT).all { it.sensitivity == Sensitivity.SENSITIVE }
            }
        }
        scenario("BAK-02", BACKUP, "ru") {
            say("Меня зовут Аман")
            custom(CheckKind.BACKUP, "неверный пароль") { run -> failsWith(export(run), MemoryBackupException.Kind.WRONG_PASSWORD, "wrong password!".toCharArray()) }
        }
        scenario("BAK-03", BACKUP, "ru") {
            say("Меня зовут Аман")
            custom(CheckKind.BACKUP, "испорченный байт данных") { run ->
                val f = export(run); f[f.size - 5] = (f[f.size - 5].toInt() xor 1).toByte()
                failsWith(f, MemoryBackupException.Kind.WRONG_PASSWORD)
            }
            custom(CheckKind.BACKUP, "чужой файл") { _ -> failsWith("hello, not a backup at all".toByteArray(), MemoryBackupException.Kind.CORRUPTED) }
            custom(CheckKind.BACKUP, "обрезанный файл") { run -> val f = export(run); failsWith(f.copyOf(40), MemoryBackupException.Kind.CORRUPTED) }
        }
        scenario("BAK-04", BACKUP, "ru") {
            say("Меня зовут Аман"); say("Я живу в Мары")
            custom(CheckKind.BACKUP, "повторный импорт не дублирует") { run ->
                val payload = MemoryBackupCodec.read(ByteArrayInputStream(export(run)), PASSWORD)
                val report = MemoryBackupService(run.memory.store).restore(payload)
                report.added == 0 && report.skipped == payload.facts.size && run.memory.store.count(MemoryStore.ALL_STATUSES) == payload.facts.size
            }
        }
        scenario("BAK-05", BACKUP, "ru") {
            custom(CheckKind.BACKUP, "короткий пароль не принимается") { run ->
                try {
                    MemoryBackupCodec.write(MemoryBackupService(run.memory.store).snapshot(null, MemoryPreferences(), null), "123".toCharArray(), ByteArrayOutputStream(), ITER)
                    false
                } catch (e: MemoryBackupException) {
                    e.kind == MemoryBackupException.Kind.WEAK_PASSWORD
                }
            }
        }
        scenario("BAK-06", BACKUP, "ru") {
            say("Меня зовут Аман")
            custom(CheckKind.BACKUP, "файл из будущей версии") { run -> val f = export(run); f[9] = 99; failsWith(f, MemoryBackupException.Kind.UNSUPPORTED_VERSION) }
            custom(CheckKind.BACKUP, "подмена числа итераций в заголовке") { run ->
                val f = export(run); f[16] = (f[16].toInt() xor 1).toByte(); failsWith(f, MemoryBackupException.Kind.WRONG_PASSWORD)
            }
        }
        scenario("BAK-07", BACKUP, "mix") {
            remember("Заметка с\tтабуляцией и\nпереносом строки, «кавычками» и эмодзи 🙂")
            custom(CheckKind.BACKUP, "текст сохраняется побайтно") { run ->
                val payload = MemoryBackupCodec.read(ByteArrayInputStream(export(run)), PASSWORD)
                payload.facts.single().obj == run.memory.store.find(null, null, MemoryStore.ALL_STATUSES).single().obj
            }
        }
        scenario("BAK-08", BACKUP, "ru") {
            custom(CheckKind.BACKUP, "дневник переносится") { run ->
                val journal = "[{\"id\":1,\"at\":1797336000000,\"text\":\"Встретился с Ахмедом\"}]"
                MemoryBackupCodec.read(ByteArrayInputStream(export(run, journal)), PASSWORD).journal == journal
            }
        }
        scenario("BAK-09", BACKUP, "ru") {
            say("Я живу в Мары")
            custom(CheckKind.BACKUP, "в файле нет открытого текста") { run -> !String(export(run), Charsets.ISO_8859_1).contains("Мары") && !String(export(run), Charsets.UTF_8).contains("Мары") }
            custom(CheckKind.BACKUP, "два экспорта — разные соль и nonce") { run -> !export(run).contentEquals(export(run)) }
        }
        scenario("BAK-10", BACKUP, "ru") {
            say("Я живу в Мары"); say("Я живу в Мары", daysLater = 3)
            custom(CheckKind.BACKUP, "пустая память экспортируется и импортируется") { _ ->
                val empty = MemoryBackupService(InMemoryMemoryStore()).snapshot(null, MemoryPreferences(), null)
                val bytes = ByteArrayOutputStream().also { MemoryBackupCodec.write(empty, PASSWORD, it, ITER) }.toByteArray()
                MemoryBackupCodec.read(ByteArrayInputStream(bytes), PASSWORD).facts.isEmpty()
            }
        }
    }
}
