package com.jarvis.assistant.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.agent.tools.Origin
import com.jarvis.assistant.data.ReminderDao
import com.jarvis.assistant.data.ReminderEntity
import com.jarvis.assistant.data.RoutineEntity
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Reminders run through WorkManager so they survive reboots and process death. WorkManager
 * may fire a few minutes late under Doze; that's acceptable for reminders (alarms use the
 * Clock app, which has exact-alarm rights).
 */
object ReminderScheduler {
    suspend fun schedule(context: Context, dao: ReminderDao, text: String, atMillis: Long): Pair<Long, Boolean> {
        val workId = UUID.randomUUID()
        val id = dao.insert(ReminderEntity(text = text, triggerAt = atMillis, workId = workId.toString()))
        val req = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setId(workId)
            .setInitialDelay((atMillis - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("id" to id))
            .build()
        val wm = WorkManager.getInstance(context)
        wm.enqueue(req)
        // Verification: the job is registered with WorkManager.
        val state = runCatching { wm.getWorkInfoById(workId).get(3, TimeUnit.SECONDS)?.state }.getOrNull()
        return id to (state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.RUNNING)
    }
}

class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as JarvisApp).container
        val id = inputData.getLong("id", -1)
        val r = c.db.reminders().get(id) ?: return Result.success()
        c.notifier.postReminder(id, r.text)
        c.db.reminders().markDone(id)
        return Result.success()
    }
}

/** Each routine is a self-rescheduling one-time job aimed at its next occurrence. */
object RoutineScheduler {
    fun nextRun(r: RoutineEntity, from: LocalDateTime = LocalDateTime.now()): LocalDateTime? {
        if (r.daysMask == 0) return null
        var t = from.withHour(r.hour).withMinute(r.minute).withSecond(0).withNano(0)
        if (!t.isAfter(from)) t = t.plusDays(1)
        repeat(8) {
            if (r.daysMask and (1 shl (t.dayOfWeek.value - 1)) != 0) return t
            t = t.plusDays(1)
        }
        return null
    }

    fun schedule(context: Context, r: RoutineEntity) {
        val wm = WorkManager.getInstance(context)
        val name = "routine_${r.id}"
        if (!r.enabled) { wm.cancelUniqueWork(name); return }
        val next = nextRun(r) ?: return
        val delay = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() - System.currentTimeMillis()
        wm.enqueueUniqueWork(
            name, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RoutineWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).setInputData(workDataOf("id" to r.id)).build(),
        )
    }

    fun cancel(context: Context, id: Long) = WorkManager.getInstance(context).cancelUniqueWork("routine_$id")
}

class RoutineWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as JarvisApp).container
        val r = c.db.routines().get(inputData.getLong("id", -1)) ?: return Result.success()
        if (!r.enabled) return Result.success()
        // Don't barge into a live conversation; wait up to 2 minutes for idle.
        withTimeoutOrNull(120_000) { c.agent.awaitIdle() }
        c.agent.submit("[Scheduled routine \"${r.name}\"] ${r.instruction}", Origin.ROUTINE)
        c.db.routines().update(r.copy(lastRun = System.currentTimeMillis()))
        RoutineScheduler.schedule(applicationContext, r)
        return Result.success()
    }
}

class ModeEndWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as JarvisApp).container
        c.modes.set(inputData.getString("mode") ?: return Result.success(), false, null)
        return Result.success()
    }
}

/** "Confirm" / "Cancel" buttons on a routine's confirmation notification. */
class ConfirmationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = (context.applicationContext as JarvisApp).container
        c.notifier.cancelConfirmation()
        c.agent.resolveConfirmation(intent.getBooleanExtra(EXTRA_CONFIRM, false))
    }
    companion object { const val EXTRA_CONFIRM = "confirm" }
}
