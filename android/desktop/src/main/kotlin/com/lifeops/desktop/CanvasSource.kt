package com.lifeops.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.ai.safeAiAddress
import com.lifeops.briefing.httpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.coroutines.cancellation.CancellationException

/*
 * Canvas coursework, an optional plugin: off until a token is entered in
 * Settings. It offers the assignments of the courses that are active now.
 */

const val DEFAULT_CANVAS_URL = "https://jhu.instructure.com"

/** Far more than a student's courses or a course's assignments. */
private const val MAX_PAGES = 30

class CanvasSource(
    address: String,
    token: String,
    private val get: (url: String, headers: Map<String, String>) -> String =
        { url, headers -> httpRequest(url, "GET", headers = headers) },
) : TaskSource {
    // The token goes with every request, so nothing but https is used.
    private val base = requireNotNull(safeAiAddress(address)) { "Address must start with https://" }
    private val headers = mapOf("Authorization" to "Bearer ${token.trim()}")

    override val name = "canvas"

    /** Every page of [path]; an empty one ends it, whatever size the server allows. */
    private fun all(path: String): List<JSONObject> = buildList {
        for (page in 1..MAX_PAGES) {
            val join = if ('?' in path) '&' else '?'
            val body = get("$base$path${join}per_page=100&page=$page", headers)
            val rows = try {
                JSONArray(body)
            } catch (e: org.json.JSONException) {
                throw IOException("Canvas sent something other than a list")
            }
            if (rows.length() == 0) return@buildList
            for (i in 0 until rows.length()) add(rows.getJSONObject(i))
        }
        throw IOException("Canvas list did not end")
    }

    /** Also how Settings checks the token. */
    fun courses(): List<JSONObject> = all("/api/v1/courses?enrollment_state=active")

    override fun tasks(): List<SourcedTask> = courses().flatMap { course ->
        val list = course.text("course_code") ?: course.text("name")
        // A course closed by date comes with an id and nothing else.
        if (list == null) return@flatMap emptyList()
        val rows = try {
            all("/api/v1/courses/${course.getLong("id")}/assignments")
        } catch (e: IOException) {
            // One course that may not be read does not hide the others.
            if (e.message.orEmpty().let { "status 403" in it || "status 404" in it }) return@flatMap emptyList()
            throw e
        }
        rows.mapNotNull { row ->
            val title = row.text("name")
            if (title == null || row.opt("published") == false) return@mapNotNull null
            SourcedTask(
                ref = "assignment:${row.getLong("id")}",
                title = title,
                due = row.time("due_at"),
                availableFrom = row.time("unlock_at"),
                list = cleanList(list),
                notes = row.text("html_url"),
            )
        }
    }

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    private fun JSONObject.time(key: String): Long? = text(key)?.let {
        try {
            Instant.parse(it).toEpochMilli()
        } catch (e: DateTimeParseException) {
            throw IOException("Canvas sent a date that cannot be read")
        }
    }
}

/** Why the last read failed, for Settings. */
internal var canvasProblem by mutableStateOf<String?>(null)

/** One line until it is wanted. */
@Composable
internal fun CanvasRows(config: DesktopConfig, onSave: (DesktopConfig) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val on = config.canvasToken.isNotBlank()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Canvas coursework", Modifier.weight(1f), fontWeight = FontWeight.Bold)
        if (on) {
            Text(canvasProblem ?: "On", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = {
                canvasProblem = null
                open = false
                onSave(config.copy(canvasToken = ""))
            }) { Text("Turn off") }
        } else {
            TextButton(onClick = { open = !open }) { Text(if (open) "Cancel" else "Set up") }
        }
    }
    if (on || !open) return
    var token by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(config.canvasUrl.ifBlank { DEFAULT_CANVAS_URL }) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(address, { address = it }, label = { Text("Address") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Spacer(Modifier.height(8.dp))
    Button(enabled = token.isNotBlank() && address.isNotBlank() && !busy, onClick = {
        val typed = address.trim()
        val url = safeAiAddress(if ("://" in typed) typed else "https://$typed")
        if (url == null) {
            result = "Address must start with https://"
            return@Button
        }
        busy = true
        result = "Checking"
        scope.launch {
            result = try {
                withContext(Dispatchers.IO) { CanvasSource(url, token).courses() }
                onSave(config.copy(canvasUrl = url, canvasToken = token.trim()))
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Canvas did not answer"
            }
            busy = false
        }
    }) { Text("Connect") }
}
