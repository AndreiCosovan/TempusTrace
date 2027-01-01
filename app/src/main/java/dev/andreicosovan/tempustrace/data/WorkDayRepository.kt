package dev.andreicosovan.tempustrace.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

class WorkDayRepository(
    private val database: AppDatabase,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val newSyncId: () -> String = { UUID.randomUUID().toString() },
    private val currentTargetMinutes: suspend () -> Int = { WorkTimeCalculator.DAILY_TARGET_MINUTES },
    private val onLocalChange: suspend () -> Unit = {}
) {

    fun observeWorkDaysWithBreaks(): Flow<List<WorkDayWithBreaks>> {
        return database.workDayDao().getAllWorkDaysWithBreaks().map { entries ->
            entries.map { it.withoutDeletedBreaks() }
        }
    }

    suspend fun saveWorkDay(
        date: LocalDate,
        start: LocalTime,
        end: LocalTime,
        firstBreakMinutes: Int,
        secondBreakMinutes: Int
    ): Boolean {
        val now = nowMillis()
        val targetMinutes = WorkTimeCalculator.resolvedTargetMinutes(currentTargetMinutes())
        val saved = database.withTransaction {
            if (database.workDayDao().hasWorkDayForDate(date)) {
                false
            } else {
                val workDayId = database.workDayDao().insertWorkDay(
                    WorkDay(
                        date = date,
                        startTime = start,
                        endTime = end,
                        targetMinutes = targetMinutes,
                        syncId = newSyncId(),
                        updatedAt = now,
                        deletedAt = null,
                        dirty = true
                    )
                )
                listOf(120L to firstBreakMinutes, 240L to secondBreakMinutes)
                    .filter { (_, minutes) -> minutes > 0 }
                    .forEach { (offsetMinutes, minutes) ->
                        val breakStart = start.plusMinutes(offsetMinutes)
                        database.breakDao().insertBreak(
                            Break(
                                workDayId = workDayId,
                                startTime = breakStart,
                                endTime = breakStart.plusMinutes(minutes.toLong()),
                                durationMinutes = minutes,
                                syncId = newSyncId(),
                                updatedAt = now,
                                deletedAt = null,
                                dirty = true
                            )
                        )
                    }
                true
            }
        }
        if (saved) onLocalChange()
        return saved
    }

    suspend fun updateWorkDay(workDay: WorkDay) {
        val existing = database.workDayDao().getWorkDayByIdAny(workDay.id)
        database.workDayDao().updateWorkDay(
            workDay.copy(
                targetMinutes = existing?.targetMinutes ?: workDay.targetMinutes,
                updatedAt = nowMillis(),
                dirty = true
            )
        )
        onLocalChange()
    }

    suspend fun updateBreak(breakEntry: Break) {
        database.breakDao().updateBreak(
            breakEntry.copy(updatedAt = nowMillis(), dirty = true)
        )
        onLocalChange()
    }

    suspend fun deleteWorkDay(workDayId: Long) {
        val now = nowMillis()
        database.withTransaction {
            database.workDayDao().softDeleteWorkDay(workDayId, deletedAt = now, updatedAt = now)
            database.breakDao().softDeleteBreaksForWorkDay(workDayId, deletedAt = now, updatedAt = now)
        }
        onLocalChange()
    }

    suspend fun restoreWorkDay(entry: WorkDayWithBreaks) {
        val now = nowMillis()
        val restored = database.withTransaction {
            if (database.workDayDao().hasWorkDayForDate(entry.workDay.date)) {
                false
            } else {
                database.workDayDao().restoreWorkDay(entry.workDay.id, now)
                database.breakDao().restoreBreaksForWorkDay(entry.workDay.id, now)
                true
            }
        }
        if (restored) onLocalChange()
    }

    private fun WorkDayWithBreaks.withoutDeletedBreaks(): WorkDayWithBreaks {
        if (breaks.all { it.deletedAt == null }) return this
        return copy(breaks = breaks.filter { it.deletedAt == null })
    }
}
