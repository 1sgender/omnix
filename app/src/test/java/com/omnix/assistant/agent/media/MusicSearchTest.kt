package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.decision.PrivacyClassifier
import com.omnix.assistant.agent.decision.PrivacyContent
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.fast.FastRouteResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSearchTest {

    private val router = FastCommandRouter()

    private fun routed(phrase: String): Pair<String?, String?> {
        val result = router.route(phrase)
        val handled = result as? FastRouteResult.HandledLocally ?: return null to null
        return handled.toolCall?.toolId to handled.toolCall?.arguments?.get("query")?.jsonPrimitive?.content
    }

    // ------------------------------------------------------- маршрутизация

    @Test
    fun `russian song phrases go to media play_search and not to web search`() {
        assertEquals("media.play_search" to "глаза не врут", routed("Найди песню глаза не врут"))
        assertEquals("media.play_search" to "глаза не врут", routed("включи песню Глаза не врут"))
        assertEquals("media.play_search" to "глаза не врут", routed("поставь песню глаза не врут пожалуйста"))
        assertEquals("media.play_search" to "ляпис трубецкой", routed("включи музыку ляпис трубецкой"))
        assertEquals("media.play_search" to "кино группа крови", routed("Джарвис, найди трек кино группа крови"))
        assertEquals("media.play_search" to "земфира", routed("хочу послушать песню земфира"))
    }

    @Test
    fun `bare include and put phrases are treated as a song when nothing else matches`() {
        assertEquals("media.play_search" to "моргенштерн", routed("включи моргенштерн"))
        assertEquals("media.play_search" to "глаза не врут", routed("поставь глаза не врут"))
    }

    @Test
    fun `english and other languages reach the same tool`() {
        assertEquals("media.play_search" to "yesterday", routed("play song yesterday"))
        assertEquals("media.play_search" to "bohemian rhapsody", routed("find the song bohemian rhapsody"))
        assertEquals("media.play_search" to "tarkan", routed("play tarkan"))
        assertEquals("media.play_search" to "sezen aksu", routed("şarkı çal sezen aksu"))
        assertEquals("media.play_search" to "tarkan", routed("tarkan şarkısını aç"))
        assertEquals("media.play_search" to "ýaňy gelen", routed("aýdym tap ýaňy gelen"))
        assertEquals("media.play_search" to "ýaňy gelen", routed("ýaňy gelen aýdymyny goý"))
        assertEquals("media.play_search" to "димаш", routed("ән қос димаш"))
        assertEquals("media.play_search" to "shahzoda", routed("qo'shiq qo'y shahzoda"))
        assertEquals("media.play_search" to "shahzoda", routed("shahzoda qo'shig'ini qo'y"))
    }

    @Test
    fun `player and device commands are not stolen by song search`() {
        assertEquals("media.control", routed("включи музыку").first)
        assertEquals("media.control", routed("поставь на паузу").first)
        assertEquals("media.control", routed("следующий трек").first)
        assertEquals("media.control", routed("включи следующий трек").first)
        assertEquals("device.volume", routed("сделай музыку громче").first)
        assertEquals("device.flashlight", routed("включи фонарик").first)
        assertEquals("device.brightness", routed("поставь яркость 50 процентов").first)
        assertTrue(router.route("включи режим экономии заряда") is FastRouteResult.ForwardToLlm)
        assertTrue(router.route("включи ночной режим") is FastRouteResult.ForwardToLlm)
        assertTrue(router.route("поставь будильник на 7 утра") !is FastRouteResult.HandledLocally ||
            routed("поставь будильник на 7 утра").first != "media.play_search")
    }

    @Test
    fun `song search voice answer names Hinlen`() {
        val handled = router.route("найди песню глаза не врут") as FastRouteResult.HandledLocally
        assertEquals("Ищу «глаза не врут» в Hiňlen.", handled.immediateVoiceResponse)
    }

    @Test
    fun `parser ignores requests without a title`() {
        assertNull(MusicRequestParser.parseExplicit("найди песню"))
        assertNull(MusicRequestParser.parseExplicit("включи музыку громче"))
        assertNull(MusicRequestParser.parseExplicit("погода в ашхабаде"))
        assertNull(MusicRequestParser.parseBare("включи"))
    }

    // ------------------------------------------------------------ запрос

    @Test
    fun `top requests play the Hinlen chart`() {
        assertTrue(MusicSearchPlan.isTopRequest("топ"))
        assertTrue(MusicSearchPlan.isTopRequest("Топ Хинлен"))
        assertTrue(MusicSearchPlan.isTopRequest("top 100"))
        assertTrue(MusicSearchPlan.isTopRequest("meşhur aýdymlar"))
        assertTrue(!MusicSearchPlan.isTopRequest("топ гана"))
        assertTrue(!MusicSearchPlan.isTopRequest("jelil"))
    }

    @Test
    fun `query is trimmed and empty queries are dropped`() {
        assertEquals("barsam bolýamy", MusicSearchPlan.sanitize("  barsam   bolýamy "))
        assertNull(MusicSearchPlan.sanitize("   "))
    }

    // ------------------------------------------------------- стиль вместо названия

    private fun style(phrase: String): String? {
        val handled = router.route(phrase) as? FastRouteResult.HandledLocally ?: return null
        if (handled.toolCall?.toolId != "media.play_search") return null
        return handled.toolCall?.arguments?.get("style")?.jsonPrimitive?.content
    }

    @Test
    fun `style phrases play a style and are not searched as a title`() {
        assertEquals("ORIENTAL", style("включи восточную музыку"))
        assertEquals("ORIENTAL", style("Омни, поставь восточную музыку пожалуйста"))
        assertEquals("ORIENTAL", style("gündogar sazy goý"))
        assertEquals("CALM", style("включи что-нибудь спокойное"))
        assertEquals("CALM", style("поставь спокойную музыку"))
        assertEquals("WORKOUT", style("включи музыку для спорта"))
        assertEquals("SLEEP", style("включи музыку для сна"))
        assertEquals("SAD", style("включи грустные песни"))
        assertEquals("JAZZ", style("включи джаз"))
        assertEquals("ROCK", style("поставь рок"))
        assertEquals("CLASSICAL", style("включи классику"))
        assertEquals("JAZZ", style("play some jazz"))
        assertEquals("TURKMEN", style("включи туркменскую музыку"))
        assertEquals("CAUCASIAN", style("включи кавказскую музыку"))
    }

    @Test
    fun `style voice answer names the style, not a literal search`() {
        val handled = router.route("включи восточную музыку") as FastRouteResult.HandledLocally
        assertEquals("Включаю восточную музыку из Hiňlen.", handled.immediateVoiceResponse)
    }

    @Test
    fun `titles and commands are not mistaken for a style`() {
        assertNull(style("включи Arab Money"))
        assertEquals("media.play_search" to "arab money", routed("включи Arab Money"))
        assertEquals("media.play_search" to "ляпис трубецкой", routed("включи музыку ляпис трубецкой"))
        assertEquals("media.control", routed("включи музыку").first)
        assertEquals("device.volume", routed("сделай музыку громче").first)
        assertNull(MusicStyle.fromPhrase("грустно"))
        assertNull(MusicStyle.fromPhrase("включи режим сна"))
        assertNull(MusicStyle.fromPhrase("включи тихий режим"))
    }

    @Test
    fun `style passed by the planner as a query is recognised, a title equal to a style query is not`() {
        assertEquals(MusicStyle.ORIENTAL, MusicSearchPlan.styleOf("восточная музыка", null))
        assertEquals(MusicStyle.CALM, MusicSearchPlan.styleOf("спокойная", null))
        assertEquals(MusicStyle.WORKOUT, MusicSearchPlan.styleOf("x", "workout"))
        assertNull(MusicSearchPlan.styleOf("love", null))
        assertNull(MusicSearchPlan.styleOf("jelil", null))
    }

    @Test
    fun `style results are mixed from every query without duplicates`() {
        fun t(id: Long, title: String) =
            com.omnix.assistant.agent.media.hinlen.HlTrack(id, title, listOf("A"), null, "/uploads/track/$id/", null)
        val mixed = MusicSearchPlan.mixStyleResults(
            listOf(listOf(t(1, "One"), t(2, "Two")), listOf(t(2, "Two"), t(3, "Three")), listOf(t(4, "one"))),
            kotlin.random.Random(7)
        )
        assertEquals(setOf(1L, 2L, 3L), mixed.map { it.id }.toSet())
    }
}
