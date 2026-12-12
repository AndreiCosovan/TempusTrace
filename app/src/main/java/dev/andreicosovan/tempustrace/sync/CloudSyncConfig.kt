package dev.andreicosovan.tempustrace.sync

/**
 * Build-time cloud sync settings. Empty values are valid: the app keeps working
 * offline and the Account tab explains how to configure a build.
 */
data class CloudSyncConfig(
    val apiBaseUrl: String,
    val googleWebClientId: String
) {
    val normalizedBaseUrl: String
        get() {
            val trimmed = apiBaseUrl.trim()
            if (!isApiConfigured) return "http://127.0.0.1/"
            return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        }

    val isApiConfigured: Boolean
        get() {
            val value = apiBaseUrl.trim()
            if (value.isEmpty()) return false
            if (value.contains("example.invalid", ignoreCase = true)) return false
            return value.startsWith("https://") || value.startsWith("http://")
        }

    val isGoogleConfigured: Boolean
        get() {
            val value = googleWebClientId.trim()
            if (value.isEmpty()) return false
            if (value.startsWith("YOUR_")) return false
            return true
        }

    val isConfigured: Boolean
        get() = isApiConfigured && isGoogleConfigured

    fun missingConfigurationMessage(): String {
        return "Cloud sync is not configured yet. Add API_BASE_URL and GOOGLE_WEB_CLIENT_ID to local.properties, then rebuild the app."
    }
}
