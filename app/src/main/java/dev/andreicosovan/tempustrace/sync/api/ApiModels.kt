package dev.andreicosovan.tempustrace.sync.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class GoogleAuthRequest(
    val idToken: String,
    val deviceId: String
)

@Serializable
data class RefreshRequest(
    val refreshToken: String,
    val deviceId: String
)

@Serializable
data class LogoutRequest(
    val refreshToken: String
)

@Serializable
data class AuthResponse(
    val accessToken: String,
    val accessTokenExpiresAt: String,
    val refreshToken: String,
    val refreshTokenExpiresAt: String,
    val user: AuthUserDto
)

@Serializable
data class AuthUserDto(
    val id: String,
    val email: String,
    val plan: String,
    val subscriptionExpiresAt: String? = null
)

@Serializable
data class ApiErrorBody(
    val error: String? = null
)

@Serializable
data class SyncPullResponse(
    val workDays: List<RemoteWorkDay> = emptyList(),
    val breaks: List<RemoteBreak> = emptyList(),
    val settings: RemoteSettings? = null,
    val nextCursor: Long,
    val hasMore: Boolean
)

@Serializable
data class RemoteWorkDay(
    val id: String,
    val date: String,
    val startTime: String,
    val endTime: String? = null,
    val targetMinutes: Int? = null,
    val updatedAt: String,
    val deletedAt: String? = null,
    val serverSeq: Long
)

@Serializable
data class RemoteBreak(
    val id: String,
    val workDayId: String,
    val startTime: String,
    val endTime: String? = null,
    val durationMinutes: Int? = null,
    val updatedAt: String,
    val deletedAt: String? = null,
    val serverSeq: Long
)

@Serializable
data class RemoteSettings(
    val userId: String,
    val defaultWorkStartTime: String,
    val defaultWorkEndTime: String,
    val defaultFirstBreakDuration: Int,
    val defaultSecondBreakDuration: Int,
    val dailyTargetMinutes: Int? = null,
    val updatedAt: String,
    val serverSeq: Long
)

@Serializable
data class SyncPushRequest(
    val mutations: List<SyncMutation>
)

@Serializable
data class SyncMutation(
    val mutationId: String,
    val entity: String,
    val id: String,
    val payload: JsonObject,
    val updatedAt: Long,
    val deletedAt: Long? = null
)

@Serializable
data class WorkDayPayload(
    val date: String,
    val startTime: String,
    val endTime: String? = null,
    val targetMinutes: Int? = null
)

@Serializable
data class BreakPayload(
    val workDayId: String,
    val startTime: String,
    val endTime: String? = null,
    val durationMinutes: Int? = null
)

@Serializable
data class SettingsPayload(
    val defaultWorkStartTime: String,
    val defaultWorkEndTime: String,
    val defaultFirstBreakDuration: Int,
    val defaultSecondBreakDuration: Int,
    val dailyTargetMinutes: Int? = null
)

@Serializable
data class SyncPushResponse(
    val results: List<SyncMutationResult> = emptyList(),
    val cursor: Long
)

@Serializable
data class SyncMutationResult(
    val mutationId: String,
    val status: String,
    val entity: String,
    val serverSeq: Long? = null,
    val error: String? = null
)
