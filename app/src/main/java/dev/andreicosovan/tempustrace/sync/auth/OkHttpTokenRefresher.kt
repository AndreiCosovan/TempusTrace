package dev.andreicosovan.tempustrace.sync.auth

import dev.andreicosovan.tempustrace.sync.CloudSyncConfig
import dev.andreicosovan.tempustrace.sync.SyncJson
import dev.andreicosovan.tempustrace.sync.api.AuthResponse
import dev.andreicosovan.tempustrace.sync.api.RefreshRequest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Calls `POST /auth/refresh` on a client that has no authenticator, so a 401
 * cannot recurse. Any 401 clears the local session.
 */
class OkHttpTokenRefresher(
    private val refreshClient: OkHttpClient,
    private val sessionStore: AuthSessionStore,
    private val config: CloudSyncConfig,
    private val json: Json = SyncJson.instance
) : TokenRefresher {
    override fun refresh(refreshToken: String, deviceId: String): String? {
        val url = config.normalizedBaseUrl.toHttpUrl().newBuilder()
            .addPathSegments("auth/refresh")
            .build()
        val payload = json.encodeToString(RefreshRequest(refreshToken = refreshToken, deviceId = deviceId))
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON))
            .build()
        return try {
            refreshClient.newCall(request).execute().use { response ->
                if (response.code == 401) {
                    sessionStore.clearSession()
                    return null
                }
                if (!response.isSuccessful) return null
                val raw = response.body?.string().orEmpty()
                val parsed = json.decodeFromString<AuthResponse>(raw)
                sessionStore.save(parsed)
                parsed.accessToken
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
