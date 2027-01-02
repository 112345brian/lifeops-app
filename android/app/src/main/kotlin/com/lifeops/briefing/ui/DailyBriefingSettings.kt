package com.lifeops.briefing.ui

import com.lifeops.briefing.news.HeadlineStore
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.LifeOpsComputeWorker
import com.lifeops.briefing.board.BoardRefresh
import com.lifeops.briefing.news.redrawNews
import kotlinx.coroutines.launch
import com.lifeops.briefing.WidgetConfigStore
import com.lifeops.briefing.daily.NewsSettingsView

@Composable
internal fun DailyBriefingPage(context: Context) {
    var settings by remember { mutableStateOf(DailyBriefingStore.settings(context)) }
    val scope = rememberCoroutineScope()
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // A sync may have changed them while this page was away.
    LifecycleResumeEffect(Unit) {
        settings = DailyBriefingStore.settings(context)
        onPauseOrDispose {}
    }
    Group {
        NavRow("Open briefing", "") { context.startActivity(Intent(context, DailyBriefingActivity::class.java)) }
    }
    NewsSettingsView(
        settings,
        onChange = { next ->
            if (next.deliver && !settings.deliver && Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            DailyBriefingStore.edit(context, settings, next)
            settings = DailyBriefingStore.settings(context)
            // Muting shows at once; a new source is read by the tick.
            scope.launch {
                redrawNews(context)
                BoardRefresh.redraw(context)
            }
            LifeOpsComputeWorker.enqueueOnce(context)
        },
        guardianKey = remember { WidgetConfigStore.getGuardianKey(context) },
        onGuardianKey = {
            WidgetConfigStore.saveGuardianKey(context, it)
            HeadlineStore.expire(context)
        },
        delivery = true,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}
