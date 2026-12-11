package dev.andreicosovan.tempustrace.sync.auth

import okhttp3.Interceptor
import okhttp3.Response

/** Attaches the current access token. Auth endpoints authenticate with the body instead. */
class AuthInterceptor(
    private val sessionStore: AuthSessionStore
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (isCredentialExchange(request.url.encodedPath)) {
            return chain.proceed(request)
        }
        val token = sessionStore.peekAccessToken()
        if (token.isNullOrBlank()) {
            return chain.proceed(request)
        }
        val authed = request.newBuilder()
            .header("Authorization", "Bearer $token")
            .build()
        return chain.proceed(authed)
    }

    private fun isCredentialExchange(path: String): Boolean {
        return path.endsWith("/auth/google") ||
            path.endsWith("/auth/refresh") ||
            path.endsWith("/auth/logout")
    }
}
