package com.lifeops.briefing.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private val HEADING = Regex("^#{1,6}\\s+")
private val BULLET = Regex("^(\\s*)[-*]\\s+")
private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|(?<![\\w*])\\*(?![\\s*])([^*]+?)(?<!\\s)\\*(?![\\w*])")

/** The little markdown Claude writes: headings, bullets, bold, italics and code.
 * Anything unmatched stays as typed. `.text` is the same without the marks, for notifications. */
fun markdownText(source: String): AnnotatedString = buildAnnotatedString {
    source.trim().lines().forEachIndexed { index, raw ->
        if (index > 0) append('\n')
        val heading = HEADING.containsMatchIn(raw)
        val line = BULLET.replace(HEADING.replace(raw, ""), "$1• ")
        if (heading) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(line) } else inline(line)
    }
}

private fun AnnotatedString.Builder.inline(line: String) {
    var at = 0
    INLINE.findAll(line).forEach { match ->
        append(line.substring(at, match.range.first))
        val (bold, code, italic) = match.destructured
        when {
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
            code.isNotEmpty() -> append(code)
            else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
        }
        at = match.range.last + 1
    }
    append(line.substring(at))
}
