package com.omnix.assistant.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ошибки облака озвучиваются пользователю, поэтому они есть на всех языках приложения,
 * а коды тарифа (PAYMENT_REQUIRED и др.) не выдают себя за ошибку связи (аудит 13.12).
 */
class ApiErrorTextsTest {

    @Test
    fun `plan codes are explained instead of looking like a network failure`() {
        for (code in listOf("PAYMENT_REQUIRED", "LICENSE_EXPIRED", "LICENSE_REVOKED")) {
            val text = ApiErrorTexts.Russian.forCode(code)
            assertFalse(code, text.contains("Не удалось связаться"))
        }
        assertTrue(ApiErrorTexts.Russian.forCode("PAYMENT_REQUIRED").contains("Тариф"))
        assertTrue(ApiErrorTexts.Russian.forCode("HTTP_502").contains("HTTP_502"))
    }

    @Test
    fun `every locale has the same error strings with the same placeholders`() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val files = res.listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!
            .map { File(it, "strings_api_errors.xml") }
            .filter { it.isFile }
        assertEquals("values + 5 languages", 6, files.size)
        val pattern = Regex("""<string name="([a-z_]+)">(.*?)</string>""")
        fun parse(f: File) = pattern.findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }
        val base = parse(files.first { it.parentFile.name == "values" })
        // Каждый случай Local должен иметь строку (имя ресурса = api_err_ + имя в нижнем регистре).
        for (kind in ApiErrorTexts.Local.values()) {
            assertTrue(kind.name, base.containsKey("api_err_" + kind.name.lowercase()))
        }
        val placeholder = Regex("""%\d\$s""")
        for (f in files) {
            val strings = parse(f)
            assertEquals(f.parentFile.name, base.keys, strings.keys)
            for ((key, value) in base) {
                assertEquals(
                    "${f.parentFile.name}/$key",
                    placeholder.findAll(value).map { it.value }.toList(),
                    placeholder.findAll(strings.getValue(key)).map { it.value }.toList()
                )
            }
        }
    }
}
