package com.lifeops.briefing.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlin.coroutines.cancellation.CancellationException

/** "Done: title · Undo", as on Today, for Tasks and Calendar. A failed undo says why. */
internal suspend fun SnackbarHostState.offerUndo(title: String, undo: suspend () -> Unit) {
    currentSnackbarData?.dismiss()
    val answer = showSnackbar("Done: $title", actionLabel = "Undo", duration = SnackbarDuration.Long)
    if (answer != SnackbarResult.ActionPerformed) return
    try {
        undo()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        showSnackbar(e.message ?: "Couldn't undo.")
    }
}
