package com.ruuvi.station.widgets.data

/** A widget text whose font size the user can adjust. */
enum class WidgetFontElement {
    SENSOR_NAME,
    VALUE,
    UNIT,
    MEASUREMENT_NAME,
    UPDATED_TIME
}

/** User-selected font size changes, in sp relative to the default size of each widget text. */
data class WidgetFontOffsets(
    val sensorName: Int = 0,
    val value: Int = 0,
    val unit: Int = 0,
    val measurementName: Int = 0,
    val updatedTime: Int = 0
) {
    val isDefault: Boolean
        get() = this == DEFAULT

    operator fun get(element: WidgetFontElement): Int = when (element) {
        WidgetFontElement.SENSOR_NAME -> sensorName
        WidgetFontElement.VALUE -> value
        WidgetFontElement.UNIT -> unit
        WidgetFontElement.MEASUREMENT_NAME -> measurementName
        WidgetFontElement.UPDATED_TIME -> updatedTime
    }

    fun with(element: WidgetFontElement, offset: Int): WidgetFontOffsets {
        val safeOffset = offset.coerceIn(MIN_OFFSET, MAX_OFFSET)
        return when (element) {
            WidgetFontElement.SENSOR_NAME -> copy(sensorName = safeOffset)
            WidgetFontElement.VALUE -> copy(value = safeOffset)
            WidgetFontElement.UNIT -> copy(unit = safeOffset)
            WidgetFontElement.MEASUREMENT_NAME -> copy(measurementName = safeOffset)
            WidgetFontElement.UPDATED_TIME -> copy(updatedTime = safeOffset)
        }
    }

    fun encode(): String = WidgetFontElement.entries.joinToString(SEPARATOR) { "${it.name}=${this[it]}" }

    companion object {
        const val MIN_OFFSET = -6
        const val MAX_OFFSET = 12
        val DEFAULT = WidgetFontOffsets()
        private const val SEPARATOR = ","

        fun decode(encoded: String?): WidgetFontOffsets {
            val stored = encoded.orEmpty().split(SEPARATOR).associate {
                it.substringBefore("=") to it.substringAfter("=", "").toIntOrNull()
            }
            return WidgetFontElement.entries.fold(DEFAULT) { offsets, element ->
                offsets.with(element, stored[element.name] ?: 0)
            }
        }
    }
}
