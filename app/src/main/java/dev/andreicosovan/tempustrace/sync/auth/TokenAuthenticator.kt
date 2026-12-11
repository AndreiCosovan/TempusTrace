package dev.andreicosovan.tempustrace.sync.auth

import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * Single-flight refresh. Concurrent 401s share one [TokenRefresher.refresh] call;
 * a 401 from refresh clears the session and forces a new sign-in.
 */
class TokenAuthenticator(
    private val sessionStore: AuthSessionStore,
    private val refresher: TokenRefresher
) : Authenticator {
    private val lock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        if (responseCount(response) >= 2) return null
        val requestToken = response.request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
        synchronized(lock) {
            val latest = sessionStore.peekAccessToken()
            if (!latest.isNullOrBlank() && latest != requestToken) {
                return response.request.newBuilder()
                    .header("Authorization", "Bearer $latest")
                    .build()
            }
            val refreshToken = sessionStore.peekRefreshToken() ?: return null
            val deviceId = sessionStore.peekDeviceId()
            val refreshed = refresher.refresh(refreshToken, deviceId) ?: return null
            return response.request.newBuilder()
                .header("Authorization", "Bearer $refreshed")
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}

fun interface TokenRefresher {
    /** Returns the new access token, or null when the original call should fail. */
    fun refresh(refreshToken: String, deviceId: String): String?
}
