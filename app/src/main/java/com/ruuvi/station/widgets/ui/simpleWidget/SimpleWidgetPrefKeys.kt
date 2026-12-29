package com.ruuvi.station.widgets.ui.simpleWidget

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

object SimpleWidgetPrefKeys {
    val sensorId = stringPreferencesKey("sensor_id")
    val displayName = stringPreferencesKey("display_name")
    val sensorValue = stringPreferencesKey("sensor_value")
    val unit = stringPreferencesKey("unit")
    val measurementName = stringPreferencesKey("measurement_name")
    val updated = stringPreferencesKey("updated")
    val measurementType = stringPreferencesKey("measurement_type")
    val fontOffsets = stringPreferencesKey("font_offsets")
    val typographySizeObserved = booleanPreferencesKey("typography_size_observed")
    val typographyWidth = intPreferencesKey("typography_width")
    val typographyHeight = intPreferencesKey("typography_height")
    val typographySizeVersion = intPreferencesKey("typography_size_version")
    val typographyOrientation = intPreferencesKey("typography_orientation")
}
