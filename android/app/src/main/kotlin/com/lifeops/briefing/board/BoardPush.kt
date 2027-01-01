package com.lifeops.briefing.board

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lifeops.briefing.postServerNotification

/** Takes a "board" message from the server: new cards for the widgets, and maybe a notification. */
class BoardPushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val payload = inputData.getString(KEY_PAYLOAD) ?: return Result.failure()
        return if (receive(applicationContext, payload)) Result.success() else Result.failure()
    }

    companion object {
        const val TYPE = "board"
        private const val KEY_PAYLOAD = "payload"

        fun enqueue(context: Context, payload: String) {
            WorkManager.getInstance(context).enqueue(
                OneTimeWorkRequestBuilder<BoardPushWorker>().setInputData(workDataOf(KEY_PAYLOAD to payload)).build(),
            )
        }

        /** False when [payload] is not a push. A stale one is dropped, notification and all. */
        internal suspend fun receive(
            context: Context,
            payload: String,
            notify: (PushNotice) -> Unit = { postServerNotification(context, it.key, it.title, it.text) },
        ): Boolean {
            val snapshot = PushSnapshot.parse(payload) ?: return false
            if (!BoardStore.keepPushed(context, snapshot)) return true
            PushSnapshot.notice(payload)?.let(notify)
            BoardRefresh.redraw(context)
            return true
        }
    }
}
