package com.jarvis.assistant.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationEntity::class, ActivityEntity::class, MemoryEntity::class, CallRuleEntity::class,
        CallEventEntity::class, RoutineEntity::class, ReminderEntity::class, NotificationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun conversation(): ConversationDao
    abstract fun activity(): ActivityDao
    abstract fun memory(): MemoryDao
    abstract fun callRules(): CallRuleDao
    abstract fun callEvents(): CallEventDao
    abstract fun routines(): RoutineDao
    abstract fun reminders(): ReminderDao
    abstract fun notifications(): NotificationDao

    companion object {
        fun create(context: Context): JarvisDatabase =
            Room.databaseBuilder(context, JarvisDatabase::class.java, "jarvis.db").build()
    }
}
