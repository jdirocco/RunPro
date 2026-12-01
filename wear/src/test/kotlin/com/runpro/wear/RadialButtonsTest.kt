package com.runpro.wear

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

/** Taps land on the wedge drawn under the finger: first wedge centred on top, then clockwise (#142). */
class RadialButtonsTest {
    private val square = IntSize(200, 200)

    private fun at(x: Float, y: Float, count: Int, hole: Float = 0f) =
        wedgeAt(Offset(x, y), square, count, hole)

    @Test
    fun `three wedges are top, bottom right and bottom left`() {
        assertEquals(0, at(100f, 10f, 3))
        assertEquals(1, at(180f, 150f, 3))
        assertEquals(2, at(20f, 150f, 3))
    }

    @Test
    fun `two wedges are the top and bottom halves`() {
        assertEquals(0, at(100f, 20f, 2))
        assertEquals(0, at(190f, 95f, 2))
        assertEquals(1, at(100f, 180f, 2))
        assertEquals(1, at(10f, 105f, 2))
    }

    @Test
    fun `four wedges are top, right, bottom and left`() {
        assertEquals(0, at(100f, 10f, 4))
        assertEquals(1, at(190f, 100f, 4))
        assertEquals(2, at(100f, 190f, 4))
        assertEquals(3, at(10f, 100f, 4))
    }

    @Test
    fun `outside the circle and inside the hole hit no wedge`() {
        assertEquals(-1, at(2f, 2f, 3))
        assertEquals(-1, at(100f, 100f, 4, hole = 0.4f))
        assertEquals(0, at(100f, 30f, 4, hole = 0.4f))
    }
}
