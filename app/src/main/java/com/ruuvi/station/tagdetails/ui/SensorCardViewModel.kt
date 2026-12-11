package com.ruuvi.station.tagdetails.ui

import android.net.Uri
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.mikephil.charting.data.Entry
import com.ruuvi.gateway.tester.nfc.model.SensorNfсScanInfo
import com.ruuvi.station.R
import com.ruuvi.station.alarm.domain.AlarmType
import com.ruuvi.station.app.preferences.GlobalSettings
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.app.ui.UiText
import com.ruuvi.station.bluetooth.domain.BluetoothGattInteractor
import com.ruuvi.station.bluetooth.model.SyncProgress
import com.ruuvi.station.database.domain.AlarmRepository
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.export.CsvExporter
import com.ruuvi.station.export.XlsxExporter
import com.ruuvi.station.graph.model.ChartContainer
import com.ruuvi.station.network.domain.NetworkDataSyncInteractor
import com.ruuvi.station.nfc.domain.NfcResultInteractor
import com.ruuvi.station.settings.domain.AppSettingsInteractor
import com.ruuvi.station.tag.domain.RuuviTag
import com.ruuvi.station.tag.domain.TagInteractor
import com.ruuvi.station.tag.domain.isAir
import com.ruuvi.station.tagdetails.domain.TagDetailsInteractor
import com.ruuvi.station.tagdetails.ui.popup.showsSheetGraph
import com.ruuvi.station.units.domain.UnitsConverter
import com.ruuvi.station.units.domain.aqi.AQI
import com.ruuvi.station.units.model.UnitType
import com.ruuvi.station.units.model.UnitType.*
import com.ruuvi.station.util.Period
import com.ruuvi.station.vico.model.ChartData
import com.ruuvi.station.vico.model.Segment
import com.ruuvi.station.vico.model.SegmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.*


class SensorCardViewModel(
    private val arguments: SensorCardViewModelArguments,
    private val tagInteractor: TagInteractor,
    private val tagDetailsInteractor: TagDetailsInteractor,
    private val networkDataSyncInteractor: NetworkDataSyncInteractor,
    private val appSettingsInteractor: AppSettingsInteractor,
    private val preferencesRepository: PreferencesRepository,
    private val gattInteractor: BluetoothGattInteractor,
    private val sensorHistoryRepository: SensorHistoryRepository,
    private val csvExporter: CsvExporter,
    private val xlsxExporter: XlsxExporter,
    private val nfcResultInteractor: NfcResultInteractor,
    private val alarmRepository: AlarmRepository,
    private val unitsConverter: UnitsConverter
    ): ViewModel() {

    val sensorsFlow: StateFlow<List<RuuviTag>> = flow {
        while (true) {
            emit(tagInteractor.getTags())
            delay(1000)
        }
    }.flowOn(Dispatchers.IO)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(1000),
            initialValue = tagInteractor.getCachedTags().let { sensors ->
                if (sensors.any { it.id == arguments.sensorId }) {
                    sensors
                } else {
                    emptyList()
                }
            },
        )

    val initialSensorId: String? get() = arguments.sensorId

    private val _selectedSensor = MutableStateFlow<String?>(arguments.sensorId)
    val selectedSensor: StateFlow<String?> = _selectedSensor

    private val _chartViewPeriod = MutableStateFlow<Period>(getGraphViewPeriod())
    val chartViewPeriod: StateFlow<Period> = _chartViewPeriod

    private val _chartCleared = MutableSharedFlow<String>()
    private val chartCleared: SharedFlow<String> = _chartCleared

    val syncInProgress = networkDataSyncInteractor.syncInProgressFlow

    /** Sensors whose graph is downloading cloud history, shown with the same header spinner. */
    val historySyncSensorIds = networkDataSyncInteractor.historySyncSensorIds

    val graphDrawDots = preferencesRepository.graphDrawDots()

    val sensorDataTimeoutSeconds: Long
        get() = preferencesRepository.getDashboardCardTimeoutSeconds()

    private val _showChartStats = MutableStateFlow<Boolean>(preferencesRepository.getShowChartStats())
    val showChartStats: StateFlow<Boolean> = _showChartStats

    private val _newChartsUI = MutableStateFlow<Boolean>(preferencesRepository.isNewChartsUI())
    val newChartsUI: StateFlow<Boolean> = _newChartsUI

    private val _chartSizeLevel = MutableStateFlow<Int>(preferencesRepository.getChartSizeLevel())
    val chartSizeLevel: StateFlow<Int> = _chartSizeLevel

    private val _scrollToChartEvent = Channel<UnitType>(Channel.BUFFERED)
    val scrollToChartEvent = _scrollToChartEvent.receiveAsFlow()


    /**
     * Emits the local history at once, then again after cloud history is downloaded for it. Units
     * whose value sheet shows no graph download nothing: history is fetched only for a graph.
     */
    fun getChartData(sensorId: String, unitType: UnitType, hours: Int): Flow<ChartData> =
        flow<ChartData> {
            emit(buildChartData(sensorId, unitType, hours))
            if (unitType.showsSheetGraph() && networkDataSyncInteractor.syncSensorHistory(sensorId)) {
                emit(buildChartData(sensorId, unitType, hours))
            }
        }.flowOn(Dispatchers.IO)

    /**
     * Downloads the cloud history of a graph being opened. Between downloads the background sync
     * adds each latest measurement to history, which keeps an open graph current.
     *
     * A download that fails, offline for example, is tried again after the next sync that
     * succeeds, once per sync, until it goes through. It runs as long as the caller keeps it: the
     * graph stops it when it closes or goes to the background. The open graph re-reads history
     * every second, so a retry's points show up without reopening it.
     */
    suspend fun syncCloudHistory(sensorId: String) {
        while (true) {
            // Read before the download: a sync that succeeds while it fails counts as a retry.
            val syncsBefore = networkDataSyncInteractor.successfulSyncCount.value
            networkDataSyncInteractor.syncSensorHistory(sensorId)
            if (!networkDataSyncInteractor.isHistorySyncFailed(sensorId)) return
            Timber.d("Cloud history of $sensorId failed, retrying after the next successful sync")
            networkDataSyncInteractor.successfulSyncCount.first { it > syncsBefore }
        }
    }
    private fun buildChartData(sensorId: String, unitType: UnitType, hours: Int): ChartData {
        val history = tagDetailsInteractor.getTagReadings(sensorId, hours)
        val segments = mutableListOf<Segment>()
        var solidValues = mutableListOf<Double>()
        var solidTimestamps = mutableListOf<Long>()

        var firstPoint = true
        var previousTimestamp: Long? = null
        var previousValue: Double? = null

        var minValue = Double.MAX_VALUE
        var maxValue = Double.MIN_VALUE

        for (item in history) {
            val entryValue = getUnitValue(item, unitType)

            if (entryValue == null) {
                continue
            }

            minValue = minValue.fastCoerceAtMost(entryValue)
            maxValue = maxValue.fastCoerceAtLeast(entryValue)

            val timestamp = item.createdAt.time

            if (firstPoint) {
                solidValues += entryValue
                solidTimestamps += timestamp
                firstPoint = false
            } else {

                if (timestamp - (previousTimestamp ?: timestamp) > 60 * 60 * 1000) {
                    if (solidValues.size > 0) {
                        val segmentType = if (solidValues.size == 1) SegmentType.Single else SegmentType.Solid
                        segments.add(
                            Segment(
                                timestamps = solidTimestamps.toList(),
                                values = solidValues.toList(),
                                segmentType = segmentType
                            )
                        )
                    }
                    solidTimestamps = mutableListOf()
                    solidValues = mutableListOf()

                    segments.add(
                        Segment(
                            timestamps = listOf(previousTimestamp ?: timestamp, timestamp),
                            values = listOf(previousValue ?: entryValue, entryValue),
                            segmentType = SegmentType.Dotted
                        )
                    )
                }
                solidValues += entryValue
                solidTimestamps += timestamp

            }

            previousTimestamp = timestamp
            previousValue = entryValue
        }
        if (solidValues.size > 0) {
            val segmentType = if (solidValues.size == 1) SegmentType.Single else SegmentType.Solid
            segments.add(Segment (
                timestamps = solidTimestamps.toList(),
                values = solidValues.toList(),
                segmentType = segmentType
            ))
        }

        return ChartData(
            segments = segments,
            minValue = minValue,
            maxValue = maxValue
        )
    }


    fun getUnitValue(item: TagSensorReading, unitType: UnitType): Double? {
        val entryValue = when (unitType) {
            is TemperatureUnit -> item.temperature?.let { temperature ->
                unitsConverter.getTemperatureValue(temperature, unitType)
            }
            is HumidityUnit -> item.humidity?.let { humidity ->
                unitsConverter.getHumidityValue(humidity, item.temperature, unitType)
            }
            is PressureUnit -> item.pressure?.let { pressure ->
                unitsConverter.getPressureValue(pressure, unitType)
            }
            is BatteryVoltageUnit -> item.voltage
            is Acceleration.GForceX -> item.accelX
            is Acceleration.GForceY -> item.accelY
            is Acceleration.GForceZ -> item.accelZ
            is SignalStrengthUnit -> item.rssi
            is AirQuality -> AQI.getAQI(item.pm25, item.co2).score
            is CO2 -> item.co2
            is VOC -> item.voc
            is NOX -> item.nox
            is PM.PM10 -> item.pm1
            is PM.PM25 -> item.pm25
            is PM.PM40 -> item.pm4
            is PM.PM100 -> item.pm10
            is Luminosity -> item.luminosity
            is SoundAvg -> item.dBaAvg
            is SoundPeak -> item.dBaPeak
            is MovementUnit -> item.movementCounter
            else -> null
        }
        return entryValue?.toDouble()
    }

    fun historyUpdater(sensorId: String): Flow<MutableList<ChartContainer>> =
        flow<MutableList<ChartContainer>> {
            delay(200)
            while (true) {
                val history = tagDetailsInteractor.getTagReadings(sensorId)

                val ruuviTag = tagDetailsInteractor.getTagById(sensorId)


                if (history.isEmpty() || ruuviTag == null) {
                    // Keeps the loading animation up while the first cloud download runs.
                    if (!networkDataSyncInteractor.isHistorySyncInProgress(sensorId)) {
                        emit(mutableListOf<ChartContainer>())
                    }
                    delay(1000)
                    continue
                }

                val from = if (chartViewPeriod.value is Period.All) {
                    history[0].createdAt.time
                } else {
                    Date().time - chartViewPeriod.value.value * 60 * 60 * 1000
                }
                Timber.d("historyUpdater $from")
                val to = Date().time
                val alarms = getActiveAlarms(sensorId)

//            if (history.isEmpty() ||
//                (tempChart?.uiComponent != null && tempChart.uiComponent.highestVisibleX >= (tempChart.uiComponent.data?.xMax ?: Float.MIN_VALUE))) {
//                history = freshHistory

                val displayOrder = ruuviTag.displayOrder.filter { it !is  MovementUnit }
                val datasetsByUnit: Map<UnitType, MutableList<Entry>> = displayOrder.associateWith { mutableListOf<Entry>() }

                history.forEach { item ->

                    val timestamp = (item.createdAt.time - from).toFloat()

                    for (unit in displayOrder) {
                        if (unit is MovementUnit) continue

                        val dataset = datasetsByUnit[unit]
                        dataset?.let {

                            val entryValue = when (unit) {
                                is TemperatureUnit -> item.temperature?.let { temperature ->
                                    unitsConverter.getTemperatureValue(temperature, unit)
                                }
                                is HumidityUnit -> item.humidity?.let { humidity ->
                                    unitsConverter.getHumidityValue(humidity, item.temperature, unit)
                                }
                                is PressureUnit -> item.pressure?.let { pressure ->
                                    unitsConverter.getPressureValue(pressure, unit)
                                }
                                is BatteryVoltageUnit -> item.voltage
                                is Acceleration.GForceX -> item.accelX
                                is Acceleration.GForceY -> item.accelY
                                is Acceleration.GForceZ -> item.accelZ
                                is SignalStrengthUnit -> item.rssi
                                is AirQuality -> AQI.getAQI(item.pm25, item.co2).score
                                is CO2 -> item.co2
                                is VOC -> item.voc
                                is NOX -> item.nox
                                is PM.PM10 -> item.pm1
                                is PM.PM25 -> item.pm25
                                is PM.PM40 -> item.pm4
                                is PM.PM100 -> item.pm10
                                is Luminosity -> item.luminosity
                                is SoundAvg -> item.dBaAvg
                                is SoundPeak -> item.dBaPeak
                                else -> null
                            }

                            if (entryValue != null) {
                                dataset.add(Entry(timestamp, entryValue.toFloat()))
                            }

                        }
                    }
                }

                val chartContainers = mutableListOf<ChartContainer>()

                for (unit in displayOrder) {
                    val dataset = datasetsByUnit[unit]

                    if (!dataset.isNullOrEmpty()) {
                        val alarmLimit = when (unit) {
                            is TemperatureUnit -> alarms.firstOrNull{ it -> it.alarmType == AlarmType.TEMPERATURE }?.let {
                                unitsConverter.getTemperatureValue(it.min, unit) to unitsConverter.getTemperatureValue(it.max, unit)
                            }
                            is HumidityUnit.Relative -> alarms.firstOrNull { it.alarmType == AlarmType.HUMIDITY }
                                ?.let { it.min to it.max }
                            is HumidityUnit.Absolute -> alarms.firstOrNull { it.alarmType == AlarmType.ABSOLUTE_HUMIDITY }
                                ?.let { it.min to it.max }
                            is HumidityUnit.DewPoint -> alarms.firstOrNull { it.alarmType == AlarmType.DEW_POINT }
                                ?.let {
                                    unitsConverter.getTemperatureValue(it.min) to unitsConverter.getTemperatureValue(it.max)
                                }
                            is PressureUnit -> alarms.firstOrNull { it.alarmType == AlarmType.PRESSURE }
                                ?.let {
                                    unitsConverter.getPressureValue(it.min, unit) to unitsConverter.getPressureValue(it.max, unit)
                                }
                            is CO2 -> alarms.firstOrNull { it.alarmType == AlarmType.CO2 }
                                ?.let { it.min to it.max }
                            is VOC -> alarms.firstOrNull { it.alarmType == AlarmType.VOC }
                                ?.let { it.min to it.max }
                            is NOX -> alarms.firstOrNull { it.alarmType == AlarmType.NOX }
                                ?.let { it.min to it.max }
                            is PM.PM10 -> alarms.firstOrNull { it.alarmType == AlarmType.PM10 }
                                ?.let { it.min to it.max }
                            is PM.PM25 -> alarms.firstOrNull { it.alarmType == AlarmType.PM25 }
                                ?.let { it.min to it.max }
                            is PM.PM40 -> alarms.firstOrNull { it.alarmType == AlarmType.PM40 }
                                ?.let { it.min to it.max }
                            is PM.PM100 -> alarms.firstOrNull { it.alarmType == AlarmType.PM100 }
                                ?.let { it.min to it.max }
                            is Luminosity -> alarms.firstOrNull { it.alarmType == AlarmType.LUMINOSITY }
                                ?.let { it.min to it.max }
                            is SoundAvg -> alarms.firstOrNull { it.alarmType == AlarmType.SOUND }
                                ?.let { it.min to it.max }
                            is SignalStrengthUnit -> alarms.firstOrNull { it.alarmType == AlarmType.RSSI }
                                ?.let { it.min to it.max }
                            is AirQuality -> alarms.firstOrNull { it.alarmType == AlarmType.AQI }
                                ?.let { it.min to it.max }
                            is BatteryVoltageUnit -> alarms.firstOrNull { it.alarmType == AlarmType.BATTERY_VOLTAGE }
                                ?.let { it.min to it.max }
                            else -> null
                        }

                        chartContainers.add(
                            ChartContainer(
                                unitType = unit,
                                data = dataset,
                                limits = alarmLimit,
                                from = from,
                                to = to,
                                uiComponent = null
                            )
                        )
                    }
                }

                emit(chartContainers)
                Timber.d("historyUpdater emited ${chartContainers.size} containers")
                delay(1000)
            }
        }.flowOn(Dispatchers.IO)

    fun getChartCleared(sensorId: String):Flow<String> = chartCleared.filter { it == sensorId }

    fun changeShowChartStats() {
        preferencesRepository.setShowChartStats(!preferencesRepository.getShowChartStats())
        _showChartStats.value = preferencesRepository.getShowChartStats()
    }

    fun scrollToChart(type: UnitType) {
        viewModelScope.launch {
            _scrollToChartEvent.send(type)
        }
    }

    fun increaseChartSize() {
        val nextLevel = when (preferencesRepository.getChartSizeLevel()) {
            PreferencesRepository.CHART_SIZE_LEVEL_NORMAL -> PreferencesRepository.CHART_SIZE_LEVEL_INCREASED
            PreferencesRepository.CHART_SIZE_LEVEL_INCREASED -> PreferencesRepository.CHART_SIZE_LEVEL_MAX
            else -> PreferencesRepository.CHART_SIZE_LEVEL_MAX
        }
        preferencesRepository.setChartSizeLevel(nextLevel)
        _chartSizeLevel.value = nextLevel
    }

    fun decreaseChartSize() {
        val nextLevel = when (preferencesRepository.getChartSizeLevel()) {
            PreferencesRepository.CHART_SIZE_LEVEL_MAX -> PreferencesRepository.CHART_SIZE_LEVEL_INCREASED
            PreferencesRepository.CHART_SIZE_LEVEL_INCREASED -> PreferencesRepository.CHART_SIZE_LEVEL_NORMAL
            else -> PreferencesRepository.CHART_SIZE_LEVEL_NORMAL
        }
        preferencesRepository.setChartSizeLevel(nextLevel)
        _chartSizeLevel.value = nextLevel
    }

    fun getGattEvents(sensorId: String): Flow<SyncStatus> = flow{
        gattInteractor.getSyncStatusFlow(sensorId).filterNotNull().collect{ status ->
            Timber.d("getGattEvents sensor $sensorId $status")
            status.let { gattStatus ->
                if (gattStatus.sensorId == sensorId) {
                    when (gattStatus.syncProgress) {
                        SyncProgress.STILL, SyncProgress.DONE -> {
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = UiText.EmptyString,
                                    manualSync = gattStatus.manualSync
                                )
                            )
                        }

                        SyncProgress.NOT_SUPPORTED, SyncProgress.NOT_FOUND,
                        SyncProgress.ERROR, SyncProgress.DISCONNECTED -> {
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = UiText.EmptyString,
                                    manualSync = gattStatus.manualSync
                                )
                            )
                            resetGattStatus(sensorId, gattStatus.sessionId)
                        }

                        SyncProgress.CONNECTING -> {
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = UiText.StringResource(R.string.connecting),
                                    manualSync = gattStatus.manualSync
                                )
                            )
                        }

                        SyncProgress.CONNECTED, SyncProgress.READING_INFO -> {
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = UiText.StringResource(R.string.connected_reading_info),
                                    manualSync = gattStatus.manualSync
                                )
                            )
                        }

                        SyncProgress.READING_DATA -> {
                            val message = if (gattStatus.syncedDataPoints > 0) {
                                UiText.StringResourceWithArgs(R.string.reading_history_x, arrayOf(gattStatus.syncedDataPoints))
                            } else {
                                UiText.StringResource(R.string.reading_history)
                            }
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = message,
                                    manualSync = gattStatus.manualSync
                                )
                            )
                        }

                        SyncProgress.SAVING_DATA -> {
                            val message = if (gattStatus.readDataSize > 0) {
                                UiText.StringResourceWithArgs(R.string.data_points_read, arrayOf(gattStatus.readDataSize))
                            } else {
                                UiText.StringResource(R.string.no_new_data_points)
                            }
                            emit(
                                SyncStatus(
                                    sensorId = gattStatus.sensorId,
                                    syncProgress = gattStatus.syncProgress,
                                    syncInProgress = gattStatus.syncProgress.syncInProgress,
                                    statusMessage = message,
                                    manualSync = gattStatus.manualSync
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    fun disconnectGatt(sensorId: String) {
        gattInteractor.disconnect(sensorId)
    }

    fun resetGattStatus(sensorId: String, sessionId: Long? = null) {
        gattInteractor.resetGattStatus(sensorId, sessionId)
    }

    fun syncGatt(sensorId: String, manual: Boolean = true) {
        if (isGattSyncInProgress(sensorId)) {
            Timber.d("Ignoring duplicate GATT download for $sensorId")
            return
        }
        val sensor = tagDetailsInteractor.getTagById(sensorId)
        sensor?.let { sensor ->
            var syncFrom = sensor.lastSync
            val historyLength = Date(Date().time - 1000 * 60 * 60 * 24 * GlobalSettings.historyLengthDays)
            if (syncFrom == null || syncFrom.before(historyLength)) {
                syncFrom = historyLength
            }
            Timber.d("sync logs from: %s", syncFrom)
            if (gattInteractor.readLogs(sensorId, syncFrom, manualSync = manual)) {
                if (!manual) {
                    preferencesRepository.setLastAutomaticGattSyncAttempt(
                        sensorId,
                        System.currentTimeMillis()
                    )
                }
            }
        }
    }

    fun isGattSyncInProgress(sensorId: String? = null): Boolean =
        gattInteractor.isSyncInProgress(sensorId)

    fun autoSyncGattHistory(sensor: RuuviTag, selected: Boolean) {
        if (selected && sensor.isAir() && !sensor.networkSensor) {
            if (isGattSyncInProgress(sensor.id)) return

            val lastSyncTime = sensor.lastSync?.time ?: 0L
            val lastAttemptTime = preferencesRepository.getLastAutomaticGattSyncAttempt(sensor.id)
            val latestTime = maxOf(lastSyncTime, lastAttemptTime)
            val currentTime = System.currentTimeMillis()

            if (currentTime - latestTime >= AUTO_SYNC_COOLDOWN_MS) {
                syncGatt(sensor.id, manual = false)
            }
        }
    }

    fun setViewPeriod(periodDays: Int) {
        appSettingsInteractor.setGraphViewPeriod(periodDays)
        _chartViewPeriod.value = Period.getInstance(periodDays)
    }

    fun exportToCsv(sensorId: String): Uri? = csvExporter.toCsv(sensorId)

    fun exportToXlsx(sensorId: String): Uri? = xlsxExporter.exportToXlsx(sensorId)

    private fun getGraphViewPeriod() = Period.getInstance(appSettingsInteractor.getGraphViewPeriod())

    fun shouldSkipGattSyncDialog() = preferencesRepository.getDontShowGattSync()

    fun removeTagData(sensorId: String) {
        sensorHistoryRepository.removeForSensor(sensorId)
        tagDetailsInteractor.clearLastSync(sensorId)
        preferencesRepository.clearLastAutomaticGattSyncAttempt(sensorId)
        viewModelScope.launch {
            _chartCleared.emit(sensorId)
        }
    }

    fun refreshStatus() {
        Timber.d("refreshStatus")
        _chartViewPeriod.value = getGraphViewPeriod()
    }

    fun dontShowGattSyncDescription() {
        preferencesRepository.setDontShowGattSync(true)
    }

    fun getNfcScanResponse(scanInfo: SensorNfсScanInfo) = nfcResultInteractor.getNfcScanResponse(scanInfo)

    fun addSensor(sensorId: String) {
        tagInteractor.makeSensorFavorite(sensorId)
    }

    fun getActiveAlarms(sensorId: String) = alarmRepository.getActiveAlarms(sensorId)

    fun saveSelected(sensorId: String) {
        _selectedSensor.value = sensorId
    }

    companion object {
        private const val AUTO_SYNC_COOLDOWN_MS = 5 * 60 * 1000L
    }

}

data class SensorCardViewModelArguments(
    val sensorId: String? = null,
)

data class SyncStatus (
    val sensorId: String,
    val syncProgress: SyncProgress = SyncProgress.STILL,
    val syncInProgress: Boolean,
    val statusMessage: UiText,
    val manualSync: Boolean = false,
)
