package com.loki.agent.ui.hud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Label + "> _" input, for forms. */
@Composable
fun HudField(label: String, value: String, onChange: (String) -> Unit, hint: String = "", maxLines: Int = 1, error: String? = null, note: String? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        HudLabel(label, Modifier.padding(bottom = 4.dp))
        HudInput(value, onChange, Modifier.fillMaxWidth(), hint = hint, maxLines = maxLines)
        when {
            error != null -> HudLogLine("✕ $error", Modifier.padding(top = 3.dp), color = Hud.RedText)
            note != null -> HudLogLine(note, Modifier.padding(top = 3.dp), color = Hud.Muted)
        }
    }
}

/** A "› text" warning line block in red. */
@Composable
fun HudWarn(text: String, color: Color = Hud.RedText) = HudLogLine("! $text", Modifier.padding(vertical = 2.dp), color = color)
