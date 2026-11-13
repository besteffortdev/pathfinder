package com.example.pathfinder_vpn.core.database

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DatabaseModule {
    @Binds
    abstract fun profileRepository(impl: RoomProfileRepository): ProfileRepository

    @Binds
    abstract fun importHistoryRepository(impl: RoomImportHistoryRepository): ImportHistoryRepository

    @Binds
    abstract fun failoverGroupRepository(impl: RoomFailoverGroupRepository): FailoverGroupRepository

    @Binds
    abstract fun firewallRuleRepository(impl: RoomFirewallRuleRepository): FirewallRuleRepository

    @Binds
    abstract fun connectionHistoryRepository(impl: RoomConnectionHistoryRepository): ConnectionHistoryRepository

    companion object {
        @Provides
        @Singleton
        fun database(@ApplicationContext context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "pathfinder.db")
                // Pre-release only: replace with real migrations before the first deployed build.
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()

        @Provides
        fun profileDao(db: AppDatabase): ProfileDao = db.profileDao()

        @Provides
        fun importHistoryDao(db: AppDatabase): ImportHistoryDao = db.importHistoryDao()

        @Provides
        fun failoverGroupDao(db: AppDatabase): FailoverGroupDao = db.failoverGroupDao()

        @Provides
        fun firewallRuleDao(db: AppDatabase): FirewallRuleDao = db.firewallRuleDao()

        @Provides
        fun connectionEventDao(db: AppDatabase): ConnectionEventDao = db.connectionEventDao()
    }
}
