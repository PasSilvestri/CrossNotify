package com.crossnotify.app.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.crossnotify.app.data.db.CrossNotifyDatabase
import com.crossnotify.app.data.db.InboxDao
import com.crossnotify.app.data.db.OutboxDao
import com.crossnotify.app.data.db.RelayChannelDao
import com.crossnotify.app.data.db.RelayNotificationMapDao
import com.crossnotify.app.data.db.SeenOriginDao
import com.crossnotify.app.data.db.ServerDao
import com.crossnotify.app.data.db.SubscriptionDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE subscriptions ADD COLUMN allowActions INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE inbox ADD COLUMN handledAt INTEGER")
            db.execSQL("ALTER TABLE inbox ADD COLUMN handledReason TEXT")
        }
    }

    private val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE inbox ADD COLUMN threadKey TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_inbox_channelId_threadKey ON inbox(channelId, threadKey)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS relay_notification_map (
                    notificationId TEXT NOT NULL PRIMARY KEY,
                    channelId TEXT NOT NULL,
                    sbnKey TEXT NOT NULL,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS index_relay_notification_map_sbnKey ON relay_notification_map(sbnKey)")
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): CrossNotifyDatabase {
        return Room.databaseBuilder(
            context,
            CrossNotifyDatabase::class.java,
            "crossnotify.db"
        )
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.query("PRAGMA secure_delete = ON").close()
                }
            })
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideServerDao(db: CrossNotifyDatabase): ServerDao = db.serverDao()

    @Provides
    fun provideRelayChannelDao(db: CrossNotifyDatabase): RelayChannelDao = db.relayChannelDao()

    @Provides
    fun provideSubscriptionDao(db: CrossNotifyDatabase): SubscriptionDao = db.subscriptionDao()

    @Provides
    fun provideInboxDao(db: CrossNotifyDatabase): InboxDao = db.inboxDao()

    @Provides
    fun provideOutboxDao(db: CrossNotifyDatabase): OutboxDao = db.outboxDao()

    @Provides
    fun provideSeenOriginDao(db: CrossNotifyDatabase): SeenOriginDao = db.seenOriginDao()

    @Provides
    fun provideRelayNotificationMapDao(db: CrossNotifyDatabase): RelayNotificationMapDao =
        db.relayNotificationMapDao()
}
