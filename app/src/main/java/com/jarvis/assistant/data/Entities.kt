package com.jarvis.assistant.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "conversation")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
)

@Entity(tableName = "activity")
data class ActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tool: String,
    val label: String,
    val args: String,
    val status: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)

/** User-approved facts and preferences ("my favourite playlist is …", "Dad = Rajesh Sharma"). */
@Entity(tableName = "memory")
data class MemoryEntity(
    @PrimaryKey val key: String,
    val value: String,
    val createdAt: Long = System.currentTimeMillis(),
)

enum class CallMatch { EVERYONE, CONTACTS, STARRED, UNKNOWN, SPECIFIC }
enum class CallAction { ANNOUNCE, AUTO_ANSWER, REJECT, REJECT_WITH_MESSAGE, SILENCE, ALLOW }

@Entity(tableName = "call_rules")
data class CallRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val enabled: Boolean = true,
    val match: CallMatch,
    /** For SPECIFIC: comma-separated contact names or numbers. */
    val matchValue: String = "",
    /** Minutes after midnight; start == end means all day. */
    val startMinute: Int = 0,
    val endMinute: Int = 0,
    /** Bit 0 = Monday … bit 6 = Sunday. 127 = every day. */
    val daysMask: Int = 127,
    val action: CallAction,
    val autoAnswerDelaySec: Int = 3,
    val message: String = "",
    /** Lower runs first. */
    val priority: Int = 100,
)

@Entity(tableName = "call_events")
data class CallEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: String,
    val name: String?,
    val action: String,
    val ruleName: String?,
    val note: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Natural-language instruction run through the agent, e.g. "Give me my daily briefing". */
    val instruction: String,
    val hour: Int,
    val minute: Int,
    val daysMask: Int = 127,
    val enabled: Boolean = true,
    val lastRun: Long = 0,
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val triggerAt: Long,
    val workId: String,
    val done: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "notifications")
data class NotificationEntity(
    @PrimaryKey val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    /** WhatsApp/MessagingStyle conversation title (group name or contact). */
    val conversation: String?,
    val sender: String?,
    val isGroup: Boolean,
    val postedAt: Long,
    val read: Boolean = false,
    val canReply: Boolean = false,
    val priority: Int = 0,
)
