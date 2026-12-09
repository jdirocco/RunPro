package com.runpro.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class SharedConfigurationTest {
    @Test
    fun `field identifiers serialize by stable name with catalogue metadata intact`() {
        DataField.entries.forEach { field ->
            val encoded = ModelJson.json.encodeToString(field)
            assertEquals("\"${field.name}\"", encoded)
            assertEquals(field, ModelJson.json.decodeFromString<DataField>(encoded))
        }
        assertEquals(FieldScope.PREVIOUS_LAP, DataField.PREVIOUS_LAP_AVERAGE_PACE.scope)
        assertEquals(FieldKind.POWER, DataField.POWER_5S.kind)
        assertEquals(FieldStatistic.SMOOTHED_5S, DataField.POWER_5S.statistic)
    }

    @Test
    fun `screens preserve defaults order and duplicate fields through JSON`() {
        val expected = listOf(
            listOf(
                DataField.TIME,
                DataField.DISTANCE,
                DataField.CURRENT_PACE,
                DataField.HEART_RATE
            ),
            listOf(DataField.LAP_TIME, DataField.LAP_PACE, DataField.AVERAGE_PACE),
            listOf(DataField.CADENCE, DataField.POWER, DataField.ELEVATION, DataField.BATTERY)
        )
        assertEquals(expected, DataScreens.DEFAULT.pages)
        val screens =
            DataScreens(listOf(listOf(DataField.POWER_5S, DataField.TIME, DataField.TIME)))
        assertEquals(
            screens,
            ModelJson.json.decodeFromString<DataScreens>(ModelJson.json.encodeToString(screens))
        )
        assertEquals(
            DataScreens.DEFAULT,
            ModelJson.json.decodeFromString<DataScreens>(
                ModelJson.json.encodeToString(DataScreens.DEFAULT)
            )
        )
    }

    @Test
    fun `screens enforce page and field bounds including on decode`() {
        val page = listOf(DataField.TIME)
        assertFailsWith<IllegalArgumentException> { DataScreens(emptyList()) }
        assertFailsWith<IllegalArgumentException> { DataScreens(List(11) { page }) }
        assertFailsWith<IllegalArgumentException> { DataScreens(listOf(emptyList())) }
        assertFailsWith<IllegalArgumentException> {
            DataScreens(listOf(List(6) { DataField.TIME }))
        }
        assertEquals(10, DataScreens(List(10) { List(5) { DataField.TIME } }).pages.size)
        assertFailsWith<IllegalArgumentException> {
            ModelJson.json.decodeFromString<DataScreens>("""{"pages":[[]]}""")
        }
    }

    @Test
    fun `IMU modes preserve names sensors and accelerometer default`() {
        assertEquals(ImuMode.ACCELEROMETER, ImuMode.DEFAULT)
        assertEquals(emptySet(), ImuMode.OFF.sensors)
        assertEquals(setOf(ImuSensor.ACCELEROMETER), ImuMode.DEFAULT.sensors)
        assertEquals(ImuSensor.entries.toSet(), ImuMode.ACCELEROMETER_AND_GYROSCOPE.sensors)
        ImuMode.entries.forEach { mode ->
            val encoded = ModelJson.json.encodeToString(mode)
            assertEquals("\"${mode.name}\"", encoded)
            assertEquals(mode, ModelJson.json.decodeFromString<ImuMode>(encoded))
        }
    }
}
