package com.omnix.assistant.presentation.settings

import com.omnix.assistant.core.network.road.Road
import com.omnix.assistant.core.network.road.RoadEntrance
import com.omnix.assistant.core.network.road.RoadWay
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoadViewModelTest {

    private val way = MutableStateFlow<RoadWay?>(RoadWay.Direct)
    private val road = mockk<Road>(relaxUnitFun = true) {
        every { way } returns this@RoadViewModelTest.way
        every { helps } returns false
        every { ownLink } returns false
        every { canUseLinks } returns true
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun RoadViewModel.waitFor(condition: (RoadUiState) -> Boolean) =
        runBlocking { withTimeout(5_000) { state.first(condition) } }

    @Test
    fun `the screen follows the way`() {
        val model = RoadViewModel(road)
        model.waitFor { it.status == RoadStatus.DIRECT && it.canUseLinks }
        way.value = null
        model.waitFor { it.status == RoadStatus.CHECKING }
        way.value = RoadWay.Through(RoadEntrance(1, "", ""))
        model.waitFor { it.status == RoadStatus.THROUGH }
        way.value = RoadWay.Closed
        model.waitFor { it.status == RoadStatus.CLOSED }
        verify(exactly = 0) { road.look() }
    }

    @Test
    fun `an old failure is checked again when the screen opens`() {
        way.value = RoadWay.Closed
        RoadViewModel(road).waitFor { it.canUseLinks }
        verify(exactly = 1) { road.look() }
    }

    @Test
    fun `a wrong link stays on the sheet, a right one closes it`() {
        every { road.use("привет") } returns false
        every { road.use("https://vpn.example") } returns true
        val model = RoadViewModel(road)
        model.enterLink()
        model.saveLink("привет")
        assertTrue(model.waitFor { it.badLink }.enteringLink)

        every { road.ownLink } returns true
        model.saveLink("https://vpn.example")
        assertFalse(model.waitFor { it.ownLink }.enteringLink)
    }

    @Test
    fun `the link can be removed`() {
        every { road.ownLink } returns true
        val model = RoadViewModel(road)
        model.waitFor { it.ownLink }
        model.enterLink()
        every { road.ownLink } returns false
        model.forgetLink()
        assertFalse(model.waitFor { !it.ownLink }.enteringLink)
        verify { road.forgetLink() }
    }
}
