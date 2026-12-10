package com.runpro.mobile.watch

import com.runpro.core.model.DataField
import com.runpro.core.model.DataScreens
import com.runpro.core.model.FieldKind
import com.runpro.core.model.FieldScope
import com.runpro.core.model.FieldStatistic
import org.junit.Assert.assertEquals
import org.junit.Test

class DataScreensEditingTest {
    @Test
    fun `page actions enforce one to ten pages and retain order`() {
        val first = listOf(DataField.CLOCK)
        val second = listOf(DataField.POWER)
        val screens = DataScreens(listOf(first, second))
        assertEquals(listOf(second, first), screens.movePage(0, 1).pages)
        assertEquals(screens, screens.movePage(0, -1))
        assertEquals(screens, screens.movePage(1, 2))
        assertEquals(listOf(first), screens.removePage(1).pages)
        val single = screens.removePage(1)
        assertEquals(single, single.removePage(0))
        var added = single
        repeat(20) { added = added.addPage() }
        assertEquals(DataScreens.MAX_PAGES, added.pages.size)
        assertEquals(first, added.pages.first())
    }

    @Test
    fun `field resize and replacement enforce bounds and preserve duplicate slots`() {
        val screens = DataScreens(listOf(listOf(DataField.POWER, DataField.CLOCK)))
        assertEquals(
            listOf(
                DataField.POWER,
                DataField.CLOCK,
                DataField.TIME,
                DataField.TIME,
                DataField.TIME
            ),
            screens.resizePage(0, 5).pages.single()
        )
        assertEquals(screens, screens.resizePage(0, 0))
        assertEquals(screens, screens.resizePage(0, 6))
        assertEquals(listOf(DataField.POWER), screens.resizePage(0, 1).pages.single())
        assertEquals(
            listOf(DataField.POWER, DataField.POWER),
            screens.replaceField(0, 1, DataField.POWER).pages.single()
        )
        assertEquals(screens, screens.replaceField(1, 0, DataField.TIME))
        assertEquals(screens, screens.replaceField(0, 4, DataField.TIME))
    }

    @Test
    fun `guided choices expose exactly the shared catalog with no invalid combinations`() {
        FieldScope.entries.forEach { scope ->
            val expected = DataField.entries.filter { it.scope == scope }
            assertEquals(expected.map { it.kind }.distinct(), fieldKinds(scope))
            val actual = fieldKinds(scope).flatMap { kind -> fieldChoices(scope, kind) }
            assertEquals(expected.toSet(), actual.toSet())
            assertEquals(expected.size, actual.size)
        }
        assertEquals(emptyList<DataField>(), fieldChoices(FieldScope.LAP, FieldKind.BATTERY))
        assertEquals(
            listOf(FieldStatistic.MIN, FieldStatistic.AVERAGE, FieldStatistic.MAX),
            fieldChoices(FieldScope.PREVIOUS_LAP, FieldKind.POWER).map { it.statistic }
        )
    }

    @Test
    fun `preview rows match watch layouts for every field count`() {
        val rowSizes = listOf(listOf(1), listOf(1, 1), listOf(1, 2), listOf(2, 2), listOf(1, 2, 2))
        (1..5).forEach { count ->
            val fields = DataField.entries.take(count)
            assertEquals(rowSizes[count - 1], previewRows(fields).map { it.size })
            assertEquals(fields, previewRows(fields).flatten())
        }
    }
}
