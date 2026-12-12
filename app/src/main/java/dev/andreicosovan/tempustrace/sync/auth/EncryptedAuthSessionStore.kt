package dev.andreicosovan.tempustrace.sync.auth

import android.content.Context
import android.content.SharedPreferences
import dev.andreicosovan.tempustrace.sync.SyncJson
import dev.andreicosovan.tempustrace.sync.api.AuthResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.util.Base64
import java.util.UUID

/**
 * Stores the device id and auth session as one AES-GCM ciphertext in a private
 * SharedPreferences file. The preferences file is excluded from backup.
 * [clearSession] drops tokens and keeps [peekDeviceId] stable.
 */
class EncryptedAuthSessionStore(
    context: Context,
    private val aead: AeadCipher
) : AuthSessionStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private var secrets: PersistedSecrets = readOrCreate()
    private val sessionState = MutableStateFlow(secrets.session?.toAuthSession())

    override fun peekAccessToken(): String? = synchronized(lock) { secrets.session?.accessToken }

    override fun peekRefreshToken(): String? = synchronized(lock) { secrets.session?.refreshToken }

    override fun peekDeviceId(): String = synchronized(lock) { secrets.deviceId }

    override fun isSignedIn(): Boolean = synchronized(lock) { secrets.session != null }

    override fun currentSession(): AuthSession? = synchronized(lock) { secrets.session?.toAuthSession() }

    override fun observeSession(): Flow<AuthSession?> = sessionState.asStateFlow()

    override fun save(response: AuthResponse) {
        synchronized(lock) {
            val session = response.toSession()
            secrets = secrets.copy(
                session = PersistedSession(
                    accessToken = session.accessToken,
                    accessTokenExpiresAtEpochMs = session.accessTokenExpiresAtEpochMs,
                    refreshToken = session.refreshToken,
                    refreshTokenExpiresAtEpochMs = session.refreshTokenExpiresAtEpochMs,
                    userId = session.userId,
                    email = session.email,
                    plan = session.plan,
                    subscriptionExpiresAtEpochMs = session.subscriptionExpiresAtEpochMs
                )
            )
            persist(secrets)
            sessionState.value = session
        }
    }

    override fun clearSession() {
        synchronized(lock) {
            if (secrets.session == null) {
                sessionState.value = null
                return
            }
            secrets = secrets.copy(session = null)
            persist(secrets)
            sessionState.value = null
        }
    }

    private fun readOrCreate(): PersistedSecrets {
        val ivEncoded = prefs.getString(KEY_IV, null)
        val ciphertextEncoded = prefs.getString(KEY_CIPHERTEXT, null)
        if (ivEncoded.isNullOrBlank() || ciphertextEncoded.isNullOrBlank()) {
            return newSecrets()
        }
        return try {
            val blob = EncryptedBlob(
                iv = Base64.getDecoder().decode(ivEncoded),
                ciphertext = Base64.getDecoder().decode(ciphertextEncoded)
            )
            val plain = aead.decrypt(blob).decodeToString()
            SyncJson.instance.decodeFromString<PersistedSecrets>(plain)
        } catch (_: Exception) {
            newSecrets()
        }
    }

    private fun newSecrets(): PersistedSecrets {
        val created = PersistedSecrets(deviceId = UUID.randomUUID().toString(), session = null)
        persist(created)
        return created
    }

    private fun persist(value: PersistedSecrets) {
        val plain = SyncJson.instance.encodeToString(value).encodeToByteArray()
        val blob = aead.encrypt(plain)
        prefs.edit()
            .putString(KEY_IV, Base64.getEncoder().encodeToString(blob.iv))
            .putString(KEY_CIPHERTEXT, Base64.getEncoder().encodeToString(blob.ciphertext))
            .apply()
    }

    @Serializable
    private data class PersistedSecrets(
        val deviceId: String,
        val session: PersistedSession? = null
    )

    @Serializable
    private data class PersistedSession(
        val accessToken: String,
        val accessTokenExpiresAtEpochMs: Long,
        val refreshToken: String,
        val refreshTokenExpiresAtEpochMs: Long,
        val userId: String,
        val email: String,
        val plan: String,
        val subscriptionExpiresAtEpochMs: Long? = null
    ) {
        fun toAuthSession(): AuthSession {
            return AuthSession(
                accessToken = accessToken,
                accessTokenExpiresAtEpochMs = accessTokenExpiresAtEpochMs,
                refreshToken = refreshToken,
                refreshTokenExpiresAtEpochMs = refreshTokenExpiresAtEpochMs,
                userId = userId,
                email = email,
                plan = plan,
                subscriptionExpiresAtEpochMs = subscriptionExpiresAtEpochMs
            )
        }
    }

    companion object {
        const val PREFS_NAME = "secure_session"
        private const val KEY_IV = "iv"
        private const val KEY_CIPHERTEXT = "ciphertext"
    }
}
