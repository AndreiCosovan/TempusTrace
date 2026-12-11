package dev.andreicosovan.tempustrace.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.andreicosovan.tempustrace.BuildConfig
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.sync.CloudSyncConfig
import dev.andreicosovan.tempustrace.sync.SyncJson
import dev.andreicosovan.tempustrace.sync.SyncRepository
import dev.andreicosovan.tempustrace.sync.SyncScheduler
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import dev.andreicosovan.tempustrace.sync.SyncTriggers
import dev.andreicosovan.tempustrace.sync.api.TempusTraceApi
import dev.andreicosovan.tempustrace.sync.auth.AndroidKeystoreAead
import dev.andreicosovan.tempustrace.sync.auth.AuthInterceptor
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import dev.andreicosovan.tempustrace.sync.auth.CredentialManagerGoogleIdTokenProvider
import dev.andreicosovan.tempustrace.sync.auth.EncryptedAuthSessionStore
import dev.andreicosovan.tempustrace.sync.auth.GoogleIdTokenProvider
import dev.andreicosovan.tempustrace.sync.auth.OkHttpTokenRefresher
import dev.andreicosovan.tempustrace.sync.auth.TokenAuthenticator
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RefreshClient

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideCloudSyncConfig(): CloudSyncConfig {
        return CloudSyncConfig(
            apiBaseUrl = BuildConfig.API_BASE_URL,
            googleWebClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        )
    }

    @Provides
    @Singleton
    fun provideJson(): Json = SyncJson.instance

    @Provides
    @Singleton
    fun provideAuthSessionStore(@ApplicationContext context: Context): AuthSessionStore {
        return EncryptedAuthSessionStore(context, AndroidKeystoreAead())
    }

    @Provides
    @Singleton
    fun provideSyncStateStore(@ApplicationContext context: Context): SyncStateStore {
        return SyncStateStore.fromContext(context)
    }

    @Provides
    @Singleton
    @RefreshClient
    fun provideRefreshClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        sessionStore: AuthSessionStore,
        @RefreshClient refreshClient: OkHttpClient,
        config: CloudSyncConfig,
        json: Json
    ): OkHttpClient {
        val refresher = OkHttpTokenRefresher(refreshClient, sessionStore, config, json)
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(AuthInterceptor(sessionStore))
            .authenticator(TokenAuthenticator(sessionStore, refresher))
            .build()
    }

    @Provides
    @Singleton
    fun provideApi(client: OkHttpClient, json: Json, config: CloudSyncConfig): TempusTraceApi {
        return Retrofit.Builder()
            .baseUrl(config.normalizedBaseUrl)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(TempusTraceApi::class.java)
    }

    @Provides
    @Singleton
    fun provideSyncRepository(
        api: TempusTraceApi,
        database: AppDatabase,
        preferences: UserPreferencesRepository,
        syncState: SyncStateStore,
        sessionStore: AuthSessionStore,
        json: Json
    ): SyncRepository {
        return SyncRepository(
            api = api,
            database = database,
            preferences = preferences,
            syncState = syncState,
            sessionStore = sessionStore,
            json = json
        )
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncBindingsModule {
    @Binds
    @Singleton
    abstract fun bindSyncTriggers(scheduler: SyncScheduler): SyncTriggers

    @Binds
    @Singleton
    abstract fun bindGoogleIdTokenProvider(
        provider: CredentialManagerGoogleIdTokenProvider
    ): GoogleIdTokenProvider
}
