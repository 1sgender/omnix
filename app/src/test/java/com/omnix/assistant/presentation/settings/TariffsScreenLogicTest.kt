package com.omnix.assistant.presentation.settings

import com.omnix.assistant.core.payments.ManualOrder
import com.omnix.assistant.core.payments.ManualOrderStatus
import com.omnix.assistant.core.payments.PaymentContact
import com.omnix.assistant.core.payments.TariffPlan
import com.omnix.assistant.core.payments.TariffsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TariffsScreenLogicTest {

    private val plans = listOf(
        TariffPlan("free", "OMNIX Free", 0, "TMT", 30),
        TariffPlan("pro", "OMNIX Pro", 14_900, "TMT", 30),
        TariffPlan("omnix", "OMNIX", 29_900, "TMT", 30)
    )

    private fun shown(current: String, chosen: String? = null, vararg orders: ManualOrder) =
        shownPlan(TariffsCatalog(plans, emptyList(), orders.toList()), current, chosen)?.id

    private fun order(planId: String, status: ManualOrderStatus) = ManualOrder("1", "A-1", planId, status, 100, "TMT", "")

    @Test
    fun `the first paid plan is shown to a person on Free`() {
        assertEquals("pro", shown(current = ""))
        assertEquals("pro", shown(current = "free"))
    }

    @Test
    fun `the paid plan of the person is shown first`() {
        assertEquals("omnix", shown(current = "omnix"))
    }

    @Test
    fun `a waiting request leads to its plan and the choice of the person wins`() {
        assertEquals("omnix", shown("free", null, order("omnix", ManualOrderStatus.PENDING)))
        assertEquals("pro", shown("free", null, order("omnix", ManualOrderStatus.EXPIRED)))
        assertEquals("free", shown("free", "free", order("omnix", ManualOrderStatus.PENDING)))
        assertEquals("неизвестный выбор не прячет тарифы", "pro", shown("free", "gold"))
    }

    @Test
    fun `a contact opens the dialer or the chat`() {
        fun link(type: String, value: String) = contactLink(PaymentContact(type, value))
        assertEquals("tel:+99312345678", link("phone", "+993 12 34-56-78"))
        assertEquals("tel:812345", link("phone", "8 12 345"))
        assertEquals("https://wa.me/99312345678", link("whatsapp", "+993 12 345678"))
        assertEquals("https://t.me/omnix_help", link("telegram", "@omnix_help"))
        assertEquals("https://t.me/omnix_help", link("telegram", "https://t.me/omnix_help"))
        assertNull(link("telegram", "+993 12 345678"))
        assertNull(link("imo", "+993 12 345678"))
        assertNull(link("phone", "спросите в кассе"))
    }
}
