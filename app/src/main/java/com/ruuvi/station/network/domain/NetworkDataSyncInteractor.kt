package com.ruuvi.station.network.domain

import com.ruuvi.station.history.HistoryAllowanceUpdates
import android.net.Uri
import com.ruuvi.station.app.preferences.GlobalSettings
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.BluetoothLibrary
import com.ruuvi.station.bluetooth.DefaultOnTagFoundListener.Companion.legacyAirDataformats
import com.ruuvi.station.bluetooth.contract.FoundRuuviTag
import com.ruuvi.station.calibration.domain.CalibrationInteractor
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.domain.TagRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.SensorSettings_Table
import com.raizlabs.android.dbflow.sql.language.SQLite
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.database.tables.isAir
import com.ruuvi.station.firebase.domain.FirebaseInteractor
import com.ruuvi.station.firebase.domain.PushRegisterInteractor
import com.ruuvi.station.image.ImageInteractor
import com.ruuvi.station.image.ImageSource
import com.ruuvi.station.network.data.NetworkSyncEvent
import com.ruuvi.station.network.data.request.GetSensorDataRequest
import com.ruuvi.station.network.data.request.SensorDataMode
import com.ruuvi.station.network.data.request.SensorDenseRequest
import com.ruuvi.station.network.data.request.SortMode
import com.ruuvi.station.network.data.response.*
import com.ruuvi.station.tagsettings.domain.TagSettingsInteractor
import com.ruuvi.station.util.extensions.diffGreaterThan
import com.ruuvi.station.util.extensions.toBooleanExtra
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import androidx.core.net.toUri

class NetworkDataSyncInteractor (
    private val preferencesRepository: PreferencesRepository,
    private val tagRepository: TagRepository,
    private val networkInteractor: RuuviNetworkInteractor,
    private val imageInteractor: ImageInteractor,
    private val sensorSettingsRepository: SensorSettingsRepository,
    private val sensorHistoryRepository: SensorHistoryRepository,
    private val networkRequestExecutor: NetworkRequestExecutor,
    private val networkApplicationSettings: NetworkApplicationSettings,
    private val networkAlertsSyncInteractor: NetworkAlertsSyncInteractor,
    private val calibrationInteractor: CalibrationInteractor,
    private val firebaseInteractor: FirebaseInteractor,
    private val tagSettingsInteractor: TagSettingsInteractor,
    private val pushRegisterInteractor: PushRegisterInteractor,
    private val networkShareListInteractor: NetworkShareListInteractor,
    private val subscriptionInfoSyncInteractor: SubscriptionInfoSyncInteractor,
    // Passed in so tests can replace these static calls: they run on Dispatchers.IO.
    private val decodeMeasurement: (sensorId: String, data: String, rssi: Int) -> FoundRuuviTag =
        BluetoothLibrary::decode,
    private val fileUri: (File) -> String = { Uri.fromFile(it).toString() },
    private val progressiveHistory: com.ruuvi.station.history.ProgressiveHistoryRepository? = null,
    private val historyWork: com.ruuvi.station.history.HistoryWorkCoordinator = com.ruuvi.station.history.HistoryWorkCoordinator.shared,
) {
    @Volatile
    private var syncJob: Job = Job().also { it.complete() }

    // Sensors whose plan includes cloud history, from the latest sync; null until a sync succeeds.
    @Volatile
    private var cloudHistorySensorIds: Set<String>? = null
    private val historySyncJobs = ConcurrentHashMap<String, Job>()
    // How many syncSensorHistory calls have not returned, by sensor: one that waits for the first
    // sync has no job yet, but its download may still follow.
    private val historySyncRequests = ConcurrentHashMap<String, Int>()
    private val _historySyncSensorIds = MutableStateFlow<Set<String>>(emptySet())

    /** Sensors whose cloud history is downloading: an open graph shows the header spinner for it. */
    val historySyncSensorIds: StateFlow<Set<String>> = _historySyncSensorIds
    // Sensors whose latest history download failed: an open graph retries it after a sync succeeds.
    private val failedHistorySyncs: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _successfulSyncCount = MutableStateFlow(0L)

    /** How many syncs have succeeded: a rise means the cloud can be reached again. */
    val successfulSyncCount: StateFlow<Long> = _successfulSyncCount

    @Volatile
    private var autoRefreshJob: Job? = null

    private val _syncEvents = MutableSharedFlow<NetworkSyncEvent>(
        replay = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val syncEvents: SharedFlow<NetworkSyncEvent> = _syncEvents

    var lastResult: NetworkSyncEvent? = null

    private val syncInProgress = MutableStateFlow<Boolean> (false)
    val syncInProgressFlow: StateFlow<Boolean> = syncInProgress

    fun startAutoRefresh() {
        Timber.d("startAutoRefresh isSignedIn = ${networkInteractor.signedIn}")
        if (autoRefreshJob != null && autoRefreshJob?.isActive == true) {
            Timber.d("Already in auto refresh mode")
            return
        }

        autoRefreshJob = CoroutineScope(IO).launch {
            if (networkInteractor.signedIn) {
                pushRegisterInteractor.checkAndRegisterDeviceToken()
                syncNetworkData()
            }
            delay(10000)
            while (true) {
                val lastSync = preferencesRepository.getLastSyncDate()
                Timber.d("Cloud auto refresh another round. Last sync ${Date(lastSync)}")
                if (Date(lastSync).diffGreaterThan(60000)) {
                    pushRegisterInteractor.checkAndRegisterDeviceToken()
                    if (networkInteractor.signedIn) {
                        Timber.d("Do actual sync")
                        syncNetworkData()
                    }
                }
                if (lastResult is NetworkSyncEvent.Error) {
                    delay(60000)
                }
                delay(10000)
            }
        }
    }

    fun stopAutoRefresh() {
        Timber.d("stopAutoRefresh")
        autoRefreshJob?.cancel()
    }

    fun syncNetworkData(): Job {
        if (syncJob.isActive == true) {
            Timber.d("Already in sync mode")
            return syncJob
        }

        val userEmail = networkInteractor.getEmail()
        if (userEmail.isNullOrEmpty() || !networkInteractor.signedIn) {
            Timber.d("Not signed in")
            return syncJob
        }

        val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            Timber.e(throwable, "NetworkSync Exception")
        }

        setSyncInProgress(true)
        syncJob = CoroutineScope(IO + coroutineExceptionHandler).launch() {
            val allowanceRequest = HistoryAllowanceUpdates.begin()
            try {
                Timber.d("Sync job started")
                sendSyncEvent(NetworkSyncEvent.InProgress)
                networkApplicationSettings.uploadChangedAppLanguage()
                Timber.d("executeScheduledRequests")
                networkRequestExecutor.executeScheduledRequests()

                syncCloudSettings()

                Timber.d("get getSensorDenseLastData")
                val sensorsRequest = SensorDenseRequest(
                    sensor = null,
                    measurements = true,
                    alerts = true,
                    settings = true,
                    sharedToOthers = true,
                    sharedToMe = true
                )

                val sensorsInfo = networkInteractor.getSensorDenseLastData(sensorsRequest)
                Timber.d("sensorsInfo = $sensorsInfo")
                if (sensorsInfo?.isError() == true || sensorsInfo?.data == null) {
                    val event = when (sensorsInfo?.code) {
                        NetworkResponseLocalizer.ER_UNAUTHORIZED -> NetworkSyncEvent.Unauthorised
                        else -> NetworkSyncEvent.Error(sensorsInfo?.error ?: "Unknown error")
                    }
                    sendSyncEvent(event)
                    lastResult = NetworkSyncEvent.Error(sensorsInfo?.error ?: "Unknown error")
                    return@launch
                }

                val benchUpdate1 = Date()
                Timber.d("updateSensors")
                val sensorForBackgroundUpdate = updateSensors(sensorsInfo.data, allowanceRequest)
                HistoryAllowanceUpdates.withLock { updateSensorSettings(sensorsInfo.data) }
                sensorHistoryRepository.schedulePruning(progressiveHistory?.pruningMillis())
                progressiveHistory?.schedulePruning()
                sendSyncEvent(NetworkSyncEvent.SensorsSynced)
                firebaseInteractor.logSync(userEmail, sensorsInfo.data)
                val benchUpdate2 = Date()
                Timber.d("benchmark-updateTags-finish - ${benchUpdate2.time - benchUpdate1.time} ms")
                // History is downloaded per sensor when its graph opens: see syncSensorHistory.
                // As on iOS, only for sensors that have a latest measurement.
                cloudHistorySensorIds = sensorsInfo.data.sensors
                    .filter { (it.subscription.historyDays ?: 0) > 0 && it.measurements.isNotEmpty() }
                    .map { it.sensor }
                    .toSet()
                if (networkInteractor.signedIn) {
                    sendSyncEvent(NetworkSyncEvent.Success)
                    lastResult = NetworkSyncEvent.Success
                    preferencesRepository.setLastSyncDate(Date().time)
                    _successfulSyncCount.update { it + 1 }
                }
                updateBackgrounds(sensorForBackgroundUpdate)
                networkAlertsSyncInteractor.updateAlertsFromNetwork(sensorsInfo)
                networkShareListInteractor.updateSharingInfo(sensorsInfo)
                networkRequestExecutor.executeScheduledRequests()
            }
            catch (exception: Exception) {
                exception.message?.let { message ->
                    sendSyncEvent(NetworkSyncEvent.Error(message))
                    lastResult = NetworkSyncEvent.Error(message)
                }
            } finally {
                allowanceRequest.close()
                sendSyncEvent(NetworkSyncEvent.Idle)
                setSyncInProgress(false)
            }
        }
        return syncJob
    }

    private suspend fun syncCloudSettings() {
        subscriptionInfoSyncInteractor.syncSubscriptionInfo()

        if (!networkRequestExecutor.anySettingsRequests()) {
            Timber.d("updateSettingsFromNetwork")
            networkApplicationSettings.updateSettingsFromNetwork()
        }
    }

    /**
     * Downloads the cloud history of one sensor, from where the local history ends, up to
     * [GlobalSettings.historyLengthDays] back. Called when the sensor's graph opens, as on iOS, so
     * history is not downloaded for sensors nobody looks at. A call while a download for the same
     * sensor runs waits for that download instead of starting another.
     *
     * Whether it failed, and is worth trying again once the cloud can be reached, is told by
     * [isHistorySyncFailed].
     *
     * @return true if the sensor has cloud history, so the caller should read local history again.
     */
    suspend fun syncSensorHistory(sensorId: String): Boolean {
        historySyncRequests.merge(sensorId, 1, Int::plus)
        try {
            return downloadSensorHistory(sensorId)
        } finally {
            historySyncRequests.computeIfPresent(sensorId) { _, count -> (count - 1).takeIf { it > 0 } }
        }
    }

    private suspend fun downloadSensorHistory(sensorId: String): Boolean {
        if (!networkInteractor.signedIn) {
            failedHistorySyncs.remove(sensorId)
            return false
        }
        // A graph opened right after a cold start, from a notification for example, comes before
        // the first sync, which tells which sensors have cloud history. Starts it, or joins it.
        if (cloudHistorySensorIds == null) syncNetworkData().join()
        if (cloudHistorySensorIds == null) {
            // That sync failed, offline for example: whether the sensor has cloud history is not
            // known yet, so it counts as a failed download.
            failedHistorySyncs.add(sensorId)
            return false
        }
        if (cloudHistorySensorIds?.contains(sensorId) != true) {
            failedHistorySyncs.remove(sensorId)
            return false
        }

        // The set is checked again inside compute: removeSensor drops the sensor from it before it
        // takes the job out of the map, so a download cannot start between that and the delete.
        val job = historySyncJobs.compute(sensorId) { _, running ->
            running?.takeIf { it.isActive }
                ?: if (cloudHistorySensorIds?.contains(sensorId) != true) {
                    null
                } else {
                    CoroutineScope(IO + historySyncExceptionHandler).launch {
                        Timber.d("benchmark-syncSensorHistory-$sensorId-start")
                        val start = Date()
                        try {
                            syncSensorDataForPeriod(sensorId, GlobalSettings.historyLengthHours)
                            failedHistorySyncs.remove(sensorId)
                        } catch (e: CancellationException) {
                            // Stopped by sign out or by removing the sensor: nothing to retry.
                            throw e
                        } catch (e: Exception) {
                            Timber.e(e, "Sensor history sync failed $sensorId")
                            failedHistorySyncs.add(sensorId)
                        }
                        Timber.d("benchmark-syncSensorHistory-$sensorId-finish - ${Date().time - start.time} ms")
                    }.also { it.invokeOnCompletion { publishHistorySyncs() } }
                }
        } ?: return false
        publishHistorySyncs()
        job.join()
        return true
    }

    /** Deletes a sensor the cloud no longer lists, after [stopHistorySync]. */
    private suspend fun removeSensor(sensorId: String) {
        stopHistorySync(sensorId)
        tagRepository.deleteSensorAndRelatives(sensorId)
    }

    /**
     * Stops the sensor's history download, and waits for it, before the sensor is deleted: a page
     * arriving after the delete would otherwise add its readings back, and create the sensor's
     * settings again through updateNetworkHistoryLastSync. No download starts for the sensor
     * afterwards, until a sync lists it as a cloud history sensor again.
     */
    suspend fun stopHistorySync(sensorId: String) {
        cloudHistorySensorIds = cloudHistorySensorIds?.minus(sensorId)
        historySyncJobs.remove(sensorId)?.cancelAndJoin()
        publishHistorySyncs()
        failedHistorySyncs.remove(sensorId)
    }

    /**
     * Publishes the sensors whose download has not ended, read from the jobs as they are now. It
     * runs after every change, under a lock, so the last value published has seen them all: a job
     * that ends before compute stores it is dropped by the call that follows compute.
     */
    private fun publishHistorySyncs() {
        synchronized(_historySyncSensorIds) {
            _historySyncSensorIds.value = historySyncJobs.filterValues { !it.isCompleted }.keys.toSet()
        }
    }

    /**
     * True while a [syncSensorHistory] call for the sensor has not returned, the wait for the first
     * sync included, or its download runs: until then the graph cannot tell whether history comes.
     */
    fun isHistorySyncInProgress(sensorId: String): Boolean =
        historySyncRequests.containsKey(sensorId) || historySyncJobs[sensorId]?.isActive == true

    /** True if the sensor's latest history download failed before it reached the newest point. */
    fun isHistorySyncFailed(sensorId: String): Boolean = sensorId in failedHistorySyncs
    private val historySyncExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Timber.e(throwable, "Sensor history sync exception")
    }

    suspend fun syncSensorDataForPeriod(sensorId: String, period: Int) {
        Timber.d("Synchronizing... $sensorId")

        val sensorSettings = sensorSettingsRepository.getSensorSettings(sensorId)

        if (sensorSettings != null) {
            val calendar = Calendar.getInstance()
            calendar.time = Date()
            calendar.add(Calendar.HOUR, -period)

            var since = calendar.time
            val lastSync = sensorSettings.networkHistoryLastSync ?: Date(Long.MIN_VALUE)
            if (lastSync > since) {
                calendar.time = lastSync
                calendar.add(Calendar.SECOND, 1)
                since = calendar.time
            }

            // if we have data for recent minute - skipping update
            if (!since.diffGreaterThan(60*1000)) return

            val start = Date()
            var pages = 0
            var points = 0
            var saveMillis = 0L

            // Each page is saved while the next one downloads, so the database work overlaps the
            // network wait instead of following it. Saving page by page also moves the history
            // watermark forward as it goes: a download stopped halfway resumes where it ended.
            coroutineScope {
                val firstSince = since
                var nextPage: Deferred<GetSensorDataResponse?>? =
                    async { getSince(sensorId, firstSince, HISTORY_PAGE_SIZE) }
                while (nextPage != null) {
                    val result = nextPage.await()
                    nextPage = null
                    pages++
                    // Pages saved before stay: the retry resumes from the watermark they moved.
                    if (result == null || result.isError()) {
                        throw HistoryDownloadException("History page failed for $sensorId: ${result?.error}")
                    }
                    if ((result.data?.total ?: 0) <= 0) break
                    val data = result.data?.measurements
                    if (data.isNullOrEmpty()) break

                    val maxTimestamp = data.maxOf { it.timestamp } + 1
                    since = Date(maxTimestamp * 1000)
                    if (since.diffGreaterThan(60 * 1000) && data.size > 1) {
                        val pageSince = since
                        nextPage = async { getSince(sensorId, pageSince, HISTORY_PAGE_SIZE) }
                    }

                    // Saving does not suspend, so it would not notice a cancel: a page that
                    // arrives after the sensor was removed is dropped here.
                    ensureActive()
                    val saveStart = Date()
                    points += saveSensorHistory(sensorSettings, data)
                    saveMillis += Date().time - saveStart.time
                }
            }
            Timber.d("benchmark-syncSensorDataForPeriod-finish $sensorId pages $pages, points $points - ${Date().time - start.time} ms, of which saving $saveMillis ms")
        }
    }

    private suspend fun sendSyncEvent(event: NetworkSyncEvent) {
        Timber.d("SyncEvent = $event")
        CoroutineScope(IO).launch() {
            _syncEvents.emit(event)
        }
    }

    private fun setSyncInProgress(status: Boolean) {
        Timber.d("SyncInProgress = $status")
        syncInProgress.value = status
    }

    private fun saveSensorHistory(sensorSettings: SensorSettings, measurements: List<SensorDataMeasurementResponse>): Int {
        val sensorId = sensorSettings.id
        val list = measurements.mapNotNull { measurement ->
            preparePoint(sensorSettings, measurement)
        }.filter { it.dataFormat !in legacyAirDataformats }

        val newestPoint = list.maxByOrNull { it.createdAt }

        if (list.isNotEmpty() && newestPoint != null) {
            sensorHistoryRepository.bulkInsert(sensorId, list)
            sensorSettingsRepository.updateNetworkHistoryLastSync(sensorId, newestPoint.createdAt)
            return list.size
        }
        return 0
    }

    private fun preparePoint(sensorSettings: SensorSettings, measurement: SensorDataMeasurementResponse): TagSensorReading? {
        return try {
            if (measurement.data.isNotEmpty()) {
                val reading = TagSensorReading(
                    decodeMeasurement(sensorSettings.id, measurement.data, measurement.rssi),
                    Date(measurement.timestamp * 1000)
                )
                reading
            } else {
                null
            }
        }
        catch (e: Exception) {
            Timber.e(e, "NetworkData: ${sensorSettings.id} measurement = $measurement")
            null
        }
    }

    private suspend fun updateSensors(userInfoData: SensorsDenseResponseBody, allowanceRequest: HistoryAllowanceUpdates.Request): List<SensorsDenseInfo> {
        val sensorsResult = mutableListOf<SensorsDenseInfo>()
        userInfoData.sensors.forEach { sensor ->
            // No suspension while these whole-row metadata writes and the allowance publish.
            val (sensorSettings, shouldUpload) = allowanceRequest.apply(sensor.sensor) { fresh ->
                applyCloudMetadata(sensor, fresh, sensorsResult)
            }
            if (shouldUpload) networkInteractor.updateSensorToCloud(sensor.sensor)

            val tagEntry = tagRepository.getTagById(sensor.sensor)
            if (tagEntry?.favorite == false) {
                tagEntry.favorite = true
                tagEntry.update()
            }

            val latestData = sensor.measurements.maxByOrNull { it.timestamp }
            if (latestData != null) {
                // Every sensor's latest measurement goes to history, as on iOS: it keeps an open
                // graph current between history downloads. Both paths go through bulkInsert, which
                // stores each point once.
                updateLatestMeasurement(
                    sensorSettings = sensorSettings,
                    measurement = latestData,
                    saveToHistory = true
                )
            }
        }

        removeMissingCloudSensors(userInfoData.sensors)
        return sensorsResult
    }

    private fun applyCloudMetadata(sensor: SensorsDenseInfo, fresh: Boolean,
                                   backgrounds: MutableList<SensorsDenseInfo>): Pair<SensorSettings, Boolean> {
        val current = sensorSettingsRepository.getSensorSettingsOrCreate(sensor.sensor)
        val previousDays = current.maxHistoryDays
        if (fresh) current.maxHistoryDays = sensor.subscription.historyDays
        syncOwnershipFromNetwork(sensor, current, previousDays != current.maxHistoryDays)
        val upload = sensor.owner.equals(networkInteractor.getEmail(), ignoreCase = true) &&
            shouldUploadSensorToCloud(sensor, current)
        val update = sensor.lastUpdated > current.lastUpdated
        val image = sensor.picture.takeIf { it.isNotBlank() } != current.imageUrl?.takeIf { it.isNotBlank() }
        if (!upload && update) current.updateFromNetwork(sensor)
        if (image) current.updateImageUrlFromNetwork(sensor.picture)
        if (update || image) backgrounds.add(sensor)
        return current to upload
    }

    private suspend fun removeMissingCloudSensors(cloudSensors: List<SensorsDenseInfo>) {
        val sensors = sensorSettingsRepository.getSensorSettings()
        for (sensor in sensors) {
            if (sensor.networkSensor && cloudSensors.none { it.sensor == sensor.id }) {
                removeSensor(sensor.id)
            }
        }
    }

    private fun syncOwnershipFromNetwork(
        sensor: SensorsDenseInfo,
        sensorSettings: SensorSettings,
        allowanceChanged: Boolean
    ) {
        val owner = sensor.owner.lowercase()
        val subscriptionName = sensor.subscription.subscriptionName

        val hasChanges =
            sensorSettings.owner != owner ||
                    !sensorSettings.networkSensor ||
                    sensorSettings.canShare != sensor.canShare ||
                    sensorSettings.subscriptionName != subscriptionName

        if (!hasChanges) {
            if (allowanceChanged) sensorSettingsRepository.updateHistoryAllowance(sensor.sensor, sensorSettings.maxHistoryDays)
            return
        }

        sensorSettings.apply {
            this.owner = owner
            networkSensor = true
            canShare = sensor.canShare
            this.subscriptionName = subscriptionName

            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.owner.eq(owner),
                    SensorSettings_Table.networkSensor.eq(true),
                    SensorSettings_Table.canShare.eq(canShare),
                    SensorSettings_Table.subscriptionName.eq(subscriptionName),
                    SensorSettings_Table.maxHistoryDays.eq(maxHistoryDays))
                .where(SensorSettings_Table.id.eq(id)).execute()
        }
    }

    private fun shouldUploadSensorToCloud(
        sensor: SensorsDenseInfo,
        sensorSettings: SensorSettings
    ): Boolean {
        if (!sensorSettings.networkSensor && sensorSettings.owner.isNullOrEmpty()) return false

        return when {
            sensor.lastUpdated < sensorSettings.lastUpdated -> true
            sensor.lastUpdated > sensorSettings.lastUpdated -> false
            else -> false
        }
    }

    private fun updateSensorSettings(userInfoData: SensorsDenseResponseBody) {
        userInfoData.sensors.forEach { sensor ->
            val localSettings = sensorSettingsRepository.getSensorSettings(sensor.sensor)
            val networkSettings = sensor.settings

            if (localSettings == null) {
                networkSettings?.displayOrder?.let { displayOrder ->
                    sensorSettingsRepository.newDisplayOrder(
                        sensor.sensor,
                        displayOrder,
                        networkSettings.displayOrder_lastUpdated ?: 0
                    )
                }
                networkSettings?.defaultDisplayOrder?.let { defaultDisplayOrder ->
                    sensorSettingsRepository.updateUseDefaultSensorOrder(
                        sensor.sensor,
                        defaultDisplayOrder.toBooleanExtra(),
                        networkSettings.defaultDisplayOrder_lastUpdated ?: 0
                    )
                }
                sensorSettingsRepository.newDescription(
                    sensor.sensor,
                    networkSettings?.description ?: "",
                    networkSettings?.description_lastUpdated ?: 0
                )
                return@forEach
            }

            fun syncSetting(
                localTimestamp: Long,
                networkTimestamp: Long,
                uploadLocal: () -> Unit,
                applyNetwork: () -> Unit
            ) {
                if (localTimestamp > networkTimestamp) uploadLocal() else applyNetwork()
            }

            syncSetting(
                localTimestamp = localSettings.displayOrderTimestamp,
                networkTimestamp = networkSettings?.displayOrder_lastUpdated ?: 0,
                uploadLocal = {
                    networkInteractor.updateSensorSetting(
                        sensor.sensor,
                        SensorSettings_displayOrder,
                        localSettings.displayOrder ?: "",
                        localSettings.displayOrderTimestamp
                    )
                },
                applyNetwork = {
                    networkSettings?.displayOrder?.let { displayOrder ->
                        sensorSettingsRepository.newDisplayOrder(
                            sensor.sensor,
                            displayOrder,
                            networkSettings.displayOrder_lastUpdated ?: 0
                        )
                    }
                }
            )

            syncSetting(
                localTimestamp = localSettings.defaultDisplayOrderTimestamp,
                networkTimestamp = networkSettings?.defaultDisplayOrder_lastUpdated ?: 0,
                uploadLocal = {
                    networkInteractor.updateSensorSetting(
                        sensor.sensor,
                        SensorSettings_defaultDisplayOrder,
                        localSettings.defaultDisplayOrder.toString(),
                        localSettings.defaultDisplayOrderTimestamp
                    )
                },
                applyNetwork = {
                    networkSettings?.defaultDisplayOrder?.let { defaultDisplayOrder ->
                        sensorSettingsRepository.updateUseDefaultSensorOrder(
                            sensor.sensor,
                            defaultDisplayOrder.toBooleanExtra(),
                            networkSettings.defaultDisplayOrder_lastUpdated ?: 0
                        )
                    }
                }
            )

            syncSetting(
                localTimestamp = localSettings.descriptionTimestamp,
                networkTimestamp = networkSettings?.description_lastUpdated ?: 0,
                uploadLocal = {
                    networkInteractor.updateSensorSetting(
                        sensor.sensor,
                        SensorSettings_description,
                        localSettings.description ?: "",
                        localSettings.descriptionTimestamp
                    )
                },
                applyNetwork = {
                    sensorSettingsRepository.newDescription(
                        sensor.sensor,
                        networkSettings?.description ?: "",
                        networkSettings?.description_lastUpdated ?: 0
                    )
                }
            )
            CoroutineScope(Dispatchers.IO).launch {
                syncBackgroundImage(sensor, localSettings)
            }
        }
    }

    private fun syncBackgroundImage(sensor: SensorsDenseInfo, localSettings: SensorSettings) {
        if (!localSettings.networkSensor) {
            localSettings.networkSensor = true
            SQLite.update(SensorSettings::class.java)
                .set(SensorSettings_Table.networkSensor.eq(true))
                .where(SensorSettings_Table.id.eq(sensor.sensor)).execute()
        }

        if (localSettings.userBackground != null && sensor.lastUpdated < localSettings.backgroundTimestamp) {
            networkInteractor.uploadImageToSyncWithCloud(
                sensorId = sensor.sensor,
                filename = localSettings.userBackground!!,
                uploadNow = true,
                sensorSettings = localSettings
            )
        }
    }

    private suspend fun updateBackgrounds(sensors: List<SensorsDenseInfo>) {
        sensors.forEach { sensor ->
            val sensorSettings = sensorSettingsRepository.getSensorSettings(sensor.sensor)

            if (sensorSettings != null) {
                if (hasNewerLocalBackground(sensor, sensorSettings)) {
                    Timber.d("Keeping newer local background for ${sensor.sensor}")
                } else if (sensor.picture.isBlank()) {
                    setDefaultBackgroundLocally(sensor.sensor, sensorSettings)
                } else {
                    setSensorImage(sensor, sensorSettings)
                }
            }
        }
    }

    private fun updateLatestMeasurement(
        sensorSettings: SensorSettings,
        measurement: SensorDataMeasurementResponse,
        saveToHistory: Boolean
    ) {
        val lastPoint = preparePoint(sensorSettings, measurement)
        if (lastPoint != null) {
            val freshPoint = (sensorSettings.networkLastSync?.time ?: Long.MIN_VALUE) < lastPoint.createdAt.time
            tagRepository.activateSensor(lastPoint)
            sensorSettingsRepository.updateNetworkLastSync(sensorSettings.id, lastPoint.createdAt)
            // Legacy Air formats show as the latest value but never go to history, as in
            // saveSensorHistory and the Bluetooth scanner.
            if (saveToHistory && freshPoint && lastPoint.dataFormat !in legacyAirDataformats) {
                // networkLastSync does not know what a graph's history download saved: bulkInsert
                // skips the point if that download stored it already.
                sensorHistoryRepository.bulkInsert(sensorSettings.id, listOf(lastPoint))
            }
        }
    }

    private suspend fun setSensorImage(sensor: SensorsDenseInfo, sensorSettings: SensorSettings) {
        if (networkRequestExecutor.gotAnyImagesInSync(sensor.sensor)) return

        val networkImageGuid = getNetworkImageGuid(sensor.picture)
        if (networkImageGuid == null) {
            Timber.w("Invalid image URL for ${sensor.sensor}: ${sensor.picture}")
            setDefaultBackgroundLocally(sensor.sensor, sensorSettings)
            return
        }

        if (networkImageGuid != sensorSettings.networkBackground) {
            Timber.d("updating image $networkImageGuid ${sensorSettings}")
            try {
                val imageFile = imageInteractor.downloadImage(
                    imageInteractor.getFilename(sensor.sensor, ImageSource.CLOUD),
                    sensor.picture
                )
                // A local upload may have finished while the image was downloading.
                val currentSettings = sensorSettingsRepository.getSensorSettings(sensor.sensor)
                if (currentSettings != null && hasNewerLocalBackground(sensor, currentSettings)) {
                    Timber.d("Discarding downloaded cloud image, local background is newer for ${sensor.sensor}")
                    return
                }
                sensorSettingsRepository.updateSensorBackground(
                    sensor.sensor,
                    fileUri(imageFile),
                    null,
                    networkImageGuid,
                    sensor.lastUpdated
                )
            } catch (e: Exception) {
                Timber.e(e, "Failed to load image: ${sensor.picture}")
                setDefaultBackgroundLocally(sensor.sensor, sensorSettings)
            }
        }
    }


    private fun hasNewerLocalBackground(sensor: SensorsDenseInfo, sensorSettings: SensorSettings): Boolean =
        sensorSettings.userBackground != null && sensorSettings.backgroundTimestamp > sensor.lastUpdated

    private fun getNetworkImageGuid(pictureUrl: String): String? {
        return try {
            val path = URI(pictureUrl).path ?: return null
            File(path).nameWithoutExtension.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    private fun setDefaultBackgroundLocally(sensorId: String, sensorSettings: SensorSettings) {
        val existingBackground = sensorSettings.userBackground
        if (!existingBackground.isNullOrBlank()) {
            sensorSettingsRepository.updateSensorBackground(
                sensorId = sensorId,
                userBackground = existingBackground,
                defaultBackground = 0,
                networkBackground = null,
                timestamp = sensorSettings.lastUpdated,
                imageUrl = "",
            )
            return
        }

        sensorSettingsRepository.setDefaultSensorBackground(sensorId, 0)
    }

    suspend fun getSince(tagId: String, since: Date, limit: Int): GetSensorDataResponse? {
        Timber.d("benchmark-getSince-$tagId since $since")
        val request = GetSensorDataRequest(
            sensor = tagId,
            since = since,
            sort = SortMode.ASCENDING,
            limit = limit,
            mode = SensorDataMode.MIXED
        )
        return historyWork.background { networkInteractor.getSensorData(request) }
    }

    fun stopSync(duringRequestCancellation: suspend () -> Unit = {}): Job {
        Timber.d("stopSync")
        syncInProgress.value = false
        return CoroutineScope(IO).launch() {
            sendSyncEvent(NetworkSyncEvent.Idle)
            if (syncJob.isActive) {
                syncJob.cancelAndJoin()
            }
            cloudHistorySensorIds = null
            for (job in historySyncJobs.values) {
                job.cancelAndJoin()
            }
            historySyncJobs.clear()
            publishHistorySyncs()
            failedHistorySyncs.clear()
            networkRequestExecutor.cancelAndJoinExecutingRequests(duringRequestCancellation)
        }
    }

    class HistoryDownloadException(message: String) : IOException(message)

    companion object {
        // Points asked for in one cloud history request, as on iOS.
        const val HISTORY_PAGE_SIZE = 5000
    }
}
