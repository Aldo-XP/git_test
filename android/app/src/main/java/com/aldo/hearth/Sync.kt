package com.aldo.hearth

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Keeps the widget in step with the house:
 *  - every 30 min (when online) it pulls the list, so changes made in the app show up;
 *  - at 4 AM yesterday's list comes off and today's comes in;
 *  - check-offs go out right away, and wait for a connection if there isn't one.
 */
object Sync {
    private const val PERIODIC = "hearth-refresh"
    private const val TURNOVER = "hearth-turnover"
    private const val NOW = "hearth-sync"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Cheap and idempotent: call it whenever the widget draws or the app opens. */
    fun ensureScheduled(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES).setConstraints(online).build(),
        )
        // KEEP: a turnover that's already waiting stays; once it has run, the next one gets lined up here.
        wm.enqueueUniqueWork(
            TURNOVER, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<TurnoverWorker>()
                .setInitialDelay(HouseDay.untilNextTurnover().toMillis(), TimeUnit.MILLISECONDS)
                .build(),
        )
    }

    /** Send queued check-offs and pull the list as soon as there's a connection. */
    fun refreshSoon(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NOW, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build(),
        )
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork(PERIODIC)
            cancelUniqueWork(TURNOVER)
        }
    }

    /** Send queued check-offs, then pull today's list. True when the house answered. */
    suspend fun run(context: Context): Boolean = withContext(Dispatchers.IO) {
        val store = Store(context)
        val person = store.person ?: return@withContext true
        var ok = true
        for (p in store.pending()) {
            try {
                Net.log(store, p)
                store.sent(p)
            } catch (e: HttpError) {
                // a chore the house no longer has (deleted, or a bad date) can never go through: let it go
                if (e.code == 400 || e.code == 404) {
                    store.sent(p)
                } else {
                    ok = false
                    store.lastError = describe(e)
                    break
                }
            } catch (e: IOException) {
                ok = false
                store.lastError = describe(e)
                break
            }
        }
        try {
            store.saveDay(Net.today(store, person))
            if (ok) store.lastError = null
        } catch (e: IOException) {
            ok = false
            store.lastError = describe(e)
        }
        ensureScheduled(context)
        ChoresWidget.redraw(context)
        ok
    }

    fun describe(e: Exception): String = when {
        e is HttpError && e.code == 401 -> "The house didn't take the invite key"
        e is HttpError && e.code == 429 -> "Too many tries; waiting a minute"
        // a bare "HTTP 502" means the house (or the way to it) is down, not that it said no
        e is HttpError -> e.message?.takeUnless { it.startsWith("HTTP ") } ?: "The house isn't answering"
        else -> "Can't reach the house"
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when {
        Sync.run(applicationContext) -> Result.success()
        runAttemptCount < 5 -> Result.retry()
        else -> Result.failure()
    }
}

/** 4 AM: yesterday's list comes off the widget; today's comes in once there's a connection. */
class TurnoverWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Ui.reset()
        ChoresWidget.redraw(applicationContext)
        Sync.refreshSoon(applicationContext)
        return Result.success()
    }
}
