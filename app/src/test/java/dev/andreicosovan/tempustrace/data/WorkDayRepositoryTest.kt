package dev.andreicosovan.tempustrace.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WorkDayRepositoryTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: WorkDayRepository
    private var now = 5_000L
    private var nextSyncId = 0

    private val date: LocalDate = LocalDate.of(2026, 9, 23)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .build()
        nextSyncId = 0
        now = 5_000L
        repository = WorkDayRepository(
            database,
            nowMillis = { now },
            newSyncId = { "sync-${nextSyncId++}" }
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun saveWritesSyncMetadataAndRefusesADuplicateDate() = runBlocking {
        assertTrue(saveDefaultDay())
        assertFalse(saveDefaultDay())

        val day = database.workDayDao().getWorkDayById(1)!!
        assertEquals(date, day.date)
        assertEquals("sync-0", day.syncId)
        assertEquals(5_000L, day.updatedAt)
        assertEquals(WorkTimeCalculator.DAILY_TARGET_MINUTES, day.targetMinutes)
        assertNull(day.deletedAt)
        assertTrue(day.dirty)
        assertEquals(1L, database.longQuery("SELECT COUNT(*) FROM work_days"))

        val breaks = database.breakDao().getBreaksForWorkDay(day.id).first()
        assertEquals(listOf("sync-1", "sync-2"), breaks.map { it.syncId })
        assertTrue(breaks.all { it.updatedAt == 5_000L && it.deletedAt == null && it.dirty })
        assertTrue(database.workDayDao().hasWorkDayForDate(date))
    }

    @Test
    fun updateMarksTheRowDirtyWithoutChangingSyncId() = runBlocking {
        saveDefaultDay()
        val saved = database.workDayDao().getWorkDayById(1)!!
        val savedBreak = database.breakDao().getBreaksForWorkDay(saved.id).first().first()

        now = 8_000L
        repository.updateWorkDay(saved.copy(endTime = LocalTime.of(18, 0)))
        repository.updateBreak(savedBreak.copy(durationMinutes = 20))

        val updated = database.workDayDao().getWorkDayById(saved.id)!!
        assertEquals(LocalTime.of(18, 0), updated.endTime)
        assertEquals(saved.targetMinutes, updated.targetMinutes)
        assertEquals(saved.syncId, updated.syncId)
        assertEquals(saved.id, updated.id)
        assertEquals(8_000L, updated.updatedAt)
        assertTrue(updated.dirty)

        val updatedBreak = database.breakDao().getBreaksForWorkDay(saved.id).first()
            .first { it.id == savedBreak.id }
        assertEquals(20, updatedBreak.durationMinutes)
        assertEquals(savedBreak.syncId, updatedBreak.syncId)
        assertEquals(8_000L, updatedBreak.updatedAt)
        assertTrue(updatedBreak.dirty)
    }

    @Test
    fun deleteHidesTheWorkDayAndBreaksUntilRestoreKeepsIds() = runBlocking {
        saveDefaultDay()
        val saved = repository.observeWorkDaysWithBreaks().first().single()
        assertEquals(2, saved.breaks.size)

        now = 6_000L
        repository.deleteWorkDay(saved.workDay.id)

        assertNull(database.workDayDao().getWorkDayById(saved.workDay.id))
        assertFalse(database.workDayDao().hasWorkDayForDate(date))
        assertTrue(database.workDayDao().getAllWorkDays().first().isEmpty())
        assertTrue(repository.observeWorkDaysWithBreaks().first().isEmpty())
        assertTrue(database.breakDao().getBreaksForWorkDay(saved.workDay.id).first().isEmpty())
        assertEquals(6_000L, database.longQuery("SELECT deletedAt FROM work_days WHERE id = ${saved.workDay.id}"))
        assertEquals(1L, database.longQuery("SELECT dirty FROM work_days WHERE id = ${saved.workDay.id}"))
        assertEquals(
            2L,
            database.longQuery(
                "SELECT COUNT(*) FROM breaks WHERE workDayId = ${saved.workDay.id} AND deletedAt = 6000 AND dirty = 1"
            )
        )

        now = 7_000L
        repository.restoreWorkDay(saved)

        val restored = database.workDayDao().getWorkDayById(saved.workDay.id)!!
        assertEquals(saved.workDay.id, restored.id)
        assertEquals(saved.workDay.syncId, restored.syncId)
        assertNull(restored.deletedAt)
        assertEquals(7_000L, restored.updatedAt)
        assertTrue(restored.dirty)
        assertEquals(1L, database.longQuery("SELECT COUNT(*) FROM work_days"))

        val restoredBreaks = database.breakDao().getBreaksForWorkDay(saved.workDay.id).first()
        assertEquals(saved.breaks.map { it.id }.sorted(), restoredBreaks.map { it.id }.sorted())
        assertEquals(saved.breaks.map { it.syncId }.toSet(), restoredBreaks.map { it.syncId }.toSet())
        assertTrue(restoredBreaks.all { it.deletedAt == null && it.dirty && it.updatedAt == 7_000L })
        assertEquals(listOf(restored), repository.observeWorkDaysWithBreaks().first().map { it.workDay })
    }

    @Test
    fun restoreDoesNothingWhenAnotherActiveEntryOwnsTheDate() = runBlocking {
        saveDefaultDay()
        val original = repository.observeWorkDaysWithBreaks().first().single()
        repository.deleteWorkDay(original.workDay.id)

        now = 9_000L
        assertTrue(
            repository.saveWorkDay(
                date,
                LocalTime.of(10, 0),
                LocalTime.of(15, 0),
                0,
                0
            )
        )
        repository.restoreWorkDay(original)

        val visible = repository.observeWorkDaysWithBreaks().first()
        assertEquals(1, visible.size)
        assertEquals(LocalTime.of(10, 0), visible.single().workDay.startTime)
        assertEquals(2L, database.longQuery("SELECT COUNT(*) FROM work_days"))
        assertEquals(
            1L,
            database.longQuery("SELECT COUNT(*) FROM work_days WHERE id = ${original.workDay.id} AND deletedAt IS NOT NULL")
        )
    }

    @Test
    fun softDeletedBreakIsExcludedFromUiAndCalculations() = runBlocking {
        saveDefaultDay()
        val saved = repository.observeWorkDaysWithBreaks().first().single()
        val hidden = saved.breaks.first { it.durationMinutes == 18 }

        now = 8_500L
        repository.updateBreak(hidden.copy(deletedAt = 8_500L))

        val visible = repository.observeWorkDaysWithBreaks().first().single()
        assertEquals(listOf(36), visible.breaks.map { it.durationMinutes })
        assertTrue(database.breakDao().getBreaksForWorkDay(saved.workDay.id).first().none { it.id == hidden.id })
        assertEquals(
            1L,
            database.longQuery("SELECT COUNT(*) FROM breaks WHERE id = ${hidden.id} AND deletedAt = 8500")
        )

        val stats = WorkTimeCalculator.stats(listOf(visible), date, DayOfWeek.MONDAY)
        assertEquals(444L, stats.totalWeekMinutes)
    }

    @Test
    fun saveSnapshotsTheCurrentTargetAndEditsKeepIt() = runBlocking {
        var currentTarget = 450
        val snapshotting = WorkDayRepository(
            database,
            nowMillis = { now },
            newSyncId = { "sync-${nextSyncId++}" },
            currentTargetMinutes = { currentTarget }
        )

        assertTrue(snapshotting.saveWorkDay(date, LocalTime.of(9, 0), LocalTime.of(17, 0), 18, 36))
        val saved = database.workDayDao().getWorkDayById(1)!!
        assertEquals(450, saved.targetMinutes)

        currentTarget = 420
        now = 8_000L
        snapshotting.updateWorkDay(saved.copy(endTime = LocalTime.of(18, 0), targetMinutes = 300))

        val updated = database.workDayDao().getWorkDayById(saved.id)!!
        assertEquals(LocalTime.of(18, 0), updated.endTime)
        assertEquals(450, updated.targetMinutes)
    }

    @Test
    fun writesNotifyTheSyncHook() = runBlocking {
        var notifications = 0
        val notifying = WorkDayRepository(database, nowMillis = { now }, newSyncId = { "sync-${nextSyncId++}" }) {
            notifications++
        }

        assertTrue(
            notifying.saveWorkDay(date, LocalTime.of(9, 0), LocalTime.of(17, 0), 18, 36)
        )
        assertFalse(
            notifying.saveWorkDay(date, LocalTime.of(9, 0), LocalTime.of(17, 0), 18, 36)
        )
        val saved = database.workDayDao().getWorkDayById(1)!!
        notifying.updateWorkDay(saved)
        notifying.deleteWorkDay(saved.id)
        notifying.restoreWorkDay(
            WorkDayWithBreaks(saved, emptyList())
        )
        notifying.restoreWorkDay(WorkDayWithBreaks(saved, emptyList()))

        assertEquals(4, notifications)
    }

    private suspend fun saveDefaultDay(): Boolean {
        return repository.saveWorkDay(
            date,
            LocalTime.of(9, 0),
            LocalTime.of(17, 0),
            18,
            36
        )
    }

    private fun AppDatabase.longQuery(sql: String): Long {
        query(SimpleSQLiteQuery(sql)).use { cursor ->
            check(cursor.moveToFirst())
            return cursor.getLong(0)
        }
    }
}
