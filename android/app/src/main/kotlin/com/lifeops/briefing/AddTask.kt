package com.lifeops.briefing

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.height
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.lifeops.briefing.ui.ShareActivity

/*
 * Adding a task from outside the app: the quick settings tile, the launcher
 * shortcut (res/xml/shortcuts.xml) and the widget's + all open the add form.
 */

/** Opens [ShareActivity] with an empty add form. */
const val ACTION_ADD_TASK = "com.lifeops.briefing.ADD_TASK"

internal fun addTaskIntent(context: Context): Intent = Intent(context, ShareActivity::class.java)
    .setAction(ACTION_ADD_TASK)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

class AddTaskAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        context.startActivity(addTaskIntent(context))
    }
}

/** How wide and tall the widget's + is: never under a finger's 48dp. */
internal fun addButtonDp(scale: Float): Int = maxOf(WIDGET_TOUCH_DP, (28 * scale).toInt())

/** The widget's +. [size] no longer shrinks the target: a caller sizes its row by [addButtonDp]. */
@Composable
internal fun AddButton(color: ColorProvider, scale: Float, @Suppress("UNUSED_PARAMETER") size: Int = 28) {
    Box(
        GlanceModifier.width(addButtonDp(scale).dp).height(addButtonDp(scale).dp)
            .clickable(actionRunCallback<AddTaskAction>()),
        contentAlignment = Alignment.Center,
    ) {
        Text("+", style = TextStyle(fontWeight = FontWeight.Bold, fontSize = scaledSp(22f, scale).sp, color = color))
    }
}

class AddTaskTile : TileService() {
    override fun onStartListening() {
        // A button, not a switch: it never shows as turned on.
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(::open) else open()
    }

    @Suppress("DEPRECATION")
    private fun open() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, addTaskIntent(this), PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(addTaskIntent(this))
        }
    }
}
