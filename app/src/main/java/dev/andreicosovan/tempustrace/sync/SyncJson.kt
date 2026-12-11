package dev.andreicosovan.tempustrace.sync

import kotlinx.serialization.json.Json

object SyncJson {
    val instance: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }
}
