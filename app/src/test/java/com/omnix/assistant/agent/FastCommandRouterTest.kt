package com.omnix.assistant.agent

import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.fast.FastRouteResult
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for FastCommandRouter
 */
class FastCommandRouterTest {
    
    private lateinit var router: FastCommandRouter
    
    @Before
    fun setup() {
        router = FastCommandRouter()
    }
    
    // ===========================================
    // Flashlight Commands
    // ===========================================
    
    @Test
    fun `flashlight on command is handled locally`() {
        val result = router.route("включи фонарик")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.flashlight", handled.toolCall?.toolId)
    }
    
    @Test
    fun `flashlight off command is handled locally`() {
        val result = router.route("выключи фонарик")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.flashlight", handled.toolCall?.toolId)
    }
    
    @Test
    fun `flashlight with wake word is handled`() {
        val result = router.route("Джарвис, включи фонарик")
        assertTrue(result is FastRouteResult.HandledLocally)
    }
    
    // ===========================================
    // Volume Commands
    // ===========================================
    
    @Test
    fun `volume up command is handled locally`() {
        val result = router.route("сделай громче")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.volume", handled.toolCall?.toolId)
    }
    
    @Test
    fun `volume down command is handled locally`() {
        val result = router.route("сделай тише")
        assertTrue(result is FastRouteResult.HandledLocally)
    }
    
    @Test
    fun `volume percent command is handled locally`() {
        val result = router.route("установи громкость на 50 процентов")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.volume", handled.toolCall?.toolId)
    }
    
    @Test
    fun `mute command is handled locally`() {
        val result = router.route("выключи звук")
        assertTrue(result is FastRouteResult.HandledLocally)
    }
    
    // ===========================================
    // Battery Commands
    // ===========================================
    
    @Test
    fun `battery status command is handled locally`() {
        val result = router.route("сколько заряда батареи")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("system.battery", handled.toolCall?.toolId)
    }
    
    // ===========================================
    // Time Commands
    // ===========================================
    
    @Test
    fun `time command is handled locally`() {
        val result = router.route("который час")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("system.time", handled.toolCall?.toolId)
    }

    private fun toolOf(text: String): String? =
        (router.route(text) as? FastRouteResult.HandledLocally)?.toolCall?.toolId

    @Test
    fun `current time and date questions go to the clock`() {
        listOf("Сколько времени?", "сколько сейчас времени", "какое сегодня число", "какая сегодня дата", "какой сегодня день недели", "время")
            .forEach { assertEquals(it, "system.time", toolOf(it)) }
    }

    @Test
    fun `other questions with time words are not the clock`() {
        listOf(
            "назови случайное число",
            "дата рождения пушкина",
            "сколько времени ехать до мары",
            "какой день недели был 9 мая 1945",
            "сколько времени осталось до нового года"
        ).forEach { assertTrue(it, toolOf(it) != "system.time") }
    }

    @Test
    fun `brightness verbs are not volume and light theme is not the flashlight`() {
        assertEquals("device.brightness", toolOf("прибавь яркость"))
        assertEquals("device.brightness", toolOf("убавь яркость"))
        assertTrue(toolOf("включи светлую тему") != "device.flashlight")
        assertEquals("device.flashlight", toolOf("включи свет"))
        assertEquals("device.flashlight", toolOf("выключи свет"))
    }
    
    // ===========================================
    // Media Commands
    // ===========================================
    
    @Test
    fun `pause music command is handled locally`() {
        val result = router.route("поставь на паузу")
        assertTrue(result is FastRouteResult.HandledLocally)
        
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
    }
    
    @Test
    fun `next track command is handled locally`() {
        val result = router.route("следующий трек")
        assertTrue(result is FastRouteResult.HandledLocally)
    }
    
    // ===========================================
    // Greetings
    // ===========================================
    
    // Владелец 2026-10-21: шаблон «Приветствую» убран — приветствие отвечает ИИ.
    @Test
    fun `greeting is answered by the ai, not by a template`() {
        for (greeting in listOf("привет", "салам", "ты тут?")) {
            assertEquals(greeting, FastRouteResult.ForwardToLlm, router.route(greeting))
        }
    }
    
    // ===========================================
    // Media intents (PLAY/PAUSE/RESUME/NEXT/PREVIOUS/STOP/VOLUME)
    // ===========================================

    @Test
    fun `play music routes to media control play`() {
        val result = router.route("включи музыку")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("play", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `play music never routes to next`() {
        val result = router.route("включи музыку")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("play", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `resume music routes to media control resume`() {
        val result = router.route("продолжи музыку")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("resume", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `next track routes to media control next`() {
        val result = router.route("следующий трек")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("next", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `pause routes to media control pause`() {
        val result = router.route("поставь на паузу")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("pause", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `stop music routes to media control stop`() {
        val result = router.route("выключи музыку")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("media.control", handled.toolCall?.toolId)
        assertEquals("stop", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `media louder routes to device volume up`() {
        val result = router.route("сделай музыку громче")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.volume", handled.toolCall?.toolId)
        assertEquals("up", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `media quieter routes to device volume down`() {
        val result = router.route("сделай музыку тише")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.volume", handled.toolCall?.toolId)
        assertEquals("down", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `generic louder stays on device volume via volume section`() {
        val result = router.route("сделай громче")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.volume", handled.toolCall?.toolId)
        assertEquals("up", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    // ===========================================
    // Weather (no hardcoded city: GPS / geocoder flow)
    // ===========================================

    @Test
    fun `weather without city routes with empty arguments for location provider`() {
        val result = router.route("какая погода")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("intelligence.weather", handled.toolCall?.toolId)
        assertTrue("Без города аргументы пустые — тул берёт GPS-локацию", handled.toolCall?.arguments?.isEmpty() == true)
    }

    @Test
    fun `weather with city routes location to geocoder`() {
        val result = router.route("какая погода в Берлине")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("intelligence.weather", handled.toolCall?.toolId)
        assertEquals("Берлин", handled.toolCall?.arguments?.get("location")?.jsonPrimitive?.content)
    }

    @Test
    fun `weather for tomorrow keeps the city and the day`() {
        val handled = router.route("Какая погода завтра в Ашхабаде?") as FastRouteResult.HandledLocally

        assertEquals("intelligence.weather", handled.toolCall?.toolId)
        assertEquals("Ашхабад", handled.toolCall?.arguments?.get("location")?.jsonPrimitive?.content)
        assertEquals("1", handled.toolCall?.arguments?.get("days_ahead")?.jsonPrimitive?.content)
    }

    @Test
    fun `weather in ashgabat is routed as named city not hardcoded`() {
        val result = router.route("погода в Ашхабаде")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("intelligence.weather", handled.toolCall?.toolId)
        assertEquals("Ашхабад", handled.toolCall?.arguments?.get("location")?.jsonPrimitive?.content)
    }

    @Test
    fun `weather with current location keyword routes empty arguments`() {
        val result = router.route("погода здесь")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("intelligence.weather", handled.toolCall?.toolId)
        assertTrue(handled.toolCall?.arguments?.isEmpty() == true)
    }

    @Test
    fun `pogodi wait phrase is not routed as weather`() {
        val result = router.route("погоди, подумай")
        assertTrue(result is FastRouteResult.ForwardToLlm)
    }

    @Test
    fun `pogodi is never weather even with weather word nearby`() {
        val result = router.route("погоди, погода потом")
        val toolId = (result as? FastRouteResult.HandledLocally)?.toolCall?.toolId
        assertNotEquals("«погоди» не должен открывать погоду", "intelligence.weather", toolId)
    }

    // ===========================================
    // Open app + search (direct link, or a multi-step UI chain)
    // ===========================================

    @Test
    fun `open app with search query is forwarded to planner instead of single open`() {
        val result = router.route("открой telegram и найди ufc")
        assertTrue(result is FastRouteResult.ForwardToLlm)
    }

    @Test
    fun `youtube search is one step with the query`() {
        val call = (router.route("Открой YouTube и найди UFC") as FastRouteResult.HandledLocally).toolCall!!
        assertEquals("device.open_app", call.toolId)
        assertEquals("""{"app_name":"youtube","search":"ufc"}""", call.arguments.toString())
    }

    @Test
    fun `open app without search stays local single open`() {
        val result = router.route("открой youtube")
        assertTrue(result is FastRouteResult.HandledLocally)
        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.open_app", handled.toolCall?.toolId)
    }

    // ===========================================
    // Screenshot (honest two-branch behavior)
    // ===========================================

    @Test
    fun `screenshot command routes to screenshot tool`() {
        val result = router.route("сделай скриншот")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.screenshot", handled.toolCall?.toolId)
    }

    @Test
    fun `screen capture phrasing routes to screenshot tool`() {
        val result = router.route("сделай снимок экрана")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.screenshot", handled.toolCall?.toolId)
    }

    // ===========================================
    // Brightness (absolute percent / relative delta / read)
    // ===========================================

    @Test
    fun `brightness to percent routes absolute value`() {
        val result = router.route("увеличь яркость до 80%")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(80, handled.toolCall?.arguments?.get("percent")?.jsonPrimitive?.int)
    }

    @Test
    fun `brightness number without preposition routes absolute value`() {
        val result = router.route("поставь яркость 50 процентов")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(50, handled.toolCall?.arguments?.get("percent")?.jsonPrimitive?.int)
    }

    @Test
    fun `brightness increase by delta routes relative value`() {
        val result = router.route("увеличь яркость на 20")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(20, handled.toolCall?.arguments?.get("delta")?.jsonPrimitive?.int)
    }

    @Test
    fun `brightness decrease by delta routes negative relative value`() {
        val result = router.route("уменьши яркость на 20 процентов")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(-20, handled.toolCall?.arguments?.get("delta")?.jsonPrimitive?.int)
    }

    @Test
    fun `brighter without number routes +10 delta`() {
        val result = router.route("сделай ярче")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(10, handled.toolCall?.arguments?.get("delta")?.jsonPrimitive?.int)
    }

    @Test
    fun `darker without number routes -10 delta`() {
        val result = router.route("сделай темнее")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(-10, handled.toolCall?.arguments?.get("delta")?.jsonPrimitive?.int)
    }

    @Test
    fun `brightness max routes 100 percent`() {
        val result = router.route("яркость на максимум")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertEquals(100, handled.toolCall?.arguments?.get("percent")?.jsonPrimitive?.int)
    }

    @Test
    fun `brightness query without value routes read (empty arguments)`() {
        val result = router.route("какая сейчас яркость")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.brightness", handled.toolCall?.toolId)
        assertTrue(handled.toolCall?.arguments?.isEmpty() == true)
    }

    // ===========================================
    // Bluetooth & Wi-Fi (honest Android behavior)
    // ===========================================

    @Test
    fun `bluetooth enable command routes to bluetooth tool with enable action`() {
        val result = router.route("Джарвис, включи блютуз")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.bluetooth", handled.toolCall?.toolId)
        assertEquals("enable", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `bluetooth disable command routes with disable action`() {
        val result = router.route("выключи bluetooth")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.bluetooth", handled.toolCall?.toolId)
        assertEquals("disable", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `bluetooth toggle command routes with toggle action`() {
        val result = router.route("переключи блютуз")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.bluetooth", handled.toolCall?.toolId)
        assertEquals("toggle", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `bluetooth without verb routes to status`() {
        val result = router.route("как там блютуз")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.bluetooth", handled.toolCall?.toolId)
        assertEquals("status", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `wifi enable command routes to wifi tool with enable action`() {
        val result = router.route("включи вайфай")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.wifi", handled.toolCall?.toolId)
        assertEquals("enable", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `wifi disable command routes with disable action`() {
        val result = router.route("выключи wi-fi")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.wifi", handled.toolCall?.toolId)
        assertEquals("disable", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `wifi without verb routes to status`() {
        val result = router.route("есть ли интернет")
        assertTrue(result is FastRouteResult.HandledLocally)

        val handled = result as FastRouteResult.HandledLocally
        assertEquals("device.wifi", handled.toolCall?.toolId)
        assertEquals("status", handled.toolCall?.arguments?.get("action")?.jsonPrimitive?.content)
    }

    @Test
    fun `internet as web-search context does not toggle wifi`() {
        val queries = listOf(
            "найди в интернете информацию о диагнозе",
            "поищи в интернете расписание матчей",
            "что пишут в интернете про Kotlin"
        )
        queries.forEach { query ->
            assertTrue("query=$query", router.route(query) is FastRouteResult.ForwardToLlm)
        }
    }

    @Test
    fun `power saving request is left for multi-step planner`() {
        assertTrue(
            router.route("включи режим экономии заряда") is FastRouteResult.ForwardToLlm
        )
        assertTrue(
            router.route("сохрани заряд батареи") is FastRouteResult.ForwardToLlm
        )
    }

    // ===========================================
    // Forward to LLM
    // ===========================================
    
    @Test
    fun `complex question is forwarded to LLM`() {
        val result = router.route("объясни квантовую физику")
        assertTrue(result is FastRouteResult.ForwardToLlm)
    }
    
    @Test
    fun `unknown command is forwarded to LLM`() {
        val result = router.route("сделай что-нибудь необычное")
        assertTrue(result is FastRouteResult.ForwardToLlm)
    }
    
    @Test
    fun `empty query is forwarded to LLM`() {
        val result = router.route("")
        assertTrue(result is FastRouteResult.ForwardToLlm)
    }

    @Test
    fun `speech recognition split of the call verb is still a local call`() {
        for (phrase in listOf("По звони маме", "по-звони маме", "позвони маме")) {
            val result = router.route(phrase)
            assertTrue(phrase, result is FastRouteResult.HandledLocally)
            val call = (result as FastRouteResult.HandledLocally).toolCall!!
            assertEquals("communication.call", call.toolId)
            assertEquals("маме", call.arguments["recipient"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `translation to uzbek and kazakh keeps the requested language`() {
        val expected = mapOf(
            "переведи на узбекский спасибо" to "uz",
            "переведи на казахский доброе утро" to "kk",
            "переведи на английский спасибо" to "en"
        )
        for ((phrase, lang) in expected) {
            val call = (router.route(phrase) as FastRouteResult.HandledLocally).toolCall!!
            assertEquals(phrase, "intelligence.translate", call.toolId)
            assertEquals(phrase, lang, call.arguments["target_lang"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `polite words are not part of the contact name`() {
        val expected = mapOf(
            "позвони маме пожалуйста" to "маме",
            "позвони маме, пожалуйста" to "маме",
            "позвони папе срочно" to "папе",
            "позвони пожалуйста брату" to "брату",
            "набери Осману сейчас" to "осману",
            // Демо на питче 19.12: запятые, «-ка» и «срочно» перед глаголом.
            "позвони, пожалуйста, Мердану" to "мердану",
            "позвони-ка Мердану" to "мердану",
            "срочно позвони Мердану" to "мердану",
            "пожалуйста, позвони маме" to "маме"
        )
        for ((phrase, recipient) in expected) {
            val call = (router.route(phrase) as FastRouteResult.HandledLocally).toolCall!!
            assertEquals(phrase, "communication.call", call.toolId)
            assertEquals(phrase, recipient, call.arguments["recipient"]?.jsonPrimitive?.content)
        }
        val route = router.route("маршрут в аэропорт пожалуйста") as FastRouteResult.HandledLocally
        assertEquals("аэропорт", route.toolCall?.arguments?.get("destination")?.jsonPrimitive?.content)
    }

    // ===========================================
    // Voice automations
    // ===========================================

    @Test
    fun `questions starting with when or if never create an automation`() {
        listOf(
            "Когда зарядится телефон?",
            "когда зарядится телефон",
            "если интернет пропадёт что делать",
            "когда выйдут новые наушники",
            "если наушники сломаются, как их починить"
        ).forEach { phrase ->
            val toolId = (router.route(phrase) as? FastRouteResult.HandledLocally)?.toolCall?.toolId
            assertNotEquals(phrase, "productivity.create_automation", toolId)
        }
    }

    @Test
    fun `automation command with an explicit action is still created`() {
        val result = router.route("когда подключатся наушники включи музыку")
        val call = (result as FastRouteResult.HandledLocally).toolCall!!
        assertEquals("productivity.create_automation", call.toolId)
        assertEquals("HEADPHONES_CONNECTED", call.arguments["trigger_type"]?.jsonPrimitive?.content)
        assertEquals("media.control", call.arguments["tool_action"]?.jsonPrimitive?.content)
    }

    @Test
    fun `a scenario may be introduced by its name`() {
        listOf(
            "Создай сценарий: когда подключу наушники, включи музыку",
            "сделай новый протокол когда подключатся наушники включи музыку"
        ).forEach { phrase ->
            val call = (router.route(phrase) as FastRouteResult.HandledLocally).toolCall!!
            assertEquals(phrase, "productivity.create_automation", call.toolId)
            assertEquals(phrase, "HEADPHONES_CONNECTED", call.arguments["trigger_type"]?.jsonPrimitive?.content)
        }
        // Музыка не должна заиграть сейчас: такое событие разберёт ИИ.
        assertTrue(router.route("создай сценарий: когда приду домой включи музыку") is FastRouteResult.ForwardToLlm)
    }

    @Test
    fun `pause automation on headphones removal keeps both the trigger and the action`() {
        for (phrase in listOf(
            "когда сниму наушники поставь музыку на паузу",
            "когда отключу наушники, поставь музыку на паузу"
        )) {
            val call = (router.route(phrase) as FastRouteResult.HandledLocally).toolCall!!
            assertEquals(phrase, "productivity.create_automation", call.toolId)
            assertEquals(phrase, "HEADPHONES_DISCONNECTED", call.arguments["trigger_type"]?.jsonPrimitive?.content)
            assertEquals(
                phrase,
                "pause",
                call.arguments["action_params"]?.jsonObject?.get("action")?.jsonPrimitive?.content
            )
        }
    }

    @Test
    fun `automation without a named action is not created with music by default`() {
        val toolId = (router.route("когда подключатся наушники открой ютуб") as? FastRouteResult.HandledLocally)
            ?.toolCall?.toolId
        assertNotEquals("productivity.create_automation", toolId)
    }

    @Test
    fun `automation events without a matching trigger go to the model, not to the opposite event`() {
        // Аудит 13.12: «на зарядку» создавало BATTERY_LOW, «пропадёт интернет» — WIFI_CONNECTED.
        for (phrase in listOf(
            "когда поставлю телефон на зарядку скажи зарядка пошла",
            "когда пропадёт интернет скажи нет сети",
            "когда отключится вайфай включи музыку"
        )) {
            assertTrue(phrase, router.route(phrase) is FastRouteResult.ForwardToLlm)
        }
        val wifi = (router.route("когда подключусь к вайфаю скажи привет дома") as FastRouteResult.HandledLocally).toolCall!!
        assertEquals("WIFI_CONNECTED", wifi.arguments["trigger_type"]?.jsonPrimitive?.content)
        val battery = (router.route("когда батарея сядет скажи заряди меня") as FastRouteResult.HandledLocally).toolCall!!
        assertEquals("BATTERY_LOW", battery.arguments["trigger_type"]?.jsonPrimitive?.content)
    }

    @Test
    fun `automation volume keeps mute, down and an exact level`() {
        fun params(phrase: String) =
            (router.route(phrase) as FastRouteResult.HandledLocally).toolCall!!
                .arguments["action_params"]!!.jsonObject
        assertEquals("mute", params("когда подключу наушники выключи звук")["action"]?.jsonPrimitive?.content)
        assertEquals("down", params("когда подключу наушники убавь звук")["action"]?.jsonPrimitive?.content)
        val set = params("когда подключу наушники сделай звук 30")
        assertEquals("set", set["action"]?.jsonPrimitive?.content)
        assertEquals(30, set["percent"]?.jsonPrimitive?.int)
    }

    @Test
    fun `joining split verbs does not touch ordinary words`() {
        assertTrue(router.route("по звонку мне нужен совет") is FastRouteResult.ForwardToLlm)
        assertTrue(router.route("на берегу было тихо") is FastRouteResult.ForwardToLlm)
    }
}
