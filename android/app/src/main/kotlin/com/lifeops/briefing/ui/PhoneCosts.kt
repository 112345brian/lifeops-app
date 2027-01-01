package com.lifeops.briefing.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.BriefingStore
import com.lifeops.briefing.CostFile
import com.lifeops.briefing.PhoneCosts
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.toSync
import com.lifeops.briefing.Spend
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.ai.provider
import com.lifeops.briefing.autoMatches
import com.lifeops.briefing.fetchYnabSpending
import com.lifeops.briefing.storedCosts
import androidx.compose.runtime.LaunchedEffect
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How far back spending is looked for by itself. */
private const val MATCH_DAYS = 60L

/** Gives every screen under it the costs, the money figures and a way to change them. */
@Composable
fun ProvidePhoneCosts(content: @Composable () -> Unit) {
    val context: Context = LocalContext.current.applicationContext
    val file = remember(context) { PhoneCosts.file(context) }
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val version by PhoneCosts.version.collectAsState()
    val values by produceState(emptyMap<String, String>(), version) {
        value = withContext(Dispatchers.IO) { file.values() }
    }
    val rows by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val tasks = remember(rows) { rows.map { it.toSync() } }
    val money by remember(context) {
        BriefingStore.flow(context).map { it.briefing?.ynabCategoryBalances.orEmpty() }
    }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    fun change(changes: Map<String, String>) {
        scope.launch {
            withContext(Dispatchers.IO) { file.change(changes) }
            PhoneCosts.changed()
            localTasksChanged(context)
        }
    }
    // Both read at each use, so a key or token entered later counts at once.
    val ai = WidgetConfigStore.getAiSettings(context)
    val token = WidgetConfigStore.getYnabToken(context)
    val spending: ((LocalDate) -> List<Spend>)? = token?.let {
        { since -> fetchYnabSpending(it, WidgetConfigStore.getYnabBudget(context).ifBlank { "last-used" }, since) }
    }
    // What past events really cost, noted once per opening of the app.
    LaunchedEffect(token, values.isNotEmpty()) {
        val today = LocalDate.now()
        val open = storedCosts(values).filter { it.txn == null && it.day < today && it.day > today.minusDays(MATCH_DAYS) }
        if (spending == null || open.isEmpty()) return@LaunchedEffect
        val found = withContext(Dispatchers.IO) {
            runCatching { autoMatches(file.values(), spending(open.minOf { it.day }), today) }.getOrDefault(emptyMap())
        }
        if (found.isNotEmpty()) change(found)
    }
    val host = CostHost(
        values, tasks, money, ::change,
        ask = if (ai.ready) ({ prompt -> ai.provider().complete(prompt, 150) }) else null,
        spending = spending,
    )
    CompositionLocalProvider(LocalCosts provides host, content = content)
}
