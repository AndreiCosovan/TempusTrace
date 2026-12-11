package dev.andreicosovan.tempustrace.sync.auth

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.sync.CloudSyncConfig
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import dev.andreicosovan.tempustrace.sync.SyncTriggers
import dev.andreicosovan.tempustrace.sync.api.ApiErrorBody
import dev.andreicosovan.tempustrace.sync.api.GoogleAuthRequest
import dev.andreicosovan.tempustrace.sync.api.LogoutRequest
import dev.andreicosovan.tempustrace.sync.api.TempusTraceApi
import kotlinx.serialization.json.Json
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

sealed class AuthResult {
    data object Success : AuthResult()
    data class Failure(val message: String) : AuthResult()
}

@Singleton
class AuthRepository @Inject constructor(
    private val api: TempusTraceApi,
    private val sessionStore: AuthSessionStore,
    private val googleIdTokenProvider: GoogleIdTokenProvider,
    private val syncTriggers: SyncTriggers,
    private val config: CloudSyncConfig,
    private val database: AppDatabase,
    private val syncStateStore: SyncStateStore,
    private val json: Json
) {
    suspend fun signIn(context: Context): AuthResult {
        if (!config.isConfigured) {
            return AuthResult.Failure(config.missingConfigurationMessage())
        }
        val idToken = try {
            googleIdTokenProvider.requestIdToken(context, config.googleWebClientId.trim())
        } catch (_: GetCredentialCancellationException) {
            return AuthResult.Failure("Sign-in was cancelled.")
        } catch (_: NoCredentialException) {
            return AuthResult.Failure("No Google account is available on this device.")
        } catch (error: Exception) {
            return AuthResult.Failure(error.message ?: "Google sign-in failed.")
        }
        return try {
            val response = api.signInWithGoogle(
                GoogleAuthRequest(idToken = idToken, deviceId = sessionStore.peekDeviceId())
            )
            sessionStore.save(response)
            syncTriggers.onSignedIn()
            AuthResult.Success
        } catch (error: HttpException) {
            AuthResult.Failure(httpMessage(error, "Sign-in failed (${error.code()})."))
        } catch (_: IOException) {
            AuthResult.Failure("Couldn't reach the sync server. Check your connection and API_BASE_URL.")
        } catch (error: Exception) {
            AuthResult.Failure(error.message ?: "Sign-in failed.")
        }
    }

    /**
     * Best-effort server logout. Local tokens and the sync cursor are always
     * cleared so the device can keep working offline. Work history stays put.
     */
    suspend fun signOut(): AuthResult {
        val refreshToken = sessionStore.peekRefreshToken()
        if (refreshToken != null) {
            try {
                val response = api.logout(LogoutRequest(refreshToken))
                response.body()?.close()
                response.errorBody()?.close()
            } catch (_: Exception) {
                // Signing out locally still has to succeed when the network does not.
            }
        }
        sessionStore.clearSession()
        syncStateStore.clearCursor()
        syncTriggers.cancelAll()
        return AuthResult.Success
    }

    suspend fun deleteAccount(deleteLocalWorkHistory: Boolean): AuthResult {
        if (!sessionStore.isSignedIn()) {
            return AuthResult.Failure("Sign in before deleting the cloud account.")
        }
        return try {
            val response = api.deleteAccount()
            val errorBody = response.errorBody()?.string()
            response.body()?.close()
            if (!response.isSuccessful) {
                if (response.code() == 401 || !sessionStore.isSignedIn()) {
                    sessionStore.clearSession()
                    syncStateStore.clearCursor()
                    syncTriggers.cancelAll()
                    return AuthResult.Failure("Your session expired. Sign in again.")
                }
                return AuthResult.Failure(
                    parseError(errorBody) ?: "Couldn't delete the cloud account (${response.code()})."
                )
            }
            sessionStore.clearSession()
            syncStateStore.clearCursor()
            syncTriggers.cancelAll()
            if (deleteLocalWorkHistory) {
                database.clearAllTables()
            }
            AuthResult.Success
        } catch (_: IOException) {
            AuthResult.Failure("Couldn't reach the sync server. The cloud account was not deleted.")
        } catch (error: Exception) {
            AuthResult.Failure(error.message ?: "Couldn't delete the cloud account.")
        }
    }

    private fun httpMessage(error: HttpException, fallback: String): String {
        val raw = runCatching { error.response()?.errorBody()?.string() }.getOrNull()
        return parseError(raw) ?: fallback
    }

    private fun parseError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<ApiErrorBody>(raw).error }.getOrNull()
    }
}
