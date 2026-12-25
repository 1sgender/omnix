package com.omnix.assistant.agent.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppSearchTest {

    private fun check(phrase: String, app: String, query: String) =
        assertEquals(phrase, AppSearch.Request(app, query), AppSearch.parse(phrase))

    @Test
    fun `the app and the query are told apart in any order`() {
        check("открой ютуб и найди смешных котов", "youtube", "смешных котов")
        check("открой youtube и найди ufc", "youtube", "ufc")
        check("запусти ютюб, найди мне рецепт плова", "youtube", "рецепт плова")
        check("найди на ютубе смешных котов", "youtube", "смешных котов")
        check("найди смешных котов на ютубе", "youtube", "смешных котов")
        check("включи на ютубе туркменские песни", "youtube", "туркменские песни")
        check("открой хром и найди погоду в мары", "chrome", "погоду в мары")
        check("open youtube and search for funny cats", "youtube", "funny cats")
    }

    @Test
    fun `other phrases are left alone`() {
        listOf(
            "открой ютуб", "открой телеграм и найди маму", "найди рецепт плова", "включи музыку",
            "найди ключи на столе", "покажи мне погоду", "расскажи про ютуб", "найди фото юты на море"
        ).forEach { assertNull(it, AppSearch.parse(it)) }
    }

    @Test
    fun `the query survives the link`() {
        assertEquals(
            "https://www.youtube.com/results?search_query=%D0%BA%D0%BE%D1%82%D1%8B+%26+%D1%87%D0%B0%D0%B9",
            AppSearch.link("com.google.android.youtube", "коты & чай")
        )
        assertNull(AppSearch.link("org.telegram.messenger", "мама"))
    }
}
