package dev.andreicosovan.tempustrace.data

import androidx.room.Embedded
import androidx.room.Relation

/**
 * [Relation] cannot add a WHERE clause, so it loads soft-deleted breaks too.
 * [WorkDayRepository] drops those breaks before they reach the UI or stats.
 */
data class WorkDayWithBreaks(
    @Embedded val workDay: WorkDay,
    @Relation(
        parentColumn = "id",
        entityColumn = "workDayId"
    )
    val breaks: List<Break>
)
