package dev.andreicosovan.tempustrace.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppDatabaseMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "migration-test.db"
    private val uuidPattern = Regex(
        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
    )

    @Before
    fun deletePreviousDatabase() {
        context.deleteDatabase(databaseName)
    }

    @After
    fun cleanup() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrate1To2_backfillsUniqueSyncIdsAndKeepsRows() = runBlocking {
        createVersion1Database(
            workDays = listOf(
                v1WorkDay(date = "2026-09-23", start = "09:00", end = "17:00"),
                v1WorkDay(date = "2026-09-24", start = "08:00", end = "16:00")
            ),
            breaks = listOf(
                v1Break(workDayId = 1, start = "11:00", end = "11:18", minutes = 18),
                v1Break(workDayId = 1, start = "13:00", end = "13:36", minutes = 36),
                v1Break(workDayId = 2, start = "12:00", end = "12:30", minutes = 30)
            )
        )

        val database = openMigratedDatabase()
        try {
            assertEquals(3L, database.longQuery("PRAGMA user_version"))

            val days = database.workDayDao().getAllWorkDays().first()
            assertEquals(listOf(LocalDate.of(2026, 9, 24), LocalDate.of(2026, 9, 23)), days.map { day -> day.date })
            assertEquals(listOf(2L, 1L), days.map { day -> day.id })
            assertTrue(days.all { day -> day.deletedAt == null && day.dirty && day.updatedAt > 0 })
            assertTrue(days.all { day -> uuidPattern.matches(day.syncId) })
            assertTrue(days.all { day -> day.targetMinutes == 480 })
            assertEquals(2, days.map { day -> day.syncId }.toSet().size)

            val firstBreaks = database.breakDao().getBreaksForWorkDay(1).first()
            assertEquals(listOf(1L, 2L), firstBreaks.map { entry -> entry.id })
            assertEquals(listOf(18, 36), firstBreaks.map { entry -> entry.durationMinutes })
            assertEquals(LocalTime.of(11, 0), firstBreaks[0].startTime)
            assertTrue(firstBreaks.all { entry -> entry.deletedAt == null && entry.dirty && entry.updatedAt > 0 })
            assertTrue(firstBreaks.all { entry -> uuidPattern.matches(entry.syncId) })

            val secondBreaks = database.breakDao().getBreaksForWorkDay(2).first()
            assertEquals(listOf(3L), secondBreaks.map { entry -> entry.id })
            val syncIds = (days.map { day -> day.syncId } + firstBreaks.map { entry -> entry.syncId } +
                secondBreaks.map { entry -> entry.syncId })
            assertEquals(syncIds.size, syncIds.toSet().size)

            val withBreaks = database.workDayDao().getWorkDayWithBreaks(1).first()
            assertEquals(2, withBreaks.breaks.size)
            assertNull(withBreaks.workDay.deletedAt)

            val newId = database.workDayDao().insertWorkDay(
                WorkDay(
                    date = LocalDate.of(2026, 9, 25),
                    startTime = LocalTime.of(9, 0),
                    endTime = LocalTime.of(17, 0),
                    syncId = "post-migration-sync"
                )
            )
            assertTrue(newId > 2L)
        } finally {
            database.close()
        }
    }

    @Test
    fun migrate1To2_acceptsAnEmptyDatabase() {
        createVersion1Database(emptyList(), emptyList())
        val database = openMigratedDatabase()
        try {
            assertEquals(3L, database.longQuery("PRAGMA user_version"))
            assertEquals(0L, database.longQuery("SELECT COUNT(*) FROM work_days"))
            assertEquals(0L, database.longQuery("SELECT COUNT(*) FROM breaks"))
            assertEquals(
                1L,
                database.longQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'index_work_days_syncId'"
                )
            )
            assertEquals(
                1L,
                database.longQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name = 'index_breaks_syncId'"
                )
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun migrate2To3_backfillsTargetMinutesWith480() = runBlocking {
        createVersion2Database(
            workDays = listOf(
                v2WorkDay(id = 1, date = "2026-09-23", start = "09:00", end = "17:00", syncId = "day-1"),
                v2WorkDay(id = 2, date = "2026-09-24", start = "08:00", end = "16:00", syncId = "day-2")
            )
        )

        val database = openMigratedDatabase()
        try {
            assertEquals(3L, database.longQuery("PRAGMA user_version"))
            val days = database.workDayDao().getAllWorkDays().first()
            assertEquals(listOf(2L, 1L), days.map { day -> day.id })
            assertEquals(listOf("day-2", "day-1"), days.map { day -> day.syncId })
            assertTrue(days.all { day -> day.targetMinutes == 480 })
            assertEquals(
                480L,
                database.longQuery("SELECT targetMinutes FROM work_days WHERE id = 1")
            )
        } finally {
            database.close()
        }
    }

    private fun createVersion1Database(
        workDays: List<String>,
        breaks: List<String>
    ) {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }

                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `work_days` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `date` TEXT NOT NULL, `startTime` TEXT NOT NULL, `endTime` TEXT)"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `breaks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `workDayId` INTEGER NOT NULL, `startTime` TEXT NOT NULL, `endTime` TEXT, `durationMinutes` INTEGER, FOREIGN KEY(`workDayId`) REFERENCES `work_days`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_breaks_workDayId` ON `breaks` (`workDayId`)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val db = helper.writableDatabase
        try {
            workDays.forEach { db.execSQL(it) }
            breaks.forEach { db.execSQL(it) }
        } finally {
            db.close()
        }
        helper.close()
    }

    private fun openMigratedDatabase(): AppDatabase {
        return Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .fallbackToDestructiveMigration(false)
            .allowMainThreadQueries()
            .build()
    }

    private fun createVersion2Database(workDays: List<String>) {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }

                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `work_days` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `date` TEXT NOT NULL, `startTime` TEXT NOT NULL, `endTime` TEXT, `syncId` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deletedAt` INTEGER, `dirty` INTEGER NOT NULL)"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `breaks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `workDayId` INTEGER NOT NULL, `startTime` TEXT NOT NULL, `endTime` TEXT, `durationMinutes` INTEGER, `syncId` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deletedAt` INTEGER, `dirty` INTEGER NOT NULL, FOREIGN KEY(`workDayId`) REFERENCES `work_days`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS `index_work_days_syncId` ON `work_days` (`syncId`)"
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_breaks_workDayId` ON `breaks` (`workDayId`)"
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS `index_breaks_syncId` ON `breaks` (`syncId`)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val db = helper.writableDatabase
        try {
            workDays.forEach { db.execSQL(it) }
        } finally {
            db.close()
        }
        helper.close()
    }

    private fun v2WorkDay(id: Long, date: String, start: String, end: String, syncId: String): String {
        return "INSERT INTO work_days (id, date, startTime, endTime, syncId, updatedAt, deletedAt, dirty) VALUES ($id, '$date', '$start', '$end', '$syncId', 1000, NULL, 0)"
    }

    private fun v1WorkDay(date: String, start: String, end: String): String {
        return "INSERT INTO work_days (date, startTime, endTime) VALUES ('$date', '$start', '$end')"
    }

    private fun v1Break(workDayId: Long, start: String, end: String, minutes: Int): String {
        return "INSERT INTO breaks (workDayId, startTime, endTime, durationMinutes) VALUES ($workDayId, '$start', '$end', $minutes)"
    }

    private fun AppDatabase.longQuery(sql: String): Long {
        query(SimpleSQLiteQuery(sql)).use { cursor ->
            check(cursor.moveToFirst())
            return cursor.getLong(0)
        }
    }
}
