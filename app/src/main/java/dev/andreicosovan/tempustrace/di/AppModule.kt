package dev.andreicosovan.tempustrace.di

import android.content.Context
import dev.andreicosovan.tempustrace.data.AppDatabase
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.data.WorkDayRepository
import dev.andreicosovan.tempustrace.sync.SyncScheduler
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Singleton
    @Provides
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return AppDatabase.getDatabase(context)
    }

    @Singleton
    @Provides
    fun provideUserPreferencesRepository(
        @ApplicationContext context: Context,
        syncStateStore: SyncStateStore,
        syncScheduler: SyncScheduler
    ): UserPreferencesRepository {
        return UserPreferencesRepository(
            context = context,
            syncStateStore = syncStateStore,
            onLocalChange = syncScheduler::onLocalDataChanged
        )
    }

    @Singleton
    @Provides
    fun provideWorkDayRepository(
        database: AppDatabase,
        userPreferencesRepository: UserPreferencesRepository,
        syncScheduler: SyncScheduler
    ): WorkDayRepository {
        return WorkDayRepository(
            database = database,
            currentTargetMinutes = { userPreferencesRepository.current().dailyTargetMinutes },
            onLocalChange = syncScheduler::onLocalDataChanged
        )
    }
}