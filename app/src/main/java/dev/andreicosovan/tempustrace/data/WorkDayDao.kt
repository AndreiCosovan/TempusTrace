package dev.andreicosovan.tempustrace.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

@Dao
interface WorkDayDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkDay(workDay: WorkDay): Long

    @Update
    suspend fun updateWorkDay(workDay: WorkDay)

    @Query("SELECT * FROM work_days WHERE id = :id AND deletedAt IS NULL")
    suspend fun getWorkDayById(id: Long): WorkDay?

    @Query("SELECT * FROM work_days WHERE id = :id")
    suspend fun getWorkDayByIdAny(id: Long): WorkDay?

    @Query("SELECT * FROM work_days WHERE syncId = :syncId LIMIT 1")
    suspend fun getWorkDayBySyncId(syncId: String): WorkDay?

    @Query("SELECT * FROM work_days WHERE dirty = 1 ORDER BY updatedAt ASC, id ASC")
    suspend fun getDirtyWorkDays(): List<WorkDay>

    @Query(
        """
        UPDATE work_days
        SET dirty = 0
        WHERE syncId = :syncId AND updatedAt = :updatedAt
        """
    )
    suspend fun markWorkDayCleanIfUnchanged(syncId: String, updatedAt: Long): Int

    @Query("SELECT * FROM work_days WHERE deletedAt IS NULL ORDER BY date DESC")
    fun getAllWorkDays(): Flow<List<WorkDay>>

    @Transaction
    @Query("SELECT * FROM work_days WHERE deletedAt IS NULL ORDER BY date DESC")
    fun getAllWorkDaysWithBreaks(): Flow<List<WorkDayWithBreaks>>

    @Transaction
    @Query("SELECT * FROM work_days WHERE id = :id AND deletedAt IS NULL")
    fun getWorkDayWithBreaks(id: Long): Flow<WorkDayWithBreaks>

    @Query("SELECT EXISTS(SELECT 1 FROM work_days WHERE date = :date AND deletedAt IS NULL)")
    suspend fun hasWorkDayForDate(date: LocalDate): Boolean

    @Query(
        """
        UPDATE work_days
        SET deletedAt = :deletedAt, updatedAt = :updatedAt, dirty = 1
        WHERE id = :workDayId AND deletedAt IS NULL
        """
    )
    suspend fun softDeleteWorkDay(workDayId: Long, deletedAt: Long, updatedAt: Long)

    @Query(
        """
        UPDATE work_days
        SET deletedAt = NULL, updatedAt = :updatedAt, dirty = 1
        WHERE id = :workDayId
        """
    )
    suspend fun restoreWorkDay(workDayId: Long, updatedAt: Long)
}
