package com.jarvis.assistant.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Insert suspend fun insert(e: ConversationEntity)
    @Query("SELECT * FROM conversation ORDER BY timestamp DESC LIMIT 300") fun recent(): Flow<List<ConversationEntity>>
    @Query("DELETE FROM conversation") suspend fun clear()
}

@Dao
interface ActivityDao {
    @Insert suspend fun insert(e: ActivityEntity)
    @Query("SELECT * FROM activity ORDER BY timestamp DESC LIMIT 500") fun recent(): Flow<List<ActivityEntity>>
    @Query("DELETE FROM activity") suspend fun clear()
}

@Dao
interface MemoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(e: MemoryEntity)
    @Query("SELECT * FROM memory ORDER BY createdAt DESC") suspend fun all(): List<MemoryEntity>
    @Query("SELECT * FROM memory ORDER BY createdAt DESC") fun observe(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memory WHERE `key` = :key") suspend fun get(key: String): MemoryEntity?
    @Query("DELETE FROM memory WHERE `key` = :key") suspend fun delete(key: String): Int
    @Query("DELETE FROM memory") suspend fun clear()
}

@Dao
interface CallRuleDao {
    @Insert suspend fun insert(e: CallRuleEntity): Long
    @Update suspend fun update(e: CallRuleEntity)
    @Delete suspend fun delete(e: CallRuleEntity)
    @Query("SELECT * FROM call_rules ORDER BY priority, id") fun observe(): Flow<List<CallRuleEntity>>
    @Query("SELECT * FROM call_rules WHERE enabled = 1 ORDER BY priority, id") suspend fun enabled(): List<CallRuleEntity>
}

@Dao
interface CallEventDao {
    @Insert suspend fun insert(e: CallEventEntity)
    @Query("SELECT * FROM call_events ORDER BY timestamp DESC LIMIT 200") fun observe(): Flow<List<CallEventEntity>>
}

@Dao
interface RoutineDao {
    @Insert suspend fun insert(e: RoutineEntity): Long
    @Update suspend fun update(e: RoutineEntity)
    @Delete suspend fun delete(e: RoutineEntity)
    @Query("SELECT * FROM routines ORDER BY hour, minute") fun observe(): Flow<List<RoutineEntity>>
    @Query("SELECT * FROM routines WHERE id = :id") suspend fun get(id: Long): RoutineEntity?
    @Query("SELECT * FROM routines WHERE enabled = 1") suspend fun enabled(): List<RoutineEntity>
}

@Dao
interface ReminderDao {
    @Insert suspend fun insert(e: ReminderEntity): Long
    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY triggerAt") fun upcoming(): Flow<List<ReminderEntity>>
    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY triggerAt") suspend fun upcomingList(): List<ReminderEntity>
    @Query("UPDATE reminders SET done = 1 WHERE id = :id") suspend fun markDone(id: Long)
    @Query("SELECT * FROM reminders WHERE id = :id") suspend fun get(id: Long): ReminderEntity?
}

@Dao
interface NotificationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(e: NotificationEntity)
    @Query("SELECT * FROM notifications WHERE (:pkg IS NULL OR packageName = :pkg) AND (:unreadOnly = 0 OR read = 0) AND postedAt > :since ORDER BY priority DESC, postedAt DESC LIMIT :limit")
    suspend fun query(pkg: String?, unreadOnly: Boolean, since: Long, limit: Int): List<NotificationEntity>
    @Query("UPDATE notifications SET read = 1 WHERE `key` IN (:keys)") suspend fun markRead(keys: List<String>)
    @Query("DELETE FROM notifications WHERE postedAt < :before") suspend fun prune(before: Long)
    @Query("DELETE FROM notifications") suspend fun clear()
}
