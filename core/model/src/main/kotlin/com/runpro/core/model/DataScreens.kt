package com.runpro.core.model

import kotlinx.serialization.Serializable

/** Ordered watch pages; names and bounds are shared with the phone companion. */
@Serializable
data class DataScreens(val pages: List<List<DataField>>) {
    init {
        require(pages.size in 1..MAX_PAGES)
        require(pages.all { it.size in 1..MAX_FIELDS })
    }

    companion object {
        const val MAX_PAGES = 10
        const val MAX_FIELDS = 5
        val DEFAULT = DataScreens(
            listOf(
                listOf(
                    DataField.TIME,
                    DataField.DISTANCE,
                    DataField.CURRENT_PACE,
                    DataField.HEART_RATE
                ),
                listOf(DataField.LAP_TIME, DataField.LAP_PACE, DataField.AVERAGE_PACE),
                listOf(DataField.CADENCE, DataField.POWER, DataField.ELEVATION, DataField.BATTERY)
            )
        )
    }
}
