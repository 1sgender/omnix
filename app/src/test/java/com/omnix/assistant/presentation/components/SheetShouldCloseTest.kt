package com.omnix.assistant.presentation.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Закрывает шторку то, куда она долетела бы, а не место, где отпустили палец. */
class SheetShouldCloseTest {

    @Test
    fun `a slow peek returns`() = assertFalse(sheetShouldClose(drag = 200f, height = 1000f, velocity = 0f))

    @Test
    fun `dragged far enough closes without speed`() = assertTrue(sheetShouldClose(drag = 450f, height = 1000f, velocity = 0f))

    @Test
    fun `a short quick swipe closes`() = assertTrue(sheetShouldClose(drag = 60f, height = 1000f, velocity = 2500f))

    @Test
    fun `thrown back up returns even from far below`() = assertFalse(sheetShouldClose(drag = 450f, height = 1000f, velocity = -2500f))

    @Test
    fun `a sheet in its place or not measured yet never closes`() {
        assertFalse(sheetShouldClose(drag = 0f, height = 1000f, velocity = 5000f))
        assertFalse(sheetShouldClose(drag = 300f, height = 0f, velocity = 5000f))
    }
}
