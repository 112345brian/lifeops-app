package com.lifeops.briefing.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.openPartsQuestion

/**
 * Asks before a task with open parts is finished or deleted. Every such path of a
 * screen goes through [before], and the screen draws [PartsAskDialog].
 */
class PartsAsk {
    class Question(val words: String, val verb: String, val action: () -> Unit)

    /** In the order asked: a list can finish several in one go. */
    val waiting = mutableStateListOf<Question>()

    /** Runs [action] at once when no part of [ids] is left open, else only once the user says so. */
    fun before(ids: List<String>, tasks: List<SyncTask>, verb: String, action: () -> Unit) {
        val words = openPartsQuestion(ids, tasks, deleting = verb == "Delete") ?: return action()
        waiting += Question(words, verb, action)
    }

    fun answer(yes: Boolean) {
        val asked = waiting.removeFirstOrNull() ?: return
        if (yes) asked.action()
    }
}

@Composable
fun PartsAskDialog(ask: PartsAsk) {
    val asked = ask.waiting.firstOrNull() ?: return
    AlertDialog(
        onDismissRequest = { ask.answer(false) },
        title = { Text("${asked.verb} with tasks still open?") },
        text = { Text(asked.words) },
        confirmButton = { TextButton(onClick = { ask.answer(true) }) { Text("${asked.verb} anyway") } },
        dismissButton = { TextButton(onClick = { ask.answer(false) }) { Text("Cancel") } },
    )
}
