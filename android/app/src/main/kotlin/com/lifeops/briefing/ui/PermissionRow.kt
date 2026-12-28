package com.lifeops.briefing.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** [check] now and again each time the app comes back, as after a visit to system settings. */
@Composable
internal fun rememberOnResume(check: () -> Boolean): MutableState<Boolean> {
    val state = remember { mutableStateOf(check()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { state.value = check() }
    return state
}

/** A green circle with a tick. */
@Composable
internal fun GrantedMark(modifier: Modifier = Modifier) {
    Box(
        modifier.size(24.dp).background(Color(0xFF2E7D32), CircleShape)
            .clearAndSetSemantics { contentDescription = "Allowed" },
        contentAlignment = Alignment.Center,
    ) {
        Text("✓", color = Color.White, fontWeight = FontWeight.Black)
    }
}

/** A permission: ticked once granted, otherwise the button that asks for it. */
@Composable
internal fun PermissionRow(title: String, granted: Boolean, action: String, modifier: Modifier = Modifier, onAllow: () -> Unit) {
    Row(Modifier.fillMaxWidth().then(modifier), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.ExtraBold)
        if (granted) GrantedMark() else TextButton(onClick = onAllow) { Text(action) }
    }
}
