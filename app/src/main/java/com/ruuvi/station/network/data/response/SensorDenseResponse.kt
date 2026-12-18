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
    val maxHistoryDays: Int?,
    val maxResolutionMinutes: Int,
    val emailAlertAllowed: Boolean,
    val pushAlertAllowed: Boolean,
    val subscriptionName: String
) {
    /** Retention deletes by this number: one the server did not send, or a negative one, is unknown. */
    val historyDays get() = maxHistoryDays?.takeIf { it >= 0 }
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