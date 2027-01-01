package dev.andreicosovan.tempustrace.sync

import androidx.room.withTransaction
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.data.Break
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.data.WorkDay
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import dev.andreicosovan.tempustrace.sync.api.BreakPayload
import dev.andreicosovan.tempustrace.sync.api.RemoteBreak
import dev.andreicosovan.tempustrace.sync.api.RemoteSettings
import dev.andreicosovan.tempustrace.sync.api.RemoteWorkDay
import dev.andreicosovan.tempustrace.sync.api.SettingsPayload
import dev.andreicosovan.tempustrace.sync.api.SyncMutation
import dev.andreicosovan.tempustrace.sync.api.SyncPushRequest
import dev.andreicosovan.tempustrace.sync.api.TempusTraceApi
import dev.andreicosovan.tempustrace.sync.api.WorkDayPayload
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import retrofit2.HttpException
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class SyncStatus(
    val syncing: Boolean = false,
    val lastError: String? = null
)

sealed class SyncNowResult {
    data object Success : SyncNowResult()
    data object SignedOut : SyncNowResult()
    data class Failed(val message: String, val retryable: Boolean) : SyncNowResult()
}

/**
 * Pushes local dirty rows (work days, then breaks, then settings) and then pulls
 * every page after [SyncStateStore]'s cursor. A row is marked clean only when its
 * `updatedAt` is still the value that was sent.
 */
class SyncRepository(
    private val api: TempusTraceApi,
    private val database: AppDatabase,
    private val preferences: UserPreferencesRepository,
    private val syncState: SyncStateStore,
    private val sessionStore: AuthSessionStore,
    private val json: Json,
    private val newMutationId: () -> String = { UUID.randomUUID().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    suspend fun syncNow(): SyncNowResult = mutex.withLock {
        if (!sessionStore.isSignedIn()) {
            _status.value = SyncStatus(syncing = false, lastError = null)
            return SyncNowResult.SignedOut
        }
        _status.value = SyncStatus(syncing = true, lastError = null)
        try {
            pushWorkDays()
            pushBreaks()
            pushSettings()
            pullAll()
            syncState.setLastSyncAt(nowMillis())
            _status.value = SyncStatus(syncing = false, lastError = null)
            SyncNowResult.Success
        } catch (_: IOException) {
            fail("Couldn't reach the sync server.", retryable = true)
        } catch (error: HttpException) {
            if (error.code() == 401 || !sessionStore.isSignedIn()) {
                fail("Your session expired. Sign in again.", retryable = false, signedOut = true)
            } else {
                fail("Sync failed (${error.code()}).", retryable = error.code() >= 500)
            }
        } catch (error: SyncRequestException) {
            if (error.signedOut || !sessionStore.isSignedIn()) {
                fail(error.message ?: "Your session expired. Sign in again.", retryable = false, signedOut = true)
            } else {
                fail(error.message ?: "Sync failed.", error.retryable)
            }
        } catch (error: Exception) {
            fail(error.message ?: "Sync failed.", retryable = false)
        }
    }

    private suspend fun pushWorkDays() {
        val dirty = database.workDayDao().getDirtyWorkDays()
        for (batch in dirty.chunked(BATCH_LIMIT)) {
            val mutations = batch.map { day -> day.toMutation() }
            pushBatch(mutations) { mutation ->
                database.workDayDao().markWorkDayCleanIfUnchanged(mutation.id, mutation.updatedAt)
            }
        }
    }

    private suspend fun pushBreaks() {
        val mutations = database.breakDao().getDirtyBreaks().mapNotNull { entry ->
            val parent = database.workDayDao().getWorkDayByIdAny(entry.workDayId) ?: return@mapNotNull null
            entry.toMutation(parent.syncId)
        }
        for (batch in mutations.chunked(BATCH_LIMIT)) {
            pushBatch(batch) { mutation ->
                database.breakDao().markBreakCleanIfUnchanged(mutation.id, mutation.updatedAt)
            }
        }
    }

    private suspend fun pushSettings() {
        val current = preferences.current()
        if (!syncState.shouldPushSettings(current.settingsUpdatedAt)) return
        val updatedAt = current.settingsUpdatedAt
        val mutation = SyncMutation(
            mutationId = newMutationId(),
            entity = ENTITY_SETTINGS,
            id = SETTINGS_ENTITY_ID,
            payload = json.encodeToJsonElement(
                SettingsPayload(
                    defaultWorkStartTime = SyncClocks.formatSettingsTime(current.defaultWorkStartTime),
                    defaultWorkEndTime = SyncClocks.formatSettingsTime(current.defaultWorkEndTime),
                    defaultFirstBreakDuration = current.defaultFirstBreakDuration,
                    defaultSecondBreakDuration = current.defaultSecondBreakDuration,
                    dailyTargetMinutes = current.dailyTargetMinutes
                )
            ).jsonObject,
            updatedAt = updatedAt,
            deletedAt = null
        )
        pushBatch(listOf(mutation)) {
            val latest = preferences.current().settingsUpdatedAt
            if (latest == updatedAt) {
                syncState.markSettingsPushed(updatedAt)
            }
        }
    }

    private suspend fun pushBatch(
        mutations: List<SyncMutation>,
        onSuccess: suspend (SyncMutation) -> Unit
    ) {
        if (mutations.isEmpty()) return
        var attempt = 0
        while (true) {
            val response = api.push(SyncPushRequest(mutations))
            if (response.code() == 409 && attempt < MAX_CONFLICT_RETRIES) {
                attempt++
                continue
            }
            if (response.code() == 401 || !sessionStore.isSignedIn()) {
                response.errorBody()?.close()
                throw SyncRequestException(
                    "Your session expired. Sign in again.",
                    retryable = false,
                    signedOut = true
                )
            }
            if (response.code() == 409) {
                response.errorBody()?.close()
                throw SyncRequestException("The server reported a sync conflict.", retryable = true)
            }
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                throw SyncRequestException(
                    "Sync push failed (${response.code()}).",
                    retryable = response.code() >= 500
                )
            }
            val body = response.body() ?: throw SyncRequestException("Empty sync response.", retryable = true)
            val byId = mutations.associateBy { it.mutationId }
            for (result in body.results) {
                if (result.status !in SUCCESS_STATUSES) continue
                val mutation = byId[result.mutationId] ?: continue
                onSuccess(mutation)
            }
            return
        }
    }

    private suspend fun pullAll() {
        var since = syncState.cursor()
        while (true) {
            val page = api.pull(since = since, limit = BATCH_LIMIT)
            database.withTransaction {
                page.workDays.forEach { applyWorkDay(it) }
                page.breaks.forEach { applyBreak(it) }
                page.settings?.let { applySettings(it) }
            }
            syncState.setCursor(page.nextCursor)
            if (!page.hasMore) return
            if (page.nextCursor <= since) {
                throw SyncRequestException("Sync cursor did not advance.", retryable = true)
            }
            since = page.nextCursor
        }
    }

    /**
     * Last write wins by `updatedAt`. A newer local row is left untouched, dirty
     * flag included. An equal or older local row takes the remote copy and is clean.
     */
    private suspend fun applyWorkDay(remote: RemoteWorkDay) {
        val remoteUpdatedAt = SyncClocks.parseEpochMillis(remote.updatedAt)
        val existing = database.workDayDao().getWorkDayBySyncId(remote.id)
        if (existing != null && existing.updatedAt > remoteUpdatedAt) return
        val mapped = WorkDay(
            id = existing?.id ?: 0L,
            date = LocalDate.parse(remote.date),
            startTime = LocalTime.parse(remote.startTime),
            endTime = remote.endTime?.let(LocalTime::parse),
            targetMinutes = WorkTimeCalculator.resolvedTargetMinutes(
                remote.targetMinutes,
                existing?.targetMinutes
            ),
            syncId = remote.id,
            updatedAt = remoteUpdatedAt,
            deletedAt = remote.deletedAt?.let(SyncClocks::parseEpochMillis),
            dirty = false
        )
        if (existing == null) {
            database.workDayDao().insertWorkDay(mapped)
        } else {
            database.workDayDao().updateWorkDay(mapped)
        }
    }

    private suspend fun applyBreak(remote: RemoteBreak) {
        val remoteUpdatedAt = SyncClocks.parseEpochMillis(remote.updatedAt)
        val existing = database.breakDao().getBreakBySyncId(remote.id)
        if (existing != null && existing.updatedAt > remoteUpdatedAt) return
        val parent = database.workDayDao().getWorkDayBySyncId(remote.workDayId)
            ?: throw SyncRequestException(
                "Sync page is missing work day ${remote.workDayId} for a break.",
                retryable = true
            )
        val mapped = Break(
            id = existing?.id ?: 0L,
            workDayId = parent.id,
            startTime = LocalTime.parse(remote.startTime),
            endTime = remote.endTime?.let(LocalTime::parse),
            durationMinutes = remote.durationMinutes,
            syncId = remote.id,
            updatedAt = remoteUpdatedAt,
            deletedAt = remote.deletedAt?.let(SyncClocks::parseEpochMillis),
            dirty = false
        )
        if (existing == null) {
            database.breakDao().insertBreak(mapped)
        } else {
            database.breakDao().updateBreak(mapped)
        }
    }

    private suspend fun applySettings(remote: RemoteSettings) {
        val remoteUpdatedAt = SyncClocks.parseEpochMillis(remote.updatedAt)
        val localTarget = preferences.current().dailyTargetMinutes
        val applied = preferences.applyRemoteSettingsIfNewer(
            defaultWorkStartTime = remote.defaultWorkStartTime,
            defaultWorkEndTime = remote.defaultWorkEndTime,
            defaultFirstBreakDuration = remote.defaultFirstBreakDuration,
            defaultSecondBreakDuration = remote.defaultSecondBreakDuration,
            dailyTargetMinutes = WorkTimeCalculator.resolvedTargetMinutes(
                remote.dailyTargetMinutes,
                localTarget
            ),
            updatedAt = remoteUpdatedAt
        )
        if (!applied) return
        if (preferences.current().settingsUpdatedAt == remoteUpdatedAt) {
            syncState.markSettingsPushed(remoteUpdatedAt)
        }
    }

    private fun WorkDay.toMutation(): SyncMutation {
        return SyncMutation(
            mutationId = newMutationId(),
            entity = ENTITY_WORK_DAY,
            id = syncId,
            payload = json.encodeToJsonElement(
                WorkDayPayload(
                    date = date.toString(),
                    startTime = SyncClocks.formatTime(startTime),
                    endTime = endTime?.let(SyncClocks::formatTime),
                    targetMinutes = targetMinutes
                )
            ).jsonObject,
            updatedAt = updatedAt,
            deletedAt = deletedAt
        )
    }

    private fun Break.toMutation(parentSyncId: String): SyncMutation {
        return SyncMutation(
            mutationId = newMutationId(),
            entity = ENTITY_BREAK,
            id = syncId,
            payload = json.encodeToJsonElement(
                BreakPayload(
                    workDayId = parentSyncId,
                    startTime = SyncClocks.formatTime(startTime),
                    endTime = endTime?.let(SyncClocks::formatTime),
                    durationMinutes = durationMinutes
                )
            ).jsonObject,
            updatedAt = updatedAt,
            deletedAt = deletedAt
        )
    }

    private fun fail(message: String, retryable: Boolean, signedOut: Boolean = false): SyncNowResult {
        _status.value = SyncStatus(syncing = false, lastError = message)
        return if (signedOut) SyncNowResult.SignedOut else SyncNowResult.Failed(message, retryable)
    }

    companion object {
        const val ENTITY_WORK_DAY = "workDay"
        const val ENTITY_BREAK = "break"
        const val ENTITY_SETTINGS = "settings"
        const val SETTINGS_ENTITY_ID = "00000000-0000-0000-0000-000000000000"
        const val BATCH_LIMIT = 100
        private const val MAX_CONFLICT_RETRIES = 2
        val SUCCESS_STATUSES = setOf(
            "applied",
            "duplicate",
            "ignored_stale",
            "conflict_resolved"
        )
    }
}
