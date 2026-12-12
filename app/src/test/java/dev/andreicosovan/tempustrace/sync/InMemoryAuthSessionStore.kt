package dev.andreicosovan.tempustrace.sync

import dev.andreicosovan.tempustrace.sync.api.AuthResponse
import dev.andreicosovan.tempustrace.sync.auth.AuthSession
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import dev.andreicosovan.tempustrace.sync.auth.toSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class InMemoryAuthSessionStore : AuthSessionStore {
    private val lock = Any()
    private var deviceId: String? = null
    private var session: AuthSession? = null
    private val state = MutableStateFlow<AuthSession?>(null)

    override fun peekAccessToken(): String? = synchronized(lock) { session?.accessToken }

    override fun peekRefreshToken(): String? = synchronized(lock) { session?.refreshToken }

    override fun peekDeviceId(): String = synchronized(lock) {
        deviceId ?: UUID.randomUUID().toString().also { deviceId = it }
    }

    override fun isSignedIn(): Boolean = synchronized(lock) { session != null }

    override fun currentSession(): AuthSession? = synchronized(lock) { session }

    override fun observeSession(): Flow<AuthSession?> = state.asStateFlow()

    override fun save(response: AuthResponse) {
        synchronized(lock) {
            session = response.toSession()
            state.value = session
        }
    }

    override fun clearSession() {
        synchronized(lock) {
            session = null
            state.value = null
        }
    }
}
