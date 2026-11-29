package com.loki.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmClient
import com.loki.agent.brain.LlmResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chat history lives here so it survives switching tabs (cleared when the app is killed). */
object ChatHistory {
    val messages = mutableStateListOf<ChatMsg>()
}

@Composable
fun ChatScreen(modifier: Modifier) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var withSchedule by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val msgs = ChatHistory.messages

    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.size - 1) }

    Column(modifier.fillMaxSize().imePadding().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chat", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Text("Share schedule", style = MaterialTheme.typography.bodySmall)
            Switch(withSchedule, { withSchedule = it }, Modifier.padding(start = 6.dp))
            TextButton(onClick = { msgs.clear(); status = "" }) { Text("Clear") }
        }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(msgs) { m ->
                val mine = m.role == "user"
                Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Text(
                        m.content,
                        Modifier
                            .background(
                                if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(12.dp)
                            )
                            .padding(10.dp)
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Ask Loki") }, maxLines = 4)
            Button(
                enabled = !busy && input.isNotBlank(),
                modifier = Modifier.padding(start = 8.dp),
                onClick = {
                    msgs += ChatMsg("user", input.trim())
                    input = ""
                    busy = true
                    status = "Thinking…"
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val history = msgs.takeLast(12)
                            LlmClient.chat(
                                Agent.settings(ctx).endpoints(),
                                listOf(Agent.systemPrompt(ctx, withSchedule)) + history
                            )
                        }
                        when (result) {
                            is LlmResult.Ok -> { msgs += ChatMsg("assistant", result.text); status = "Answered by ${result.endpoint}" }
                            is LlmResult.Fail -> status = "No model answered: " + result.errors.joinToString(" | ")
                        }
                        busy = false
                    }
                }
            ) { Text("Send") }
        }
    }
}
