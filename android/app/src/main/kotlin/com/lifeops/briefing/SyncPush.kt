package com.lifeops.briefing

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.messaging.FirebaseMessaging
import com.lifeops.briefing.sync.Firestore
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The computer's "something changed" push. It carries nothing: the phone reads
 * the changes itself, works out what they mean and notifies.
 */
class SyncPushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TaskSync.syncIfConfigured(applicationContext)
        DeadlineReminders.checkFromConfig(applicationContext)
        notifyWhatNeedsAttention(applicationContext)
        WakeAlarms.reschedule(applicationContext)
        return Result.success()
    }

    companion object {
        const val TYPE = "sync"
        private const val NAME = "lifeops_sync_push"

        /** A push that lands while one is running is looked at after it. */
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<SyncPushWorker>().build(),
            )
        }
    }
}

/** This phone's push address, handed to the computer along with the task changes. */
internal object PushToken {
    /** Sent again now and then, in case the computer missed it. */
    private const val AGAIN_MS = 7 * 24 * 60 * 60 * 1000L

    private fun prefs(context: Context) = context.getSharedPreferences("cloud_sync", Context.MODE_PRIVATE)

    fun due(context: Context, token: String, now: Long): Boolean = prefs(context).let {
        it.getString("push_token", null) != token || now - it.getLong("push_token_at", 0) > AGAIN_MS
    }

    /** Never throws: without it the phone is only slower. */
    suspend fun share(context: Context, remote: Firestore, now: Long = System.currentTimeMillis()) {
        runCatching {
            val token = withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine<String?> { waiting ->
                    FirebaseMessaging.getInstance().token.addOnCompleteListener {
                        waiting.resume(if (it.isSuccessful) it.result else null)
                    }
                }
            } ?: return
            if (!due(context, token, now)) return
            remote.pushToken(token, now)
            prefs(context).edit().putString("push_token", token).putLong("push_token_at", now).apply()
        }
    }
}
