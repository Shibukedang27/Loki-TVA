package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.data.LogLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogScreen(modifier: Modifier) {
    val ctx = LocalContext.current.applicationContext
    var version by remember { mutableIntStateOf(0) }
    var lines by remember { mutableStateOf(listOf<LogLine>()) }
    val fmt = remember { SimpleDateFormat("d MMM HH:mm:ss", Locale.ENGLISH) }
    LaunchedEffect(version) { lines = withContext(Dispatchers.IO) { Agent.log(ctx).recent() } }

    Column(modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { HudHeader("loki // action log", "Action log") }
            HudTextButton(onClick = { version++ }) { Text("REFRESH") }
            HudTextButton(onClick = { Agent.log(ctx).clear(); version++ }) { Text("CLEAR") }
        }
        if (lines.isEmpty()) Text("Nothing yet.")
        LazyColumn {
            items(lines) { l ->
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text("${fmt.format(Date(l.time))} · ${l.tag}", style = MaterialTheme.typography.labelSmall)
                    Text(l.text, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
}
