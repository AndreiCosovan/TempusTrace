package dev.andreicosovan.tempustrace.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncConfigTest {

    @Test
    fun emptyAndPlaceholderValuesAreNotConfigured() {
        val empty = CloudSyncConfig("", "")
        assertFalse(empty.isConfigured)
        assertTrue(empty.missingConfigurationMessage().contains("API_BASE_URL"))
        assertTrue(empty.missingConfigurationMessage().contains("GOOGLE_WEB_CLIENT_ID"))

        val placeholders = CloudSyncConfig(
            apiBaseUrl = "https://example.invalid",
            googleWebClientId = "YOUR_GOOGLE_WEB_CLIENT_ID"
        )
        assertFalse(placeholders.isApiConfigured)
        assertFalse(placeholders.isGoogleConfigured)
        assertFalse(placeholders.isConfigured)
    }

    @Test
    fun httpHostAndClientIdCountAsConfigured() {
        val config = CloudSyncConfig(
            apiBaseUrl = "https://api.tempustrace.example",
            googleWebClientId = "123.apps.googleusercontent.com"
        )
        assertTrue(config.isConfigured)
        assertTrue(config.normalizedBaseUrl.endsWith("/"))
    }
}
