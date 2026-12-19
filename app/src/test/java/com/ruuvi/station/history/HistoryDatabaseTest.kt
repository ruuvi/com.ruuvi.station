package com.ruuvi.station.history

import android.app.Application
import com.raizlabs.android.dbflow.config.FlowManager
import com.raizlabs.android.dbflow.sql.language.SQLite
import com.ruuvi.station.database.domain.LocalDatabase
import com.ruuvi.station.database.domain.SensorHistoryRepository
import com.ruuvi.station.database.tables.TagSensorReading
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.async
import org.mockito.kotlin.whenever
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doAnswer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HistoryDatabaseTest {
    @Before fun setup() { FlowManager.init(RuntimeEnvironment.getApplication()) }
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private val cloudSensor = "FA:00:00:00:00:01"
    private val endpoint = "https://network.ruuvi.com/"
    private val session = com.ruuvi.station.network.data.NetworkTokenInfo("synthetic@example.invalid", "synthetic-token")
    private val sessionScope = HistoryPageCache.hash("${session.email}|${session.token}|$endpoint")
    private fun httpDate(seconds: Long) = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }.format(Date(seconds * 1000))

    /** The real repository over the Robolectric database, with only the HTTP transport replaced. */
    private inner class Fixture(wallMillis: Long = 1_700_000_000_000L, enabled: Boolean = true, elapsed: () -> Long = { 0L }) {
        val archive = folder.newFolder()
        val clock = HistoryClock({ 0 }, { wallMillis })
        val transport = org.mockito.kotlin.mock<HistoryTransport>()
        val tokens = org.mockito.kotlin.mock<com.ruuvi.station.network.domain.NetworkTokenRepository>()
        val local = org.mockito.kotlin.mock<SensorHistoryRepository>()
        val repository: ProgressiveHistoryRepository
        init {
            val context = org.mockito.kotlin.mock<android.content.Context>()
            org.mockito.kotlin.whenever(context.noBackupFilesDir).thenReturn(archive)
            org.mockito.kotlin.whenever(context.cacheDir).thenReturn(folder.newFolder())
            org.mockito.kotlin.whenever(tokens.getTokenInfo()).thenReturn(session)
            val preferences = org.mockito.kotlin.mock<com.ruuvi.station.app.preferences.PreferencesRepository>()
            val flags = org.mockito.kotlin.mock<com.ruuvi.station.feature.domain.RuntimeBehavior>()
            org.mockito.kotlin.whenever(flags.isFeatureEnabled(org.mockito.kotlin.any())).thenReturn(enabled)
            org.mockito.kotlin.whenever(transport.clock).thenReturn(clock)
            com.ruuvi.station.database.tables.SensorSettings(id = cloudSensor, networkSensor = true, maxHistoryDays = 92).save()
            repository = ProgressiveHistoryRepository(context, tokens, preferences,
                com.ruuvi.station.database.domain.SensorSettingsRepository(), local, flags, transport, elapsedMillis = elapsed)
        }
        fun pages() = HistoryPageCache(java.io.File(archive, "RuuviGraphHistory-v4"))
    }
    @After fun cleanup() { FlowManager.destroy() }
    @Test fun `delayed graph allowance cannot replace a newer account plan in SQLite`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doSuspendableAnswer {
            started.complete(Unit); release.await(); 10
        }
        val result = async { fixture.repository.access(cloudSensor, fresh = true) }
        kotlinx.coroutines.withTimeout(5000) { started.await() }
        HistoryAllowanceUpdates.begin().use { newer ->
            newer.apply(cloudSensor) { fresh ->
                assertTrue(fresh)
                com.ruuvi.station.database.domain.SensorSettingsRepository().updateHistoryAllowance(cloudSensor, 1096)
            }
        }
        release.complete(Unit)
        assertEquals(1096, result.await().days)
        assertEquals(1096, com.ruuvi.station.database.domain.SensorSettingsRepository().getSensorSettings(cloudSensor)!!.maxHistoryDays)
    }

    @Test fun `background archive cleanup coalesces sync requests without blocking their caller`() = kotlinx.coroutines.runBlocking {
        val repository = org.mockito.kotlin.spy(Fixture().repository)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        org.mockito.kotlin.doSuspendableAnswer {
            calls++
            if (calls == 1) { started.complete(Unit); release.await() }
            Unit
        }.whenever(repository).pruneCache(org.mockito.kotlin.any())
        val job = repository.schedulePruning()
        kotlinx.coroutines.withTimeout(5000) { started.await() }
        repeat(20) { assertSame(job, repository.schedulePruning()) }
        assertFalse(job.isCompleted)
        release.complete(Unit); kotlinx.coroutines.withTimeout(5000) { job.join() }
        assertEquals(2, calls)
    }

    @Test fun `archive pruning rechecks upgraded unknown and removed plans before publishing`() {
        val now = 1_800_000_000_000L
        val cutoff = now - 10 * 86_400_000L
        val repository = SensorHistoryRepository()
        val settings = com.ruuvi.station.database.tables.SensorSettings(id = cloudSensor, networkSensor = true, maxHistoryDays = 10)
        settings.save()
        var commits = 0
        assertTrue(repository.authorizeArchivePrune(cloudSensor, cutoff, now) { commits++ })
        for (days in listOf(1096, null)) {
            settings.maxHistoryDays = days; settings.update()
            assertFalse(repository.authorizeArchivePrune(cloudSensor, cutoff, now) { commits++ })
        }
        settings.delete()
        assertFalse(repository.authorizeArchivePrune(cloudSensor, cutoff, now) { commits++ })
        assertEquals(1, commits)
    }

    @Test fun `custom owner retention remains larger than the three year graph selection cap`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture()
        fixture.clock.observe(endpoint, httpDate(1_800_000_000L))
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(5000)
        val access = fixture.repository.access(cloudSensor, fresh = true)
        assertEquals(1096, access.days)
        val settings = com.ruuvi.station.database.domain.SensorSettingsRepository().getSensorSettings(cloudSensor)
        assertEquals(5000, settings!!.maxHistoryDays)
    }

    @Test fun `ordinary polls skip archive pruning but a changed allowance runs it immediately`() = kotlinx.coroutines.runBlocking {
        var elapsed = 0L; var days = 92; var publications = 0
        val fixture = Fixture(elapsed = { elapsed })
        fixture.clock.observe(endpoint, httpDate(1_800_000_000))
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer { days }
        org.mockito.kotlin.whenever(fixture.local.authorizeArchivePrune(org.mockito.kotlin.any(), org.mockito.kotlin.any(),
            org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            publications++; it.getArgument<() -> Unit>(3).invoke(); true
        }
        fixture.repository.access(cloudSensor)
        assertEquals(1, publications)
        repeat(20) { elapsed += 1000; fixture.repository.access(cloudSensor) }
        assertEquals(1, publications)
        days = 30; fixture.repository.access(cloudSensor, fresh = true)
        assertEquals(2, publications)
        elapsed += 3_600_000; fixture.repository.access(cloudSensor)
        assertEquals(3, publications)
    }

    @Test fun `allowance cooldown uses elapsed time through offline checks and server clock corrections`() = kotlinx.coroutines.runBlocking {
        var elapsed = 0L; var online = false; var calls = 0
        val fixture = Fixture(wallMillis = 1_900_000_000_000L, elapsed = { elapsed })
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            calls++
            if (!online) throw java.io.IOException("offline")
            fixture.clock.observe(endpoint, httpDate(1_800_000_000)); 92
        }
        repeat(20) { fixture.repository.access(cloudSensor); elapsed += 1000 }
        assertEquals(1, calls)
        online = true; fixture.repository.access(cloudSensor, fresh = true)
        assertEquals(2, calls)
        elapsed += 59_999; fixture.repository.access(cloudSensor); assertEquals(2, calls)
        elapsed += 1; fixture.repository.access(cloudSensor); assertEquals(3, calls)
    }

    @Test fun `refused allowance survives graph reopening and clears only after a successful server check`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture()
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            throw HistoryFailure.Http(403)
        }
        try { fixture.repository.access(cloudSensor, fresh = true); fail("Must refuse") } catch (_: HistoryFailure.Http) { }
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            throw java.io.IOException("offline")
        }
        try { fixture.repository.access(cloudSensor, cachedFirst = true); fail("Cached plan cannot reopen refused history") }
        catch (_: java.io.IOException) { }
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenReturn(92)
        assertEquals(92, fixture.repository.access(cloudSensor, cachedFirst = true).days)
    }

    @Test fun `custom export cannot succeed with an unconfirmed future tail`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(); val now = 1_800_000_000L
        fixture.clock.observe(endpoint, httpDate(now))
        val access = fixture.repository.access(cloudSensor, cachedFirst = true)
        org.mockito.kotlin.whenever(fixture.local.readHistoryPage(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull()))
            .thenReturn(HistoryLocalPage(emptyList(), null))
        org.mockito.kotlin.whenever(fixture.transport.load(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            HistoryPage(cloudSensor, emptyList(), checkedUntil = now)
        }
        try { fixture.repository.records(access, HistoryWindow(now - 60, now + 60)) { }; fail("Incomplete export must fail") }
        catch (_: HistoryFailure.Invalid) { }
    }

    @Test fun `keyset pages preserve equal timestamp records without pulling another sensor`() {
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        database.beginTransaction()
        try {
            repeat(3100) { index -> TagSensorReading(ruuviTagId = "synthetic",createdAt = Date(100000L - index / 10),temperature = index.toDouble()).save() }
            TagSensorReading(ruuviTagId = "other", createdAt = Date(100000),temperature = -1.0).save()
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        val repository = SensorHistoryRepository()
        var cursor: String? = null
        val ids = mutableSetOf<Int>(); var count = 0
        do {
            val page = repository.readHistoryPage("synthetic",HistoryWindow(0,100),cursor)
            assertTrue(page.rows.size <= 1500); assertTrue(page.rows.all { it.ruuviTagId == "synthetic" })
            page.rows.forEach { assertTrue(ids.add(it.id)); count++ }
            cursor = page.next
        } while (cursor != null)
        assertEquals(3100,count)
        val plan = database.rawQuery("EXPLAIN QUERY PLAN SELECT * FROM TagSensorReading WHERE ruuviTagId = 'synthetic' AND createdAt >= 0 AND createdAt < 101000 ORDER BY createdAt DESC, id DESC LIMIT 1500",null)
        plan.use { cursor ->
            val details = mutableListOf<String>(); while (cursor.moveToNext()) details += cursor.getString(cursor.getColumnIndex("detail"))
            assertTrue(details.any { it.contains("INDEX") }); assertFalse(details.any { it.contains("SCAN TagSensorReading") })
        }
    }
    @Test fun `retention prunes local and free history but follows each cloud owner plan in bounded batches`() = kotlinx.coroutines.runBlocking {
        val now = 1_800_000_000_000L
        val day = 86_400_000L
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        val plans = listOf("local" to null, "free" to 0, "business" to 1096, "short" to 92, "unknown" to null)
        database.beginTransaction()
        try {
            for ((id, days) in plans) com.ruuvi.station.database.tables.SensorSettings(id = id, networkSensor = id != "local", maxHistoryDays = days).save()
            repeat(6003) { TagSensorReading(ruuviTagId = "local", createdAt = Date(now - 11 * day)).save() }
            for ((id, _) in plans) {
                TagSensorReading(ruuviTagId = id, createdAt = Date(now - 9 * day)).save()
                TagSensorReading(ruuviTagId = id, createdAt = Date(now - 400 * day)).save()
            }
            TagSensorReading(ruuviTagId = "local", createdAt = Date(now - 10 * day)).save()
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        val repository = SensorHistoryRepository()
        repository.pruneExpired(now, now)
        fun remaining(id: String) = repository.getHistory(id, Date(0)).size
        assertEquals(2, remaining("local")) // Exact boundary retained.
        assertEquals(1, remaining("free"))
        assertEquals(2, remaining("business"))
        assertEquals(1, remaining("short"))
        assertEquals(2, remaining("unknown")) // Unknown allowance never authorizes deletion.
        database.execSQL("UPDATE SensorSettings SET maxHistoryDays = 92 WHERE id = 'business'")
        repository.pruneExpired(now, now)
        assertEquals(1, remaining("business"))
        assertEquals(2, remaining("unknown"))
    }
    @Test fun `a plan that grows between two batches of a pass keeps the readings it now covers`() = kotlinx.coroutines.runBlocking {
        val now = 1_800_000_000_000L; val day = 86_400_000L
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        database.beginTransaction()
        try {
            com.ruuvi.station.database.tables.SensorSettings(id = "upgraded", networkSensor = true, maxHistoryDays = 0).save()
            repeat(5001) { TagSensorReading(ruuviTagId = "upgraded", createdAt = Date(now - 20 * day)).save() }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        val repository = SensorHistoryRepository()
        // Runs when the pass yields after its first full batch, as an account sync could.
        launch { database.execSQL("UPDATE SensorSettings SET maxHistoryDays = 92 WHERE id = 'upgraded'") }
        repository.pruneExpired(now, now)
        assertEquals(1, repository.getHistory("upgraded", Date(0)).size)
    }
    @Test fun `cloud readings expire by server time only and a phone clock ahead cannot delete them`() = kotlinx.coroutines.runBlocking {
        val server = 1_800_000_000_000L; val day = 86_400_000L; val phone = server + 400 * day
        com.ruuvi.station.database.tables.SensorSettings(id = "local", networkSensor = false).save()
        com.ruuvi.station.database.tables.SensorSettings(id = "cloud", networkSensor = true, maxHistoryDays = 92).save()
        TagSensorReading(ruuviTagId = "local", createdAt = Date(phone - 11 * day)).save()
        TagSensorReading(ruuviTagId = "local", createdAt = Date(phone - 9 * day)).save()
        TagSensorReading(ruuviTagId = "cloud", createdAt = Date(server - 91 * day)).save()
        TagSensorReading(ruuviTagId = "cloud", createdAt = Date(server - 93 * day)).save()
        // Readings whose settings row is gone, or that name no sensor, are local readings.
        TagSensorReading(ruuviTagId = "removed", createdAt = Date(phone - 11 * day)).save()
        TagSensorReading(ruuviTagId = null, createdAt = Date(phone - 11 * day)).save()
        TagSensorReading(ruuviTagId = "removed", createdAt = Date(phone - 9 * day)).save()
        val repository = SensorHistoryRepository()
        fun remaining(id: String) = repository.getHistory(id, Date(0)).size
        // Bluetooth cleanup knows only the phone clock, here more than a plan ahead.
        repository.pruneExpired(phone, null)
        assertEquals(1, remaining("local"))
        assertEquals(2, remaining("cloud"))
        assertEquals(1, remaining("removed"))
        assertEquals(4L, repository.countAll()) // Two cloud, one local, one removed.
        // Each batch is found through the sensor-and-date index, never by scanning the table.
        for (query in listOf(SensorHistoryRepository.expiredReadingsQuery(false).replace("= ?", "= 'cloud'"),
            SensorHistoryRepository.expiredReadingsQuery(true))) {
            FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
                .rawQuery("EXPLAIN QUERY PLAN " + query.replace("< ?", "< 1"), null).use { cursor ->
                    val details = mutableListOf<String>()
                    while (cursor.moveToNext()) details += cursor.getString(cursor.getColumnIndex("detail"))
                    assertTrue(details.toString(), details.any { it.contains("INDEX") })
                    assertFalse(details.toString(), details.any { it.contains("SCAN TagSensorReading") && !it.contains("INDEX") })
                }
        }
        // Server time expires the cloud sensor and, alone, leaves local sensors untouched.
        TagSensorReading(ruuviTagId = "local", createdAt = Date(server - 20 * day)).save()
        repository.pruneExpired(null, server)
        assertEquals(2, remaining("local"))
        assertEquals(1, remaining("cloud"))
    }
    @Test fun `cleanup runs hourly per clock by monotonic time and a local pass never delays the cloud pass`() {
        var elapsed = 0L
        val repository = SensorHistoryRepository({ elapsed },
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined))
        com.ruuvi.station.database.tables.SensorSettings(id = "local", networkSensor = false).save()
        com.ruuvi.station.database.tables.SensorSettings(id = "cloud", networkSensor = true, maxHistoryDays = 92).save()
        fun seed() = listOf("local", "cloud").forEach { TagSensorReading(ruuviTagId = it, createdAt = Date(1000)).save() }
        fun readings() = listOf("local", "cloud").map { repository.getHistory(it, Date(0)).size }
        val server = 1_800_000_000_000L
        seed(); repository.schedulePruning()
        assertEquals(listOf(0, 1), readings()) // No server time: the cloud sensor is kept.
        repository.schedulePruning(server)
        assertEquals(listOf(0, 0), readings())
        seed(); repository.schedulePruning(server)
        assertEquals(listOf(1, 1), readings()) // Both kinds already ran this hour.
        elapsed += 3_600_000
        repository.schedulePruning(server)
        assertEquals(listOf(0, 0), readings())
    }
    @Test fun `refused page forces an allowance check inside the polling minute and a refusal ends access`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(); var checks = 0; var refused = false
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            checks++
            fixture.clock.observe(endpoint, httpDate(1_800_000_000))
            if (refused) throw HistoryFailure.Http(403)
            30
        }
        assertEquals(30, fixture.repository.access(cloudSensor).days)
        assertEquals(30, fixture.repository.access(cloudSensor).days)
        assertEquals(1, checks) // The periodic check is at most once a minute.
        assertEquals(30, fixture.repository.access(cloudSensor, fresh = true).days)
        assertEquals(2, checks)
        refused = true
        try { fixture.repository.access(cloudSensor, fresh = true); fail("A refused allowance must not reopen the archive") }
        catch (error: HistoryFailure.Http) { assertEquals(403, error.status) }
        // Offline, the saved allowance still opens the archive, but not after a refused page.
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            throw java.io.IOException("offline")
        }
        try { fixture.repository.access(cloudSensor, fresh = true); fail("Only the server's answer may reopen the archive") }
        catch (_: java.io.IOException) { }
    }
    @Test fun `rolling export window ends at server time and an offline export keeps the drawn window`() = kotlinx.coroutines.runBlocking {
        val server = 1_800_000_000L; val phone = server - 86400 // The phone is a day behind.
        val fixture = Fixture(wallMillis = phone * 1000); var online = false
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            if (!online) throw java.io.IOException("offline")
            fixture.clock.observe(endpoint, httpDate(server)); 92
        }
        val access = fixture.repository.access(cloudSensor, cachedFirst = true)
        val drawn = HistoryWindow(phone - 3600, phone)
        assertEquals(drawn, fixture.repository.exportWindow(access, drawn, true))
        online = true
        assertEquals(HistoryWindow(server - 3600, server), fixture.repository.exportWindow(access, drawn, true))
    }
    @Test fun `custom export clips to the current server allowance and rejects an expired selection`() = kotlinx.coroutines.runBlocking {
        val server = 1_800_000_000L
        val fixture = Fixture()
        fixture.clock.observe(endpoint, httpDate(server))
        val access = fixture.repository.access(cloudSensor, cachedFirst = true)
        val earliest = server - 92 * 86400L
        assertEquals(HistoryWindow(earliest, earliest + 60),
            fixture.repository.exportWindow(access, HistoryWindow(earliest - 60, earliest + 60), false))
        try {
            fixture.repository.exportWindow(access, HistoryWindow(earliest - 120, earliest - 1), false)
            fail("Expired selections cannot export stored rows")
        } catch (_: HistoryFailure.ClockChanged) { }
        fixture.repository.checkExportAccess(access)
        com.ruuvi.station.database.domain.SensorSettingsRepository().updateHistoryAllowance(cloudSensor, 10)
        try { fixture.repository.checkExportAccess(access); fail("Shortened plan must stop publication") }
        catch (_: HistoryFailure.ClockChanged) { }
        org.mockito.kotlin.whenever(fixture.tokens.getTokenInfo()).thenReturn(null)
        try { fixture.repository.checkExportAccess(access); fail("Signed out export must stop publication") }
        catch (_: HistoryFailure.Access) { }
    }

    @Test fun `sign out and removed sensors leave no archive behind while the current session keeps its own`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(); val removed = "FA:00:00:00:00:02"; val window = HistoryWindow(100, 200)
        val earlierLogin = HistoryPageCache.hash("${session.email}|earlier-token|$endpoint")
        for ((scope, id) in listOf(sessionScope to cloudSensor, sessionScope to removed, earlierLogin to cloudSensor))
            fixture.pages().save(HistoryPage(id, listOf(HistoryReading(200, "00", null))),
                HistoryQuery(id, window, HistoryMode.DENSE), window, scope, 1000)
        // Sync time: no server clock is known yet, and the sweep does not need one.
        fixture.repository.pruneCache()
        assertEquals(1, fixture.pages().candidates(sessionScope, cloudSensor, 1000).size)
        assertTrue(fixture.pages().candidates(sessionScope, removed, 1000).isEmpty())
        assertTrue(fixture.pages().candidates(earlierLogin, cloudSensor, 1000).isEmpty())
        org.mockito.kotlin.whenever(fixture.tokens.getTokenInfo()).thenReturn(null)
        fixture.repository.removeObsolete()
        assertTrue(fixture.archive.walkTopDown().none { it.name == "index.json" })
    }
    @Test fun `clear by sensor deletes saved pages with the feature off and creates nothing without an archive`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(enabled = false); val window = HistoryWindow(100, 200)
        fixture.repository.remove(cloudSensor)
        assertFalse(java.io.File(fixture.archive, "RuuviGraphHistory-v4").exists())
        fixture.pages().save(HistoryPage(cloudSensor, listOf(HistoryReading(200, "00", null))),
            HistoryQuery(cloudSensor, window, HistoryMode.DENSE), window, sessionScope, 1000)
        // A sensor that is not a cloud sensor has no archive to clear or mark.
        fixture.repository.remove("FA:00:00:00:00:09")
        assertEquals(1, fixture.archive.walkTopDown().count { it.name == "index.json" })
        fixture.repository.remove(cloudSensor)
        assertTrue(fixture.pages().candidates(sessionScope, cloudSensor, 1000).isEmpty())
    }
    @Test fun `allowance is stored under the session that asked for it`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture()
        val next = com.ruuvi.station.network.data.NetworkTokenInfo("other@example.invalid", "other-token")
        // The account changes between two reads of the session.
        org.mockito.kotlin.whenever(fixture.tokens.getTokenInfo()).thenReturn(session, next)
        assertEquals(sessionScope, fixture.repository.access(cloudSensor, cachedFirst = true).scope)
    }
    @Test fun `a history request carries the token of the session that passed its scope check`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(); val sent = mutableListOf<String>()
        val access = fixture.repository.access(cloudSensor, cachedFirst = true)
        org.mockito.kotlin.whenever(fixture.transport.load(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            sent += it.getArgument<String>(2); HistoryPage(cloudSensor, emptyList())
        }
        val next = com.ruuvi.station.network.data.NetworkTokenInfo("other@example.invalid", "other-token")
        // The account changes right after the page request's check; the export's own check was the first read.
        org.mockito.kotlin.whenever(fixture.tokens.getTokenInfo()).thenReturn(session, session, next)
        try { fixture.repository.records(access, HistoryWindow(1_699_996_400, 1_700_000_000)) { }; fail("The response belongs to no current session") }
        catch (_: HistoryFailure.Access) { }
        assertEquals(listOf(session.token), sent)
    }
    @Test fun `the request that gives a preview its server time also stores the plan it reports`() = kotlinx.coroutines.runBlocking {
        val server = 1_700_000_000L
        val fixture = Fixture(wallMillis = server * 1000); var online = false; var checks = 0
        org.mockito.kotlin.whenever(fixture.local.readHistoryPage(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull()))
            .thenReturn(HistoryLocalPage(emptyList(), null))
        org.mockito.kotlin.whenever(fixture.transport.allowance(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            checks++
            if (!online) throw java.io.IOException("offline")
            fixture.clock.observe(endpoint, httpDate(server)); 30
        }
        // The periodic check fails offline, so the saved plan opens the cached preview.
        val access = fixture.repository.access(cloudSensor)
        assertEquals(92, access.days)
        online = true
        try {
            fixture.repository.snapshots(access, HistoryWindow(server - 3600, server), listOf("t"),
                HistoryRefresh.opening(server * 1000)) { emptyMap() }.collect()
            fail("The preview must restart with server time")
        } catch (_: HistoryFailure.ClockChanged) { }
        // Inside the polling minute the restart asks nothing: it must already know the plan.
        assertEquals(30, fixture.repository.access(cloudSensor).days)
        assertEquals(2, checks)
    }
    @Test fun `a plan shortened by sync restarts the graph and stops the export without ending access`() = kotlinx.coroutines.runBlocking {
        val fixture = Fixture(); val window = HistoryWindow(1_699_996_400, 1_700_000_000)
        org.mockito.kotlin.whenever(fixture.local.readHistoryPage(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull()))
            .thenReturn(HistoryLocalPage(emptyList(), null))
        org.mockito.kotlin.whenever(fixture.transport.load(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())) doAnswer {
            HistoryPage(cloudSensor, emptyList())
        }
        val access = fixture.repository.access(cloudSensor, cachedFirst = true)
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        // A longer or an unknown plan than the one in use changes nothing.
        for (days in listOf("731", "NULL")) {
            database.execSQL("UPDATE SensorSettings SET maxHistoryDays = $days WHERE id = '$cloudSensor'")
            fixture.repository.records(access, window) { }
        }
        database.execSQL("UPDATE SensorSettings SET maxHistoryDays = 30 WHERE id = '$cloudSensor'")
        // Not HistoryFailure.Access: that reports lost access and deletes the sensor's archive.
        try { fixture.repository.records(access, window) { }; fail("An export of the longer window must stop") }
        catch (_: HistoryFailure.ClockChanged) { }
        try {
            fixture.repository.snapshots(access, window, listOf("t"), HistoryRefresh.opening(0)) { emptyMap() }.collect()
            fail("The graph must restart with the shorter window")
        } catch (_: HistoryFailure.ClockChanged) { }
    }
    @Test fun `cloud readings wait for server time whether or not longer history is enabled`() {
        for (enabled in listOf(true, false)) {
            val fixture = Fixture(enabled = enabled)
            assertNull(fixture.repository.pruningMillis())
            fixture.clock.observe(endpoint, httpDate(1_800_000_000))
            assertEquals(1_800_000_000_000L, fixture.repository.pruningMillis())
        }
    }
    @Test fun `allowance migration is additive and works with earlier experimental schema`() {
        val database = FlowManager.getDatabase(LocalDatabase::class.java).writableDatabase
        database.execSQL("DROP TABLE SensorSettings")
        database.execSQL("CREATE TABLE SensorSettings (id TEXT PRIMARY KEY, name TEXT)")
        database.execSQL("INSERT INTO SensorSettings VALUES ('synthetic','Preserved')")
        LocalDatabase.Migration46HistoryAllowance().migrate(database)
        LocalDatabase.Migration46HistoryAllowance().migrate(database)
        database.rawQuery("SELECT name, maxHistoryDays, imageUrl FROM SensorSettings", null).use { cursor ->
            assertTrue(cursor.moveToFirst()); assertEquals("Preserved",cursor.getString(0)); assertTrue(cursor.isNull(1)); assertTrue(cursor.isNull(2))
        }
    }
}
