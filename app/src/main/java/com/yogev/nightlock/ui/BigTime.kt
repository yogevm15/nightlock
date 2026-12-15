package com.yogev.nightlock.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/** A big time with a small AM/PM aligned to its baseline; never wraps. */
@Composable
fun BigTime(time: Pair<String, String?>, style: TextStyle, suffixStyle: TextStyle, color: Color = Color.Unspecified) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(time.first, style = style, color = color, maxLines = 1, softWrap = false,
            modifier = Modifier.alignByBaseline())
        time.second?.let {
            Spacer(Modifier.width(4.dp))
            Text(it, style = suffixStyle, color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
        }
    }
}
