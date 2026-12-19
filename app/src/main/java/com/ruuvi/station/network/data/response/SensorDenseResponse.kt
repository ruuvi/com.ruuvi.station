package com.ruuvi.station.network.data.response

typealias SensorDenseResponse = RuuviNetworkResponse<SensorsDenseResponseBody>

data class SensorsDenseResponseBody(
    val sensors: List<SensorsDenseInfo>
)

data class SensorsDenseInfo (
    val sensor: String,
    val owner: String,
    val name: String,
    val picture: String,
    val public: Boolean,
    val canShare: Boolean,
    val offsetTemperature: Double,
    val offsetHumidity: Double,
    val offsetPressure: Double,
    val measurements: List<SensorDataMeasurementResponse>,
    val alerts: List<NetworkAlertItem>,
    val lastUpdated: Long,
    val subscription: SensorSubscription,
    val settings: SensorSettings?,
    val sharedTo: List<String>,
    val sharedToPending: List<String>,
)

data class SensorSubscription(
    // Nullable: Gson leaves an omitted or null primitive at 0, which retention reads as the free plan.
    @field:com.google.gson.annotations.JsonAdapter(HistoryDaysAdapter::class)
    val maxHistoryDays: Int?,
    val maxResolutionMinutes: Int,
    val emailAlertAllowed: Boolean,
    val pushAlertAllowed: Boolean,
    val subscriptionName: String
) {
    /** Retention deletes by this number: one the server did not send, or a negative one, is unknown. */
    val historyDays get() = maxHistoryDays?.takeIf { it >= 0 }
}

/** This value authorizes deletion. Gson's usual numeric/string coercions are unsafe here. */
class HistoryDaysAdapter : com.google.gson.TypeAdapter<Int?>() {
    override fun read(reader: com.google.gson.stream.JsonReader): Int? {
        if (reader.peek() != com.google.gson.stream.JsonToken.NUMBER) { reader.skipValue(); return null }
        return try { java.math.BigDecimal(reader.nextString()).intValueExact().takeIf { it >= 0 } }
        catch (_: ArithmeticException) { null }
        catch (_: NumberFormatException) { null }
    }
    override fun write(writer: com.google.gson.stream.JsonWriter, value: Int?) { writer.value(value) }
}

data class SensorSettings(
    val displayOrder: String?,
    val defaultDisplayOrder: String?,
    val displayOrder_lastUpdated: Long?,
    val defaultDisplayOrder_lastUpdated: Long?,
    val description: String? = null,
    val description_lastUpdated: Long? = null
)

const val SensorSettings_displayOrder = "displayOrder"
const val SensorSettings_defaultDisplayOrder = "defaultDisplayOrder"
const val SensorSettings_description = "description"