package com.lifeops.briefing.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.DailyBriefingStore
import com.lifeops.briefing.buildDailyBriefing
import com.lifeops.briefing.daily.DailyBriefingView
import com.lifeops.briefing.daily.refreshProblem
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** The full briefing; where its notification leads. */
class DailyBriefingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        actionBar?.hide()
        ThemePref.load(this)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                Surface(Modifier.fillMaxSize()) {
                    var briefing by remember { mutableStateOf(DailyBriefingStore.latest(this)) }
                    var busy by remember { mutableStateOf(false) }
                    var problem by remember { mutableStateOf<String?>(null) }
                    val scope = rememberCoroutineScope()
                    Column(
                        Modifier.statusBarsPadding().navigationBarsPadding()
                            .verticalScroll(rememberScrollState()).padding(16.dp),
                    ) {
                        ScreenTitle("Briefing")
                        DailyBriefingView(briefing, busy, problem = problem, onRefresh = {
                            busy = true
                            problem = null
                            scope.launch {
                                try {
                                    briefing = buildDailyBriefing(applicationContext).briefing
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    problem = refreshProblem(e)
                                }
                                busy = false
                            }
                        })
                    }
                }
            }
        }
    }
}
