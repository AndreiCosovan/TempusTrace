package dev.andreicosovan.tempustrace.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [WorkDay::class, Break::class],
    version = 3,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun workDayDao(): WorkDayDao
    abstract fun breakDao(): BreakDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private const val NEW_SYNC_ID_SQL =
            "lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-' || '4' || " +
                "substr(hex(randomblob(2)), 2) || '-' || substr('89ab', 1 + (abs(random()) % 4), 1) || " +
                "substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6)))"

        private const val MIGRATION_UPDATED_AT_SQL =
            "CAST(strftime('%s','now') AS INTEGER) * 1000"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `work_days_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `date` TEXT NOT NULL,
                        `startTime` TEXT NOT NULL,
                        `endTime` TEXT,
                        `syncId` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deletedAt` INTEGER,
                        `dirty` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `work_days_new` (
                        `id`, `date`, `startTime`, `endTime`, `syncId`, `updatedAt`, `deletedAt`, `dirty`
                    )
                    SELECT `id`, `date`, `startTime`, `endTime`, $NEW_SYNC_ID_SQL, $MIGRATION_UPDATED_AT_SQL, NULL, 1
                    FROM `work_days`
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `breaks_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `workDayId` INTEGER NOT NULL,
                        `startTime` TEXT NOT NULL,
                        `endTime` TEXT,
                        `durationMinutes` INTEGER,
                        `syncId` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deletedAt` INTEGER,
                        `dirty` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `breaks_new` (
                        `id`, `workDayId`, `startTime`, `endTime`, `durationMinutes`,
                        `syncId`, `updatedAt`, `deletedAt`, `dirty`
                    )
                    SELECT `id`, `workDayId`, `startTime`, `endTime`, `durationMinutes`,
                        $NEW_SYNC_ID_SQL, $MIGRATION_UPDATED_AT_SQL, NULL, 1
                    FROM `breaks`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `breaks`")
                db.execSQL("DROP TABLE `work_days`")
                db.execSQL("ALTER TABLE `work_days_new` RENAME TO `work_days`")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `breaks` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `workDayId` INTEGER NOT NULL,
                        `startTime` TEXT NOT NULL,
                        `endTime` TEXT,
                        `durationMinutes` INTEGER,
                        `syncId` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deletedAt` INTEGER,
                        `dirty` INTEGER NOT NULL,
                        FOREIGN KEY(`workDayId`) REFERENCES `work_days`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `breaks` (
                        `id`, `workDayId`, `startTime`, `endTime`, `durationMinutes`,
                        `syncId`, `updatedAt`, `deletedAt`, `dirty`
                    )
                    SELECT `id`, `workDayId`, `startTime`, `endTime`, `durationMinutes`,
                        `syncId`, `updatedAt`, `deletedAt`, `dirty`
                    FROM `breaks_new`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `breaks_new`")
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
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `work_days` ADD COLUMN `targetMinutes` INTEGER NOT NULL DEFAULT 480"
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "tempus-trace.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(false)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
