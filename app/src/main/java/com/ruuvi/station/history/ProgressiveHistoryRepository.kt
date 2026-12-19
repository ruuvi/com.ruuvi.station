package com.ruuvi.station.history

import com.raizlabs.android.dbflow.sql.language.SQLite
import android.content.Context
import com.ruuvi.station.app.preferences.PreferencesRepository
import com.ruuvi.station.bluetooth.BluetoothLibrary
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.domain.SensorSettingsRepository
import com.ruuvi.station.database.tables.SensorSettings
import com.ruuvi.station.database.tables.TagSensorReading
import com.ruuvi.station.feature.data.FeatureFlag
import com.ruuvi.station.feature.domain.RuntimeBehavior
import com.ruuvi.station.network.domain.NetworkTokenRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

class ProgressiveHistoryRepository(
    context: Context,
    private val tokens: NetworkTokenRepository,
    private val preferences: PreferencesRepository,
    private val settings: SensorSettingsRepository,
    private val local: SensorHistoryRepository,
    private val flags: RuntimeBehavior,
    private val transport: HistoryTransport = HistoryTransport(),
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    data class Access(val sensor: String, val scope: String, val endpoint: String, val days: Int,
                      val temperature: Double, val humidity: Double, val pressure: Double) {
        val revision get() = "$temperature/$humidity/$pressure"
        fun calibrate(reading: TagSensorReading) = reading.copy(
            temperature = reading.temperature?.plus(temperature), humidity = reading.humidity?.plus(humidity),
            pressure = reading.pressure?.plus(pressure))
    }
    private val cache = HistoryPageCache(File(context.noBackupFilesDir, "RuuviGraphHistory-v4"),
        legacyRoot = File(context.cacheDir, "RuuviGraphHistory-v3"))
    val previews get() = cache.previews
    private val lastAllowanceCheck = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val refused = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun accessKey(scope: String, sensor: String) = HistoryPageCache.hash("$scope|$sensor")
    private fun denied(error: Exception) = error is HistoryFailure.Access || error is HistoryFailure.Http && error.status in listOf(401, 403)
    fun refuse(access: Access) { refused.add(accessKey(access.scope, access.sensor)) }

    private val cleanupScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + ioDispatcher)
    private val cleanupLock = Any()
    private var cleanupJob: kotlinx.coroutines.Job? = null
    private var cleanupRequested = false
    /** Account sync publishes its latest points immediately; archive migration/expiry runs separately. */
    fun schedulePruning(): kotlinx.coroutines.Job = synchronized(cleanupLock) {
        cleanupRequested = true
        cleanupJob ?: cleanupScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            while (takeCleanupRequest()) pruneCache()
        }.also { cleanupJob = it; it.start() }
    }
    private fun takeCleanupRequest(): Boolean = synchronized(cleanupLock) {
        if (cleanupRequested) { cleanupRequested = false; true }
        else { cleanupJob = null; false }
    }

    private val pruningMutex = kotlinx.coroutines.sync.Mutex()
    private var lastCachePrune: Long? = null
    private val retentionRevision = java.util.concurrent.atomic.AtomicLong()
    private var prunedRevision = -1L
    private var lastRetention: Map<String, Int?> = emptyMap()
    private var lastSwept: Pair<String?, Set<String>>? = null
    /** Pages of a signed-out session or of a sensor no longer in the account can never be
     * read again; retention would keep them for as long as the plan allows. */
    suspend fun removeObsolete() = withContext(ioDispatcher) {
        pruningMutex.lock()
        try { sweep(SQLite.select().from(SensorSettings::class.java).queryList()) }
        catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            timber.log.Timber.w("History archive cleanup failed; will retry")
        } finally { pruningMutex.unlock() }
    }
    private suspend fun sweep(rows: List<SensorSettings>) {
        val current = scope() to rows.filter { it.networkSensor }.map { it.id }.toSet()
        if (current == lastSwept) return
        cache.retain(current.first, current.second)
        lastSwept = current
    }
    /** Server time for expiring cloud sensors' local readings; null until a response gave it. */
    fun pruningMillis(): Long? = transport.clock.serverMillis(endpoint())
    suspend fun pruneCache(force: Boolean = true) = withContext(ioDispatcher) {
        pruningMutex.lock()
        try {
            val elapsed = elapsedMillis()
            val revision = retentionRevision.get()
            if (!force && revision == prunedRevision && lastCachePrune?.let { elapsed - it in 0 until 3_600_000 } == true)
                return@withContext
            val rows: List<SensorSettings> = SQLite.select().from(SensorSettings::class.java).queryList()
            sweep(rows)
            prunePolicies(rows, elapsed, revision)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            timber.log.Timber.w("History cache cleanup failed; will retry")
        } finally { pruningMutex.unlock() }
    }
    private suspend fun prunePolicies(rows: List<SensorSettings>, elapsed: Long, revision: Long) {
        // Unlike the sweep, expiry compares timestamps and needs the server's clock.
        if (!hasServerTime()) return
        val policies = rows.associate { it.id to HistoryRetention.days(it.networkSensor, it.maxHistoryDays) }
        val last = lastCachePrune
        if (policies == lastRetention && revision == prunedRevision && last != null && elapsed - last < 3_600_000) return
        val now = nowMillis()
        for ((sensor, policy) in policies) {
            val days = policy ?: continue
            val cutoff = now / 1000 - days.toLong() * 86400
            if (!cache.prune(sensor, cutoff) { publish -> local.authorizeArchivePrune(sensor, cutoff * 1000, now, publish) }) return
        }
        lastRetention = policies; lastCachePrune = elapsed
        // A concurrent allowance update keeps the next pass due, even if it
        // happened while this older snapshot was being written to disk.
        prunedRevision = revision
    }
    private fun allowanceChecked(key: String) {
        if (lastAllowanceCheck.size >= 500) lastAllowanceCheck.clear()
        lastAllowanceCheck[key] = elapsedMillis()
    }
    fun nowMillis() = transport.clock.nowMillis(endpoint())
    fun hasServerTime() = transport.clock.serverMillis(endpoint()) != null
    fun enabled() = flags.isFeatureEnabled(FeatureFlag.LONGER_HISTORY)
    fun presets() = flags.isFeatureEnabled(FeatureFlag.HISTORY_DURATION_PRESETS)
    private fun endpoint() = if (preferences.isDevServerEnabled()) "https://testnet.ruuvi.com/" else "https://network.ruuvi.com/"
    private fun scope(session: com.ruuvi.station.network.data.NetworkTokenInfo? = tokens.getTokenInfo(), endpoint: String = endpoint()): String? =
        session?.let { HistoryPageCache.hash("${it.email.lowercase()}|${it.token}|$endpoint") }
    /** Returns the session that passed: only its token may go on a request for [access]. */
    private fun authorize(access: Access): com.ruuvi.station.network.data.NetworkTokenInfo {
        val session = tokens.getTokenInfo()
        if (!enabled() || session == null || scope(session) != access.scope || accessKey(access.scope, access.sensor) in refused)
            throw HistoryFailure.Access()
        val current = settings.getSensorSettings(access.sensor)?.takeIf { it.networkSensor } ?: throw HistoryFailure.Access()
        // A plan shortened by an account sync is not lost access: the graph restarts with the
        // window rebuilt for it, and an export of the longer window stops.
        if (current.maxHistoryDays?.let { it.coerceIn(0, HistoryWindow.MAX_DAYS) < access.days } == true) throw HistoryFailure.ClockChanged()
        return session
    }
    /** The server's allowance, stored for the session that asked: after an account switch it
     * is neither used nor written. */
    private suspend fun refreshAllowance(sensor: String, endpoint: String, token: String, scope: String): Int {
        val key = accessKey(scope, sensor)
        return HistoryAllowanceUpdates.begin().use { request ->
            val latest = try { transport.allowance(sensor, endpoint, token) }
            catch (error: Exception) { if (denied(error)) refused.add(key); throw error }
            if (scope() != scope) throw HistoryFailure.Access()
            request.apply(sensor) { fresh ->
                val current = cloudSettings(sensor).maxHistoryDays
                if (!fresh) return@apply current ?: throw HistoryFailure.ClockChanged()
                settings.updateHistoryAllowance(sensor, latest)
                if (current != latest) retentionRevision.incrementAndGet()
                refused.remove(key)
                latest
            }
        }
    }
    suspend fun access(sensor: String, cachedFirst: Boolean = false, fresh: Boolean = false): Access = withContext(ioDispatcher) {
        if (!enabled()) throw HistoryFailure.Access()
        // One snapshot of the session: the token that asks and the scope that stores must match.
        val token = tokens.getTokenInfo() ?: throw HistoryFailure.Access()
        val endpoint = endpoint()
        val scope = scope(token, endpoint) ?: throw HistoryFailure.Access()
        var configuration = cloudSettings(sensor)
        val key = accessKey(scope, sensor)
        val mustVerify = fresh || key in refused
        val checkedAt = lastAllowanceCheck[key]
        val shouldRefresh = mustVerify || (!cachedFirst && (checkedAt == null || elapsedMillis() - checkedAt >= 60000))
        val days = if (configuration.maxHistoryDays == null || shouldRefresh) {
            val latest = try { allowanceFor(sensor, endpoint, token.token, scope, configuration.maxHistoryDays, mustVerify) }
            finally { allowanceChecked(key) }
            configuration = cloudSettings(sensor)
            latest
        } else requireNotNull(configuration.maxHistoryDays)
        if (!cachedFirst && hasServerTime()) { pruneCache(force = false); local.schedulePruning(nowMillis()) }
        Access(sensor, scope, endpoint, days.coerceIn(0, HistoryWindow.MAX_DAYS),
            configuration.temperatureOffset ?: 0.0, configuration.humidityOffset ?: 0.0, configuration.pressureOffset ?: 0.0)
    }
    private fun cloudSettings(sensor: String) = settings.getSensorSettings(sensor)?.takeIf { it.networkSensor }
        ?: throw HistoryFailure.Access()
    private suspend fun allowanceFor(sensor: String, endpoint: String, token: String, scope: String, cached: Int?, fresh: Boolean): Int =
        try { refreshAllowance(sensor, endpoint, token, scope) }
        catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            // Offline previews may use a known plan; refused access may not.
            if (cached == null || fresh || error is HistoryFailure.Access || error is HistoryFailure.Http && error.status in listOf(401, 403)) throw error
            cached
        }

    private fun stream(access: Access, reanchorPreview: Boolean = false): HistoryStream = HistoryStream(cache, { query ->
        val token = authorize(access).token
        if (reanchorPreview && transport.clock.serverMillis(access.endpoint) == null) {
            // The answer that brings server time also carries the plan: store it, so the
            // restart does not reuse a limit from before a failed allowance check.
            refreshAllowance(access.sensor, access.endpoint, token, access.scope)
            // The cached preview has already been published. Rebuild its rolling
            // window with server time before making any measurement request.
            if (transport.clock.serverMillis(access.endpoint) != null) throw HistoryFailure.ClockChanged()
        }
        val page = try { transport.load(query, access.endpoint, token) }
        catch (error: Exception) { if (denied(error)) refuse(access); throw error }
        authorize(access); page
    }, clock = { transport.clock.nowMillis(access.endpoint) }, permit = { authorize(access) })
    fun decode(sensor: String, row: HistoryReading): TagSensorReading = try {
        TagSensorReading(BluetoothLibrary.decode(sensor, row.data, row.rssi ?: 0), Date(row.timestamp * 1000))
            .copy(rssi = row.rssi)
    } catch (_: Exception) { throw HistoryFailure.Invalid() }
    fun snapshots(access: Access, window: HistoryWindow, metrics: List<String>, refresh: HistoryRefresh,
                  previewKey: String? = null, valueRevision: String = "",
                  values: (TagSensorReading) -> Map<String, Double>) = flow {
        HistoryWorkCoordinator.shared.foreground {
            val localLoad: HistoryLocalLoad = { range, cursor ->
                authorize(access)
                val page = local.readHistoryPage(access.sensor, range, cursor)
                HistoryLocalPage(page.rows.map {
                    HistoryValues(it.createdAt.time / 1000, values(access.calibrate(it)))
                }, page.next)
            }
            val decoderKey = access.revision + (if (valueRevision.isEmpty()) "" else "|$valueRevision") +
                "|" + metrics.sorted().joinToString()
            emitAll(stream(access, reanchorPreview = true).snapshots(
                HistoryRequest(access.sensor, window, metrics, access.scope, decoderKey), refresh,
                local = localLoad, decode = { values(access.calibrate(decode(access.sensor, it))) },
                previewKey = previewKey,
                initialLocal = { HistoryLocalPreview.load(window, metrics, localLoad) }))
        }
    }.onEach { authorize(access) }.flowOn(ioDispatcher)

    suspend fun records(access: Access, window: HistoryWindow, consume: suspend (List<TagSensorReading>) -> Unit) = withContext(ioDispatcher) {
        authorize(access)
        val complete = stream(access).read(access.sensor, window, access.scope, HistoryRefresh.reopening(nowMillis())) { page, range ->
            authorize(access); currentCoroutineContext().ensureActive()
            val cloud = page.readings.map { decode(access.sensor, it) }
            HistoryLocalMerger.merge(cloud, range, { it.createdAt.time / 1000 }, local = { bounds, cursor ->
                authorize(access); local.readHistoryPage(access.sensor, bounds, cursor)
            }) { readings -> authorize(access); consume(readings) }
        }
        if (!complete) throw HistoryFailure.Invalid() // Never publish an unverified tail as a complete export.
    }
    /** Clip the export at its start; rolling durations also end at server time.
     * Offline with no known server time the given
     * window is kept; its newest, unsettled seconds still need the network to export. */
    suspend fun exportWindow(access: Access, window: HistoryWindow, rolling: Boolean): HistoryWindow = withContext(ioDispatcher) {
        val token = authorize(access).token
        if (transport.clock.serverMillis(access.endpoint) == null) try {
            refreshAllowance(access.sensor, access.endpoint, token, access.scope)
        } catch (_: java.io.IOException) { currentCoroutineContext().ensureActive() }
        val now = transport.clock.serverMillis(access.endpoint)?.div(1000) ?: return@withContext window
        val allowed = HistoryWindow(maxOf(0, now - access.days * 86400L), now)
        val selected = if (rolling) HistoryWindow(maxOf(0, now - (window.until - window.since)), now) else window
        selected.intersect(allowed) ?: throw HistoryFailure.ClockChanged()
    }
    /** Recheck after the writer closes, before an export becomes shareable. */
    fun checkExportAccess(access: Access) { authorize(access) }

    // The cache suspends to acquire its mutex, but its file reads/writes/deletes are blocking.
    @Suppress("kotlin:S6311")
    suspend fun remove(access: Access) = withContext(ioDispatcher) { cache.remove(access.scope, access.sensor) }
    /** Delete a cloud sensor's downloaded pages and previews in the current session. It needs
     * neither the feature switched on nor an allowance: Clear and refused access also apply
     * to history downloaded earlier. Without any archive on the device nothing is created. */
    suspend fun remove(sensor: String) = withContext(ioDispatcher) {
        val scope = scope() ?: return@withContext
        if (cache.exists() && settings.getSensorSettings(sensor)?.networkSensor == true) cache.remove(scope, sensor)
    }
}
