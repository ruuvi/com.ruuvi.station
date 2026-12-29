package com.ruuvi.station.settings.ui

/** Hard-coded texts of the widget font settings page. */
internal object WidgetFontStrings {
    const val TITLE = "Widget font settings"
    const val SIMPLE_WIDGET = "Simple widget"
    const val COMPLEX_WIDGET = "Complex widget"
    const val DESCRIPTION = "Adjust each text separately from its default size. " +
        "In a simple widget, text grows only as much as fits. " +
        "Make the widget larger to allow bigger text."
    const val RESET = "Reset to default"
    const val SENSOR_NAME = "Sensor name"
    const val VALUE = "Measured value"
    const val UNIT = "Unit"
    const val MEASUREMENT_NAME = "Measurement name"
    const val UPDATED_TIME = "Update time"
    const val DEFAULT = "Default"

    fun increase(widget: String, font: String) = "Increase font size: $widget, $font"

    fun decrease(widget: String, font: String) = "Decrease font size: $widget, $font"
}
