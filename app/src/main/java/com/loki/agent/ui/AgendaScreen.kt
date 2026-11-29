package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.data.Reminder
import com.loki.agent.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun AgendaScreen(modifier: Modifier) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var todayTxt by remember { mutableStateOf("Loading…") }
    var tomorrowTxt by remember { mutableStateOf("") }
    var reminders by remember { mutableStateOf(listOf<Reminder>()) }
    var time by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var tomorrow by remember { mutableStateOf(false) }
    val fmt = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)

    LaunchedEffect(version) {
        withContext(Dispatchers.IO) {
            val today = LocalDate.now()
            todayTxt = Agent.dayText(ctx, today, "Today")
            tomorrowTxt = Agent.dayText(ctx, today.plusDays(1), "Tomorrow")
            reminders = Agent.reminders(ctx).all()
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HudHeader("loki // agenda", "Agenda")
        HudCard(Modifier.fillMaxWidth()) { Text(todayTxt, Modifier.padding(12.dp)) }
        HudCard(Modifier.fillMaxWidth()) { Text(tomorrowTxt, Modifier.padding(12.dp)) }
        Text("This is the same text Loki sends for TODAY / TOMORROW.", style = MaterialTheme.typography.bodySmall)

        HudLabel("Add a reminder", Modifier.padding(top = 6.dp), color = Hud.Fg, size = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(time, { time = it }, label = { Text("HH:MM") }, singleLine = true, modifier = Modifier.width(110.dp))
            Checkbox(tomorrow, { tomorrow = it })
            Text("Tomorrow")
        }
        OutlinedTextField(text, { text = it }, label = { Text("What") }, modifier = Modifier.fillMaxWidth())
        HudButton(onClick = {
            val t = Settings.parseTime(time)
            if (t == null || text.isBlank()) {
                Toast.makeText(ctx, "Enter a time like 18:30 and some text", Toast.LENGTH_SHORT).show()
                return@HudButton
            }
            var at = LocalDate.now().atTime(t)
            if (tomorrow || !at.isAfter(LocalDateTime.now())) at = at.plusDays(1)
            val millis = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val what = text
            scope.launch {
                withContext(Dispatchers.IO) {
                    Agent.reminders(ctx).add(millis, what)
                    Agent.log(ctx).add("reminder", "Added in app: ${at.format(fmt)} $what")
                    Agent.tick(ctx)
                }
                text = ""; time = ""; tomorrow = false; version++
            }
        }) { Text("Add") }

        HudLabel("Reminders", Modifier.padding(top = 6.dp), color = Hud.Fg, size = 12.sp)
        if (reminders.isEmpty()) Text("None yet. You can also text REMIND 18:30 something from your phone.")
        reminders.forEach { r ->
            HudCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Instant.ofEpochMilli(r.at).atZone(ZoneId.systemDefault()).format(fmt) + "  " + r.text,
                        Modifier.weight(1f)
                    )
                    HudTextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { Agent.reminders(ctx).remove(r.id); Agent.tick(ctx) }
                            version++
                        }
                    }) { Text("Delete") }
                }
            }
        }
        HudTextButton(onClick = {
            scope.launch { withContext(Dispatchers.IO) { Agent.tick(ctx) }; version++ }
        }) { Text("Refresh / run check now") }
    }
}
