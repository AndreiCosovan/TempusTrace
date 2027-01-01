package dev.andreicosovan.tempustrace.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@Entity(
    tableName = "work_days",
    indices = [Index(value = ["syncId"], unique = true)]
)
data class WorkDay(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val date: LocalDate,
    val startTime: LocalTime,
    val endTime: LocalTime? = null,
    /** Net daily target snapshotted when this workday was created. Later setting changes do not rewrite it. */
    @ColumnInfo(defaultValue = "480")
    val targetMinutes: Int = 480,
    val syncId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val dirty: Boolean = true
)
