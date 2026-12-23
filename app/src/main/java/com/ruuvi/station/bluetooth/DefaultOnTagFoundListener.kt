package com.ruuvi.station.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import com.ruuvi.station.alarm.domain.AlarmCheckInteractor
import com.ruuvi.station.app.preferences.GlobalSettings
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.contract.FoundRuuviTag
import com.ruuvi.station.bluetooth.contract.IRuuviTagScanner
import com.ruuvi.station.bluetooth.domain.AutomaticGattSyncInteractor
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.RuuviTagEntity
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.database.tables.isAir
import com.ruuvi.station.dataforwarding.domain.DataForwardingSender
import com.ruuvi.station.util.extensions.logData
import com.ruuvi.station.widgets.update.WidgetRefreshScheduler
import kotlinx.coroutines.*
import timber.log.Timber
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

@Suppress("NAME_SHADOWING")
class DefaultOnTagFoundListener(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val dataForwardingSender: DataForwardingSender,
    private val repository: TagRepository,
    private val alarmCheckInteractor: AlarmCheckInteractor,
    private val sensorSettingsRepository: SensorSettingsRepository,
    private val sensorHistoryRepository: SensorHistoryRepository,
    private val automaticGattSyncInteractor: AutomaticGattSyncInteractor,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
    private val persistReading: (TagSensorReading) -> Unit = { it.save() },
    private val refreshWidgets: (Context, String) -> Unit = { context, sensorId ->
        WidgetRefreshScheduler.enqueueSimpleRefreshForSensor(context, sensorId)
        WidgetRefreshScheduler.enqueueComplexRefreshForSensor(context, sensorId)
    },
) : IRuuviTagScanner.OnTagFoundListener {

    @Volatile
    var isForeground = false

    private val lastLogged = ConcurrentHashMap<String, Long>()
    private var lastCleanedDate: Long = currentTimeMillis()

    @Volatile
    private var extendedAdvertisingSupported: Boolean? = null

    override fun onTagFound(tag: FoundRuuviTag) {
        if (tag.dataFormat in legacyAirDataformats && supportsExtendedAdvertising()) return
        Timber.d("onTagFound: ${tag.logData()}")
        saveReading(RuuviTagEntity(tag))
        cleanUpOldData()
    }

    private fun saveReading(ruuviTag: RuuviTagEntity) {
        Timber.d("saveReading for tag(${ruuviTag.id})")
        val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Timber.e(throwable, "Error while saving advertisement")
        }
        (ioScope + coroutineExceptionHandler).launch {
            ruuviTag.id?.let { sensorId ->
                if (shouldDropAdvertisement(ruuviTag)) return@launch
                val dbTag = repository.getTagById(sensorId)
                if (dbTag != null) {
                    dbTag.preserveData(ruuviTag)
                    val sensorSettings = sensorSettingsRepository.getSensorSettings(sensorId)
                    try {
                        if (!shouldSkipForCloudMode(sensorSettings)) {
                            repository.updateTag(ruuviTag)
                            if (sensorSettings != null) {
                                processFavoriteReading(sensorId, ruuviTag, sensorSettings)
                            }
                            sensorSettings?.let {
                                alarmCheckInteractor.checkAlarmsForSensor(ruuviTag, sensorSettings)
                            }
                        } else if (sensorSettings != null) {
                            // The cloud never evaluates alerts without a cloud code, so the app
                            // checks them on this reading even in cloud mode.
                            alarmCheckInteractor.checkAlarmsForSensor(ruuviTag, sensorSettings, localOnly = true)
                        }
                    } finally {
                        if (isForeground && sensorSettings != null) {
                            automaticGattSyncInteractor.syncIfEligible(
                                sensorId = sensorId,
                                lastSync = sensorSettings.lastSync,
                                isAir = ruuviTag.isAir(),
                                networkSensor = sensorSettings.networkSensor,
                            )
                        }
                    }
                } else {
                    ruuviTag.updateAt = Date(currentTimeMillis())
                    repository.saveTag(ruuviTag)
                }
            }
        }
    }

    private fun processFavoriteReading(
        sensorId: String,
        ruuviTag: RuuviTagEntity,
        sensorSettings: SensorSettings,
    ) {
        // Legacy Air packets only reach this point on phones without extended advertising,
        // where they are the only data available.
        val legacyAirReading = ruuviTag.dataFormat in legacyAirDataformats
        if (!shouldSaveReading(sensorId)) return

        if (!legacyAirReading) {
            persistReading(TagSensorReading(ruuviTag))
        }
        dataForwardingSender.sendData(ruuviTag, sensorSettings)
        if (!legacyAirReading) {
            refreshWidgets(context, sensorId)
        }
    }

    private fun shouldSaveReading(sensorId: String): Boolean {
        val interval = if (isForeground) {
            DATA_LOG_INTERVAL
        } else {
            preferencesRepository.getBackgroundScanInterval()
        }
        Timber.d("saveFavoriteReading (interval = $interval)")
        val now = currentTimeMillis()
        val loggingThreshold = now - interval.toLong() * 1_000L
        val lastLoggedDate = lastLogged[sensorId]
        val shouldSave = lastLoggedDate == null || lastLoggedDate < loggingThreshold
        if (shouldSave) lastLogged[sensorId] = now
        return shouldSave
    }

    private fun cleanUpOldData() {
        val now = currentTimeMillis()
        val cleaningThreshold = now - CLEANUP_INTERVAL_MILLIS
        if (lastCleanedDate < cleaningThreshold) {
            Timber.d("Cleaning DB from old tag readings")
            sensorHistoryRepository.removeOlderThan(GlobalSettings.historyLengthHours)
            lastCleanedDate = now
        }
    }

    private fun shouldSkipForCloudMode(sensorSettings: SensorSettings?): Boolean {
        return preferencesRepository.signedIn() &&
            preferencesRepository.isCloudModeEnabled() &&
            sensorSettings?.networkSensor == true &&
            sensorSettings.networkLastSync != null
    }

    // Android reports no extended support while Bluetooth is off, so only an answer read
    // with Bluetooth on is cached; BLUETOOTH is declared up to API 30 and not needed after.
    @SuppressLint("MissingPermission")
    private fun supportsExtendedAdvertising(): Boolean {
        extendedAdvertisingSupported?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            extendedAdvertisingSupported = false
            return false
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
        if (!adapter.isEnabled) return false
        return adapter.isLeExtendedAdvertisingSupported.also { extendedAdvertisingSupported = it }
    }

    private fun shouldDropAdvertisement(ruuviTag: RuuviTagEntity): Boolean {
        val rssiFail = ruuviTag.rssi > 0
        val pmFail = ruuviTag.isAir() && ruuviTag.pm1 != null && ruuviTag.pm25 != null
                && ruuviTag.pm4 != null && ruuviTag.pm10 != null && (
                        (ruuviTag.pm1 ?: 0.0) > (ruuviTag.pm25 ?: 0.0) ||
                        (ruuviTag.pm25 ?: 0.0) > (ruuviTag.pm4 ?: 0.0) ||
                        (ruuviTag.pm4 ?: 0.0) > (ruuviTag.pm10 ?: 0.0))
        return rssiFail || pmFail
    }

    companion object {
        private const val DATA_LOG_INTERVAL = 0
        private const val CLEANUP_INTERVAL_MILLIS = 10 * 60 * 1_000L
        val legacyAirDataformats = setOf(0xF0, 0x06)
    }
}