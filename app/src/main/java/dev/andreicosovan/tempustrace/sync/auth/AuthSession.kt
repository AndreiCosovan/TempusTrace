package dev.andreicosovan.tempustrace.sync.auth

import dev.andreicosovan.tempustrace.sync.api.AuthResponse
import kotlinx.coroutines.flow.Flow
import java.time.Instant

data class AuthSession(
    val accessToken: String,
    val accessTokenExpiresAtEpochMs: Long,
    val refreshToken: String,
    val refreshTokenExpiresAtEpochMs: Long,
    val userId: String,
    val email: String,
    val plan: String,
    val subscriptionExpiresAtEpochMs: Long?
)

fun AuthResponse.toSession(): AuthSession {
    return AuthSession(
        accessToken = accessToken,
        accessTokenExpiresAtEpochMs = Instant.parse(accessTokenExpiresAt).toEpochMilli(),
        refreshToken = refreshToken,
        refreshTokenExpiresAtEpochMs = Instant.parse(refreshTokenExpiresAt).toEpochMilli(),
        userId = user.id,
        email = user.email,
        plan = user.plan,
        subscriptionExpiresAtEpochMs = user.subscriptionExpiresAt?.let { Instant.parse(it).toEpochMilli() }
    )
}

/**
 * Encrypted session plus the stable device id. Tokens must never be written to
 * the plain settings DataStore.
 */
interface AuthSessionStore {
    fun peekAccessToken(): String?
    fun peekRefreshToken(): String?
    fun peekDeviceId(): String
    fun isSignedIn(): Boolean
    fun currentSession(): AuthSession?
    fun observeSession(): Flow<AuthSession?>
    fun save(response: AuthResponse)
    fun clearSession()
}
