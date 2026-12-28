package com.lifeops.briefing.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.scheduling.DocBlock
import com.lifeops.briefing.scheduling.SCRIPT_DOCS

/** The scripting documentation, kept in the app so it reads offline. */
@Composable
fun ScriptDocs(modifier: Modifier = Modifier) {
    // Selectable, so an example can be copied into a file.
    SelectionContainer {
        Column(modifier.fillMaxWidth()) {
            SCRIPT_DOCS.forEach { block ->
                when (block) {
                    is DocBlock.Heading -> Text(block.text, Modifier.padding(top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleMedium)
                    is DocBlock.Body -> Text(block.text, Modifier.padding(vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium)
                    is DocBlock.Code -> Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Text(block.text, Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    }
                    is DocBlock.Names -> block.names.forEach { (name, meaning) ->
                        Column(Modifier.padding(vertical = 3.dp)) {
                            Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary)
                            Text(meaning, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
