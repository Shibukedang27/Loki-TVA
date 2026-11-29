package com.loki.agent.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.web.BrowserActivity

private val PAGES = listOf(
    "Images" to "Make pictures with Gemini / NVIDIA, gallery and share",
    "Jobs" to "Job updates picked up from Gmail and job app notifications",
    "Model" to "Download or import the offline model",
    "Log" to "Everything Loki did",
    "Settings" to "Owner number, reminders, models and keys, pins, alerts",
    "Browser" to "Loki Browser: log in to Pinterest and other sites",
)

/** The overflow tab: a list of pages, each opens full screen with a Back button. */
@Composable
fun MoreScreen(modifier: Modifier, page: String, open: (String) -> Unit) {
    val ctx = LocalContext.current
    if (page.isNotEmpty()) {
        BackHandler { open("") }
        Column(modifier.fillMaxSize()) {
            TextButton(onClick = { open("") }, modifier = Modifier.padding(start = 4.dp)) { Text("< Back") }
            val m = Modifier.weight(1f)
            when (page) {
                "Images" -> ImagesScreen(m)
                "Jobs" -> JobsScreen(m)
                "Model" -> ModelScreen(m)
                "Log" -> LogScreen(m)
                "Settings" -> SettingsScreen(m) { open(it) }
                else -> open("")
            }
        }
        return
    }
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("More", style = MaterialTheme.typography.headlineSmall)
        PAGES.forEach { (name, about) ->
            Card(onClick = {
                if (name == "Browser") ctx.startActivity(Intent(ctx, BrowserActivity::class.java)) else open(name)
            }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    Text(about, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
