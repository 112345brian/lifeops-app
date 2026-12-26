package com.lifeops.briefing

import com.lifeops.briefing.ui.SettingsScreen
import com.lifeops.briefing.ui.LifeOpsTheme
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Settings screen: panel base URL (used by [OpenPanelAction]'s tap-to-open
 * deep link, and as the target for FCM-token registration/next-tasks calls)
 * and auth token (used by [LifeOpsComputeWorker]/[CompleteTaskAction] and
 * FCM-token registration -- the briefing push itself needs neither, Firebase
 * handles delivery). Also doubles as the app's only launcher activity, since
 * the widget itself has no other UI entry point. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        actionBar?.hide()
        if (intent.getBooleanExtra(EXTRA_FORCE_YNAB_REFRESH, false)) {
            lifecycleScope.launch {
                WidgetConfigStore.importYnabConfigFileIfPresent(this@SettingsActivity)
                refreshYnabCategoriesIfConfigured(this@SettingsActivity, force = true)
                Toast.makeText(this@SettingsActivity, "Refreshed YNAB", Toast.LENGTH_SHORT).show()
                finish()
            }
            return
        }
        com.lifeops.briefing.ui.ThemePref.load(this)
        setContent {
            LifeOpsTheme(darkTheme = com.lifeops.briefing.ui.ThemePref.isDark()) {
                SettingsScreen(context = this, onClose = { finish() })
            }
        }
    }
}

private const val EXTRA_FORCE_YNAB_REFRESH = "forceYnabRefresh"
