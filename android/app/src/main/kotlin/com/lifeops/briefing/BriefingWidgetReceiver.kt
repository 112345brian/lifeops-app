package com.lifeops.briefing

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/** The periodic pull outlives the widgets: the app and computer sync need it too. */
abstract class BaseBriefingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BriefingWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        LifeOpsComputeWorker.schedulePeriodic(context)
        // Don't make a freshly-placed widget wait up to 15 minutes (or an
        // FCM push that may never come, e.g. no token registered yet) for
        // its first content -- fire one immediate pull too. Routed through
        // enqueueOnce (KEEP) rather than a bare enqueue() so onEnabled
        // firing again for a second placed provider doesn't stack a
        // concurrent duplicate tick on top of one already running.
        LifeOpsComputeWorker.enqueueOnce(context)
    }
}

class BriefingWidgetReceiver : BaseBriefingWidgetReceiver()
class GymWidgetReceiver : BaseBriefingWidgetReceiver()
class MoneyWidgetReceiver : BaseBriefingWidgetReceiver()
class CourseworkWidgetReceiver : BaseBriefingWidgetReceiver()
class WeatherWidgetReceiver : BaseBriefingWidgetReceiver()
class SleepWidgetReceiver : BaseBriefingWidgetReceiver()
class SocialWidgetReceiver : BaseBriefingWidgetReceiver()
class EventsWidgetReceiver : BaseBriefingWidgetReceiver()
class ComboWidgetReceiver : BaseBriefingWidgetReceiver()
class StripWidgetReceiver : BaseBriefingWidgetReceiver()
class StripTallWidgetReceiver : BaseBriefingWidgetReceiver()
