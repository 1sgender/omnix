package com.omnix.assistant.agent.engine

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.planner.ExecutionPlan
import com.omnix.assistant.agent.planner.PlanStep
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** «Найди номер Давута и отправь его маме»: второй шаг ссылается на найденное первым. */
class StepResultsTest {

    private val find = ToolCall("communication.contacts", buildJsonObject { put("name", "Давут") })
    private val send = ToolCall(
        "communication.sms",
        buildJsonObject {
            put("recipient", "мама")
            put("message", "Номер: $1.number")
        }
    )
    private val results = StepResults(
        ExecutionPlan(goal = "номер маме", explanation = "", steps = listOf(find, send).map { PlanStep(toolCall = it, description = "") })
    )

    @Test
    fun `the value found by the first step is put into the second`() {
        results.keep(find, buildJsonObject { put("number", "+99365111111") })
        val filled = results.fill(send)!!
        assertEquals(JsonPrimitive("Номер: +99365111111"), filled.arguments["message"])
        assertEquals("подтверждение ищут по этому номеру", send.callId, filled.callId)
    }

    @Test
    fun `what was not found is never sent as written`() {
        assertNull(results.fill(send))
        results.keep(find, buildJsonObject { put("count", 0) })
        assertNull(results.fill(send))
        assertSame("шаг без ссылок не меняется", find, results.fill(find))
    }

    @Test
    fun `money in a message is not a reference`() {
        val price = ToolCall("communication.sms", buildJsonObject { put("message", "Это стоит $1.50, а не $10") })
        assertSame(price, results.fill(price))
    }
}
