package dev.andreicosovan.tempustrace.sync

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.data.Break
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.data.WorkDay
import dev.andreicosovan.tempustrace.sync.api.BreakPayload
import dev.andreicosovan.tempustrace.sync.api.RemoteBreak
import dev.andreicosovan.tempustrace.sync.api.RemoteSettings
import dev.andreicosovan.tempustrace.sync.api.RemoteWorkDay
import dev.andreicosovan.tempustrace.sync.api.SettingsPayload
import dev.andreicosovan.tempustrace.sync.api.SyncPullResponse
import dev.andreicosovan.tempustrace.sync.api.SyncPushRequest
import dev.andreicosovan.tempustrace.sync.api.WorkDayPayload
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.decodeFromJsonElement
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncRepositoryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var session: InMemoryAuthSessionStore
    private lateinit var syncState: SyncStateStore
    private lateinit var preferences: UserPreferencesRepository
    private lateinit var repository: SyncRepository
    private val posts = mutableListOf<SyncPushRequest>()
    private var preferenceChanges = 0

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
        session = InMemoryAuthSessionStore()
        session.save(sampleAuthResponse())
        syncState = SyncStateStore.from(newStore("sync"))
        preferenceChanges = 0
        preferences = UserPreferencesRepository(
            dataStore = newStore("settings"),
            nowMillis = { 1_000L },
            syncStateStore = syncState,
            onLocalChange = { preferenceChanges++ }
        )
        repository = SyncRepository(
            api = testApi(server.url("/").toString(), session),
            database = database,
            preferences = preferences,
            syncState = syncState,
            sessionStore = session,
            json = SyncJson.instance,
            nowMillis = { 90_000L }
        )
        posts.clear()
    }

    @After
    fun tearDown() {
        database.close()
        server.close()
    }

    @Test
    fun signedOutSyncDoesNotCallTheNetwork() = runBlocking {
        session.clearSession()
        script(onGet = { emptyPull() })

        val result = repository.syncNow()

        assertTrue(result is SyncNowResult.SignedOut)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun pushSendsWorkDaysBeforeBreaksThenSettings() = runBlocking {
        val day = insertDay(syncId = "day-1", updatedAt = 5_000)
        insertBreak(day.id, syncId = "break-1", updatedAt = 5_000)
        preferences.updateWorkStartTime("08:30")
        script(onGet = { emptyPull(cursor = 3) })

        val result = repository.syncNow()

        assertTrue(result is SyncNowResult.Success)
        assertEquals(listOf("workDay", "break", "settings"), posts.map { it.mutations.single().entity })
        val workDay = posts[0].mutations.single()
        val breakMutation = posts[1].mutations.single()
        val settings = posts[2].mutations.single()
        assertEquals("day-1", workDay.id)
        assertEquals(5_000L, workDay.updatedAt)
        assertNull(workDay.deletedAt)
        val workPayload = SyncJson.instance.decodeFromJsonElement<WorkDayPayload>(workDay.payload)
        assertEquals("2026-12-11", workPayload.date)
        assertEquals("09:00:00", workPayload.startTime)
        assertEquals("17:00:00", workPayload.endTime)
        assertEquals(480, workPayload.targetMinutes)
        val breakPayload = SyncJson.instance.decodeFromJsonElement<BreakPayload>(breakMutation.payload)
        assertEquals("day-1", breakPayload.workDayId)
        assertEquals("11:00:00", breakPayload.startTime)
        assertEquals("11:18:00", breakPayload.endTime)
        assertEquals(18, breakPayload.durationMinutes)
        assertEquals(SyncRepository.SETTINGS_ENTITY_ID, settings.id)
        val settingsPayload = SyncJson.instance.decodeFromJsonElement<SettingsPayload>(settings.payload)
        assertEquals("08:30", settingsPayload.defaultWorkStartTime)
        assertEquals("17:00", settingsPayload.defaultWorkEndTime)
        assertEquals(480, settingsPayload.dailyTargetMinutes)
        assertFalse(database.workDayDao().getWorkDayBySyncId("day-1")!!.dirty)
        assertFalse(database.breakDao().getBreakBySyncId("break-1")!!.dirty)
        assertFalse(syncState.current().settingsDirty)
        assertEquals(3L, syncState.cursor())
        assertEquals(90_000L, syncState.current().lastSyncAt)
    }

    @Test
    fun softDeletePushKeepsTheFullPayload() = runBlocking {
        val day = insertDay(syncId = "day-deleted", updatedAt = 4_000)
        database.workDayDao().softDeleteWorkDay(day.id, deletedAt = 6_000, updatedAt = 6_000)
        runBlocking { syncState.markSettingsPushed(0) }
        script(onGet = { emptyPull() })

        repository.syncNow()

        val mutation = posts.single().mutations.single()
        assertEquals("workDay", mutation.entity)
        assertEquals(6_000L, mutation.deletedAt)
        assertEquals(6_000L, mutation.updatedAt)
        val payload = SyncJson.instance.decodeFromJsonElement<WorkDayPayload>(mutation.payload)
        assertEquals("2026-12-11", payload.date)
        assertEquals("09:00:00", payload.startTime)
        assertEquals("17:00:00", payload.endTime)
    }

    @Test
    fun workDayBatchesStayAheadOfBreaks() = runBlocking {
        runBlocking { syncState.markSettingsPushed(0) }
        repeat(101) { index ->
            insertDay(
                syncId = "day-$index",
                updatedAt = index.toLong(),
                date = LocalDate.of(2024, 1, 1).plusDays(index.toLong())
            )
        }
        val parent = database.workDayDao().getWorkDayBySyncId("day-0")!!
        insertBreak(parent.id, syncId = "break-late", updatedAt = 500)
        script(onGet = { emptyPull() })

        repository.syncNow()

        assertEquals(3, posts.size)
        assertEquals(100, posts[0].mutations.size)
        assertEquals(1, posts[1].mutations.size)
        assertTrue(posts[0].mutations.all { it.entity == "workDay" })
        assertTrue(posts[1].mutations.all { it.entity == "workDay" })
        assertEquals("break", posts[2].mutations.single().entity)
    }

    @Test
    fun conflictResponseIsRetriedWithTheSameMutationId() = runBlocking {
        insertDay(syncId = "day-conflict", updatedAt = 11)
        runBlocking { syncState.markSettingsPushed(0) }
        val attempts = AtomicInteger()
        script(
            onPost = { request, _ ->
                if (attempts.getAndIncrement() == 0) {
                    jsonResponse("""{"error":"sync_conflict"}""", 409)
                } else {
                    appliedPush(request)
                }
            },
            onGet = { emptyPull(cursor = 8) }
        )

        val result = repository.syncNow()

        assertTrue(result is SyncNowResult.Success)
        assertEquals(2, attempts.get())
        assertEquals(posts[0].mutations.single().mutationId, posts[1].mutations.single().mutationId)
        assertFalse(database.workDayDao().getWorkDayBySyncId("day-conflict")!!.dirty)
    }

    @Test
    fun rejectedMutationsStayDirty() = runBlocking {
        insertDay(syncId = "day-rejected", updatedAt = 12)
        runBlocking { syncState.markSettingsPushed(0) }
        script(
            onPost = { request, _ -> appliedPush(request, statuses = listOf("rejected")) },
            onGet = { emptyPull() }
        )

        repository.syncNow()

        assertTrue(database.workDayDao().getWorkDayBySyncId("day-rejected")!!.dirty)
    }

    @Test
    fun successfulStatusesClearDirtyOnlyWhenTheRowIsUnchanged() = runBlocking {
        listOf("applied", "duplicate", "ignored_stale", "conflict_resolved").forEachIndexed { index, _ ->
            insertDay(syncId = "status-$index", updatedAt = index.toLong() + 1, date = LocalDate.of(2026, 2, index + 1))
        }
        runBlocking { syncState.markSettingsPushed(0) }
        script(
            onPost = { request, _ ->
                appliedPush(
                    request,
                    statuses = listOf("applied", "duplicate", "ignored_stale", "conflict_resolved")
                )
            },
            onGet = { emptyPull() }
        )

        repository.syncNow()

        assertTrue(
            (0..3).all { index ->
                database.workDayDao().getWorkDayBySyncId("status-$index")!!.dirty.not()
            }
        )
    }

    @Test
    fun dirtyFlagSurvivesWhenTheRowChangesDuringPush() = runBlocking {
        val day = insertDay(syncId = "day-race", updatedAt = 20, end = LocalTime.of(17, 0))
        runBlocking { syncState.markSettingsPushed(0) }
        script(
            onPost = { request, _ ->
                runBlocking {
                    val current = database.workDayDao().getWorkDayByIdAny(day.id)!!
                    database.workDayDao().updateWorkDay(
                        current.copy(endTime = LocalTime.of(18, 30), updatedAt = 99, dirty = true)
                    )
                }
                appliedPush(request)
            },
            onGet = { emptyPull(cursor = 2) }
        )

        repository.syncNow()

        val stored = database.workDayDao().getWorkDayBySyncId("day-race")!!
        assertEquals(LocalTime.of(18, 30), stored.endTime)
        assertEquals(99L, stored.updatedAt)
        assertTrue(stored.dirty)
    }

    @Test
    fun pullPagesThroughHasMoreAndAppliesTombstones() = runBlocking {
        runBlocking { syncState.markSettingsPushed(0) }
        val remoteMillis = Instant.parse("2026-12-11T18:00:00Z").toEpochMilli()
        insertDay(syncId = "existing-tombstone", updatedAt = remoteMillis - 10, dirty = false)
        script(
            onGet = { request ->
                val since = request.url.queryParameter("since")
                when (since) {
                    "0" -> jsonResponse(
                        encode(
                            SyncPullResponse(
                                workDays = listOf(
                                    remoteDay(
                                        id = "page-day",
                                        updatedAt = "2026-12-11T12:00:00Z",
                                        serverSeq = 10
                                    )
                                ),
                                nextCursor = 10,
                                hasMore = true
                            )
                        )
                    )
                    else -> jsonResponse(
                        encode(
                            SyncPullResponse(
                                workDays = listOf(
                                    remoteDay(
                                        id = "existing-tombstone",
                                        updatedAt = "2026-12-11T18:00:00Z",
                                        deletedAt = "2026-12-11T18:00:00Z",
                                        serverSeq = 20
                                    ),
                                    remoteDay(
                                        id = "new-tombstone",
                                        updatedAt = "2026-12-11T18:05:00Z",
                                        deletedAt = "2026-12-11T18:05:00Z",
                                        serverSeq = 21
                                    )
                                ),
                                breaks = listOf(
                                    remoteBreak(
                                        id = "page-break",
                                        workDayId = "page-day",
                                        updatedAt = "2026-12-11T12:05:00Z",
                                        serverSeq = 22
                                    )
                                ),
                                nextCursor = 25,
                                hasMore = false
                            )
                        )
                    )
                }
            }
        )

        val result = repository.syncNow()

        assertTrue(result is SyncNowResult.Success)
        assertEquals(listOf("0", "10"), server.takeRequest().let { first ->
            val second = server.takeRequest()
            listOf(
                first.url.queryParameter("since"),
                second.url.queryParameter("since")
            )
        })
        assertEquals(25L, syncState.cursor())
        val created = database.workDayDao().getWorkDayBySyncId("page-day")!!
        assertFalse(created.dirty)
        assertNull(created.deletedAt)
        val linked = database.breakDao().getBreakBySyncId("page-break")!!
        assertEquals(created.id, linked.workDayId)
        assertFalse(linked.dirty)
        assertNull(database.workDayDao().getWorkDayById(database.workDayDao().getWorkDayBySyncId("existing-tombstone")!!.id))
        val freshTombstone = database.workDayDao().getWorkDayBySyncId("new-tombstone")!!
        assertEquals(Instant.parse("2026-12-11T18:05:00Z").toEpochMilli(), freshTombstone.deletedAt)
        assertFalse(freshTombstone.dirty)
        assertNull(database.workDayDao().getWorkDayById(freshTombstone.id))
    }

    @Test
    fun pullUsesLastWriteWinsAndLeavesANewerDirtyRowAlone() = runBlocking {
        val remoteMillis = Instant.parse("2026-12-11T18:00:00Z").toEpochMilli()
        insertDay(syncId = "newer-dirty", updatedAt = remoteMillis + 5_000, end = LocalTime.of(18, 0))
        insertDay(
            syncId = "older-dirty",
            updatedAt = remoteMillis - 5_000,
            end = LocalTime.of(8, 0),
            date = LocalDate.of(2026, 12, 12)
        )
        insertDay(
            syncId = "newer-clean",
            updatedAt = remoteMillis + 9_000,
            end = LocalTime.of(19, 0),
            dirty = false,
            date = LocalDate.of(2026, 12, 13)
        )
        insertDay(
            syncId = "equal-dirty",
            updatedAt = remoteMillis,
            end = LocalTime.of(7, 0),
            date = LocalDate.of(2026, 12, 14)
        )
        runBlocking { syncState.markSettingsPushed(0) }
        script(
            onPost = { request, _ -> appliedPush(request, statuses = List(request.mutations.size) { "rejected" }) },
            onGet = {
                jsonResponse(
                    encode(
                        SyncPullResponse(
                            workDays = listOf(
                                remoteDay("newer-dirty", end = "17:00:00", updatedAt = "2026-12-11T18:00:00Z", serverSeq = 1),
                                remoteDay("older-dirty", end = "15:00:00", updatedAt = "2026-12-11T18:00:00Z", serverSeq = 2, date = "2026-12-12"),
                                remoteDay("newer-clean", end = "10:00:00", updatedAt = "2026-12-11T18:00:00Z", serverSeq = 3, date = "2026-12-13"),
                                remoteDay("equal-dirty", end = "16:00:00", updatedAt = "2026-12-11T18:00:00Z", serverSeq = 4, date = "2026-12-14")
                            ),
                            nextCursor = 4,
                            hasMore = false
                        )
                    )
                )
            }
        )

        repository.syncNow()

        val newerDirty = database.workDayDao().getWorkDayBySyncId("newer-dirty")!!
        assertEquals(LocalTime.of(18, 0), newerDirty.endTime)
        assertTrue(newerDirty.dirty)
        val olderDirty = database.workDayDao().getWorkDayBySyncId("older-dirty")!!
        assertEquals(LocalTime.of(15, 0), olderDirty.endTime)
        assertFalse(olderDirty.dirty)
        assertEquals(remoteMillis, olderDirty.updatedAt)
        val newerClean = database.workDayDao().getWorkDayBySyncId("newer-clean")!!
        assertEquals(LocalTime.of(19, 0), newerClean.endTime)
        assertFalse(newerClean.dirty)
        val equalDirty = database.workDayDao().getWorkDayBySyncId("equal-dirty")!!
        assertEquals(LocalTime.of(16, 0), equalDirty.endTime)
        assertFalse(equalDirty.dirty)
    }

    @Test
    fun remoteSettingsWinWithoutMarkingThemDirtyAgain() = runBlocking {
        preferences.updateWorkStartTime("08:15")
        val editedAt = preferences.current().settingsUpdatedAt
        syncState.markSettingsPushed(editedAt)
        val changesAfterEdit = preferenceChanges
        val remoteUpdatedAt = "2026-08-01T00:00:00Z"
        script(
            onGet = {
                jsonResponse(
                    encode(
                        SyncPullResponse(
                            settings = RemoteSettings(
                                userId = "11111111-1111-1111-1111-111111111111",
                                defaultWorkStartTime = "07:45",
                                defaultWorkEndTime = "16:15",
                                defaultFirstBreakDuration = 20,
                                defaultSecondBreakDuration = 40,
                                updatedAt = remoteUpdatedAt,
                                serverSeq = 9
                            ),
                            nextCursor = 9,
                            hasMore = false
                        )
                    )
                )
            }
        )

        repository.syncNow()

        val stored = preferences.current()
        assertEquals("07:45", stored.defaultWorkStartTime)
        assertEquals("16:15", stored.defaultWorkEndTime)
        assertEquals(20, stored.defaultFirstBreakDuration)
        assertEquals(40, stored.defaultSecondBreakDuration)
        assertEquals(480, stored.dailyTargetMinutes)
        assertEquals(Instant.parse(remoteUpdatedAt).toEpochMilli(), stored.settingsUpdatedAt)
        assertFalse(syncState.current().settingsDirty)
        assertEquals(Instant.parse(remoteUpdatedAt).toEpochMilli(), syncState.current().lastPushedSettingsUpdatedAt)
        assertEquals(changesAfterEdit, preferenceChanges)
        assertTrue(posts.isEmpty())
    }

    @Test
    fun pullWithoutOptionalTargetFieldsFallsBackToLocalOr480() = runBlocking {
        preferences.updateDailyTargetMinutes(450)
        val editedAt = preferences.current().settingsUpdatedAt
        syncState.markSettingsPushed(editedAt)
        insertDay(syncId = "local-day", updatedAt = 1_000, dirty = false, targetMinutes = 420)
        script(
            onGet = {
                jsonResponse(
                    """
                    {
                      "workDays": [
                        {
                          "id": "local-day",
                          "date": "2026-12-11",
                          "startTime": "09:00:00",
                          "endTime": "17:00:00",
                          "updatedAt": "2026-12-11T18:00:00Z",
                          "deletedAt": null,
                          "serverSeq": 1
                        },
                        {
                          "id": "new-day",
                          "date": "2026-12-12",
                          "startTime": "09:00:00",
                          "endTime": "16:00:00",
                          "updatedAt": "2026-12-11T18:00:00Z",
                          "deletedAt": null,
                          "serverSeq": 2
                        }
                      ],
                      "breaks": [],
                      "settings": {
                        "userId": "11111111-1111-1111-1111-111111111111",
                        "defaultWorkStartTime": "07:45",
                        "defaultWorkEndTime": "16:15",
                        "defaultFirstBreakDuration": 20,
                        "defaultSecondBreakDuration": 40,
                        "updatedAt": "2026-12-12T00:00:00Z",
                        "serverSeq": 3
                      },
                      "nextCursor": 3,
                      "hasMore": false
                    }
                    """.trimIndent()
                )
            }
        )

        repository.syncNow()

        assertEquals(420, database.workDayDao().getWorkDayBySyncId("local-day")!!.targetMinutes)
        assertEquals(480, database.workDayDao().getWorkDayBySyncId("new-day")!!.targetMinutes)
        assertEquals(450, preferences.current().dailyTargetMinutes)
        assertEquals("07:45", preferences.current().defaultWorkStartTime)
    }

    @Test
    fun pullAppliesRemoteTargetFieldsWhenPresent() = runBlocking {
        runBlocking { syncState.markSettingsPushed(0) }
        script(
            onGet = {
                jsonResponse(
                    encode(
                        SyncPullResponse(
                            workDays = listOf(
                                remoteDay(
                                    id = "remote-target",
                                    updatedAt = "2026-12-11T18:00:00Z",
                                    serverSeq = 1,
                                    targetMinutes = 390
                                )
                            ),
                            settings = RemoteSettings(
                                userId = "11111111-1111-1111-1111-111111111111",
                                defaultWorkStartTime = "08:00",
                                defaultWorkEndTime = "16:00",
                                defaultFirstBreakDuration = 15,
                                defaultSecondBreakDuration = 30,
                                dailyTargetMinutes = 390,
                                updatedAt = "2026-12-12T00:00:00Z",
                                serverSeq = 2
                            ),
                            nextCursor = 2,
                            hasMore = false
                        )
                    )
                )
            }
        )

        repository.syncNow()

        assertEquals(390, database.workDayDao().getWorkDayBySyncId("remote-target")!!.targetMinutes)
        assertEquals(390, preferences.current().dailyTargetMinutes)
    }

    @Test
    fun olderRemoteSettingsDoNotClobberANewerLocalEdit() = runBlocking {
        preferences.updateWorkStartTime("06:05")
        script(
            onPost = { request, _ -> appliedPush(request, statuses = listOf("rejected")) },
            onGet = {
                jsonResponse(
                    encode(
                        SyncPullResponse(
                            settings = RemoteSettings(
                                userId = "11111111-1111-1111-1111-111111111111",
                                defaultWorkStartTime = "09:00",
                                defaultWorkEndTime = "17:00",
                                defaultFirstBreakDuration = 18,
                                defaultSecondBreakDuration = 36,
                                updatedAt = "1970-01-01T00:00:01Z",
                                serverSeq = 1
                            ),
                            nextCursor = 1,
                            hasMore = false
                        )
                    )
                )
            }
        )

        repository.syncNow()

        assertEquals("06:05", preferences.current().defaultWorkStartTime)
        assertTrue(syncState.current().settingsDirty)
        assertEquals("settings", posts.single().mutations.single().entity)
    }

    private fun script(
        onPost: (SyncPushRequest, Int) -> MockResponse = { request, _ -> appliedPush(request) },
        onGet: (RecordedRequest) -> MockResponse
    ) {
        val postCount = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.method == "POST") {
                    val body = SyncJson.instance.decodeFromString<SyncPushRequest>(request.body!!.utf8())
                    posts += body
                    onPost(body, postCount.getAndIncrement())
                } else {
                    onGet(request)
                }
            }
        }
    }

    private suspend fun insertDay(
        syncId: String,
        updatedAt: Long,
        end: LocalTime? = LocalTime.of(17, 0),
        date: LocalDate = LocalDate.of(2026, 12, 11),
        dirty: Boolean = true,
        targetMinutes: Int = 480
    ): WorkDay {
        val id = database.workDayDao().insertWorkDay(
            WorkDay(
                date = date,
                startTime = LocalTime.of(9, 0),
                endTime = end,
                targetMinutes = targetMinutes,
                syncId = syncId,
                updatedAt = updatedAt,
                deletedAt = null,
                dirty = dirty
            )
        )
        return database.workDayDao().getWorkDayByIdAny(id)!!
    }

    private suspend fun insertBreak(workDayId: Long, syncId: String, updatedAt: Long) {
        database.breakDao().insertBreak(
            Break(
                workDayId = workDayId,
                startTime = LocalTime.of(11, 0),
                endTime = LocalTime.of(11, 18),
                durationMinutes = 18,
                syncId = syncId,
                updatedAt = updatedAt,
                deletedAt = null,
                dirty = true
            )
        )
    }

    private fun remoteDay(
        id: String,
        updatedAt: String,
        serverSeq: Long,
        end: String? = "17:00:00",
        deletedAt: String? = null,
        date: String = "2026-12-11",
        targetMinutes: Int? = null
    ): RemoteWorkDay {
        return RemoteWorkDay(
            id = id,
            date = date,
            startTime = "09:00:00",
            endTime = end,
            targetMinutes = targetMinutes,
            updatedAt = updatedAt,
            deletedAt = deletedAt,
            serverSeq = serverSeq
        )
    }

    private fun remoteBreak(
        id: String,
        workDayId: String,
        updatedAt: String,
        serverSeq: Long
    ): RemoteBreak {
        return RemoteBreak(
            id = id,
            workDayId = workDayId,
            startTime = "11:00:00",
            endTime = "11:18:00",
            durationMinutes = 18,
            updatedAt = updatedAt,
            deletedAt = null,
            serverSeq = serverSeq
        )
    }

    private fun newStore(name: String) = PreferenceDataStoreFactory.create(
        produceFile = { File(context.cacheDir, "$name-${UUID.randomUUID()}.preferences_pb") }
    )
}
