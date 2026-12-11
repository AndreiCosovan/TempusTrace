package dev.andreicosovan.tempustrace.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BreakDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBreak(breakEntity: Break): Long

    @Update
    suspend fun updateBreak(breakEntity: Break)

    @Query(
        """
        SELECT * FROM breaks
        WHERE workDayId = :workDayId AND deletedAt IS NULL
        ORDER BY startTime ASC
        """
    )
    fun getBreaksForWorkDay(workDayId: Long): Flow<List<Break>>

    @Query(
        """
        UPDATE breaks
        SET deletedAt = :deletedAt, updatedAt = :updatedAt, dirty = 1
        WHERE workDayId = :workDayId AND deletedAt IS NULL
        """
    )
    suspend fun softDeleteBreaksForWorkDay(workDayId: Long, deletedAt: Long, updatedAt: Long)

    @Query(
        """
        UPDATE breaks
        SET deletedAt = NULL, updatedAt = :updatedAt, dirty = 1
        WHERE workDayId = :workDayId
        """
    )
    suspend fun restoreBreaksForWorkDay(workDayId: Long, updatedAt: Long)
}
