package com.kai.assistant.standalone.evolution

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kai.assistant.standalone.personal.EvoAuditLogEntity
import com.kai.assistant.standalone.personal.KaiPersonalDatabase
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Nightly sleep-time consolidation for personal memory.
 * Marks consolidating=true so the quiet path returns [QuietPath.NO_REPLY].
 * Never touches kai_books / biz_*.
 */
class SleepTimeConsolidationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = EvolutionPrefs(applicationContext)
        prefs.consolidating = true
        return try {
            val store = temporalMemoryStore(applicationContext)
            // Prefer entries older than 7 days as stale candidates for soft invalidate.
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
            val stale = store.let {
                // Gateway-level: gather keys from packed overflow / old non-core.
                val all = RoomTemporalMemoryGateway(applicationContext).all()
                all.filter {
                    !it.invalidateNeverDelete &&
                        it.category != TemporalMemoryPolicy.CATEGORY_CORE &&
                        it.updatedAtMs in 1 until cutoff
                }.map { it.key }.toSet()
            }
            val result = store.runConsolidation(staleKeys = stale)
            prefs.lastConsolidationAtMs = System.currentTimeMillis()
            KaiPersonalDatabase.get(applicationContext).auditLog().insert(
                EvoAuditLogEntity(
                    action = "sleep_consolidation",
                    level = "info",
                    detail = "tokens=${result.packed.tokenCount}; invalidated=${result.invalidatedKeys.size}; deleted=${result.deletedKeys.size}",
                    outcome = QuietPath.NO_REPLY,
                ),
            )
            Result.success(
                workDataOf(
                    KEY_TOKENS to result.packed.tokenCount,
                    KEY_INVALIDATED to result.invalidatedKeys.size,
                    KEY_DELETED to result.deletedKeys.size,
                    KEY_OUTCOME to QuietPath.NO_REPLY,
                ),
            )
        } catch (t: Throwable) {
            Result.retry()
        } finally {
            prefs.consolidating = false
        }
    }

    companion object {
        const val UNIQUE_WORK = "kai_sleep_time_consolidation"
        const val KEY_TOKENS = "tokens"
        const val KEY_INVALIDATED = "invalidated"
        const val KEY_DELETED = "deleted"
        const val KEY_OUTCOME = "outcome"

        fun schedule(context: Context) {
            val delayMs = millisUntilNextQuietWindow()
            val request = PeriodicWorkRequestBuilder<SleepTimeConsolidationWorker>(
                24,
                TimeUnit.HOURS,
            )
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        /** Delay until local quiet start hour (default midnight). */
        fun millisUntilNextQuietWindow(
            now: Calendar = Calendar.getInstance(),
            startHour: Int = QuietPath.DEFAULT_QUIET_START_HOUR,
        ): Long {
            val target = now.clone() as Calendar
            target.set(Calendar.HOUR_OF_DAY, startHour)
            target.set(Calendar.MINUTE, 0)
            target.set(Calendar.SECOND, 0)
            target.set(Calendar.MILLISECOND, 0)
            if (!target.after(now)) {
                target.add(Calendar.DAY_OF_YEAR, 1)
            }
            return (target.timeInMillis - now.timeInMillis).coerceAtLeast(1L)
        }
    }
}
