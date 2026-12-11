package dev.andreicosovan.tempustrace.sync

import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal object SyncClocks {
    private val apiTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val settingsTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun formatTime(value: LocalTime): String = value.format(apiTime)

    fun formatSettingsTime(raw: String): String {
        val parsed = runCatching { LocalTime.parse(raw) }.getOrElse {
            throw SyncRequestException("Default work time \"$raw\" is not a valid time.", retryable = false)
        }
        return parsed.format(settingsTime)
    }

    fun parseEpochMillis(value: String): Long = Instant.parse(value).toEpochMilli()
}

internal class SyncRequestException(
    message: String,
    val retryable: Boolean,
    val signedOut: Boolean = false
) : Exception(message)
