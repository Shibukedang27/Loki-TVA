package com.loki.agent.ui

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.jobs.Jobs
import com.loki.agent.jobs.NotifWatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The applications list: what the notification watcher picked up. */
@Composable
fun JobsScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val list = remember(refresh) { Jobs.store(ctx).all().sortedByDescending { it.time } }
    val fmt = remember { SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH) }
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Job updates", style = MaterialTheme.typography.headlineSmall)
        if (!NotifWatcher.enabled(ctx)) {
            Text("Notification access is off, so nothing is being picked up.", color = MaterialTheme.colorScheme.error)
            Button(onClick = { ctx.startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text("Turn on notification access") }
        }
        Text("Interview, offer, assignment and shortlist mails come to your phone as SMS straight away. " +
            "Everything is in the 8 pm summary. Send APPS by SMS for the last 7 days.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { refresh++ }) { Text("Refresh") }
            OutlinedButton(onClick = { Jobs.store(ctx).clear(); refresh++ }) { Text("Clear list") }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.key + it.time }) { a ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text("${a.kind.label} · ${a.source} · ${fmt.format(Date(a.time))}", style = MaterialTheme.typography.labelMedium,
                            color = if (a.kind.urgent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(a.title, style = MaterialTheme.typography.titleSmall)
                        if (a.text.isNotBlank()) Text(a.text, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                    }
                }
            }
        }
    }
}
