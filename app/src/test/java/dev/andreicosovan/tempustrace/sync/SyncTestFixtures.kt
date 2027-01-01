package dev.andreicosovan.tempustrace.sync

import dev.andreicosovan.tempustrace.sync.api.AuthResponse
import dev.andreicosovan.tempustrace.sync.api.AuthUserDto
import dev.andreicosovan.tempustrace.sync.api.SyncMutationResult
import dev.andreicosovan.tempustrace.sync.api.SyncPullResponse
import dev.andreicosovan.tempustrace.sync.api.SyncPushRequest
import dev.andreicosovan.tempustrace.sync.api.SyncPushResponse
import dev.andreicosovan.tempustrace.sync.api.TempusTraceApi
import dev.andreicosovan.tempustrace.sync.auth.AuthInterceptor
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import dev.andreicosovan.tempustrace.sync.auth.OkHttpTokenRefresher
import dev.andreicosovan.tempustrace.sync.auth.TokenAuthenticator
import mockwebserver3.MockResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

fun sampleAuthResponse(
    accessToken: String = "access-token",
    refreshToken: String = "refresh-token",
    email: String = "user@example.com"
): AuthResponse {
    return AuthResponse(
        accessToken = accessToken,
        accessTokenExpiresAt = "2026-12-11T20:15:00Z",
        refreshToken = refreshToken,
        refreshTokenExpiresAt = "2027-02-09T20:00:00Z",
        user = AuthUserDto(
            id = "11111111-1111-1111-1111-111111111111",
            email = email,
            plan = "free",
            subscriptionExpiresAt = null
        )
    )
}

fun jsonResponse(body: String, code: Int = 200): MockResponse {
    return MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()
}

fun encode(value: Any): String {
    return when (value) {
        is AuthResponse -> SyncJson.instance.encodeToString(value)
        is SyncPullResponse -> SyncJson.instance.encodeToString(value)
        is SyncPushResponse -> SyncJson.instance.encodeToString(value)
        else -> error("Unsupported test payload: ${value::class.java.name}")
    }
}

fun emptyPull(cursor: Long = 0): MockResponse {
    return jsonResponse(encode(SyncPullResponse(nextCursor = cursor, hasMore = false)))
}

fun appliedPush(request: SyncPushRequest, statuses: List<String>? = null): MockResponse {
    val results = request.mutations.mapIndexed { index, mutation ->
        SyncMutationResult(
            mutationId = mutation.mutationId,
            status = statuses?.getOrNull(index) ?: "applied",
            entity = mutation.entity,
            serverSeq = (index + 1).toLong(),
            error = if (statuses?.getOrNull(index) == "rejected") "work_day_not_found" else null
        )
    }
    return jsonResponse(encode(SyncPushResponse(results = results, cursor = 1)))
}

fun testApi(baseUrl: String, sessionStore: AuthSessionStore): TempusTraceApi {
    val config = CloudSyncConfig(apiBaseUrl = baseUrl, googleWebClientId = "test-client-id")
    val refreshClient = OkHttpClient.Builder().build()
    val refresher = OkHttpTokenRefresher(refreshClient, sessionStore, config, SyncJson.instance)
    val client = OkHttpClient.Builder()
        .addInterceptor(AuthInterceptor(sessionStore))
        .authenticator(TokenAuthenticator(sessionStore, refresher))
        .build()
    return Retrofit.Builder()
        .baseUrl(config.normalizedBaseUrl)
        .client(client)
        .addConverterFactory(SyncJson.instance.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(TempusTraceApi::class.java)
}
