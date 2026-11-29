package com.loki.agent.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.loki.agent.agent.AgentService

enum class Tab(val label: String, val icon: ImageVector) {
    Setup("Setup", Icons.Filled.Home),
    Agenda("Agenda", Icons.Filled.DateRange),
    Chat("Chat", Icons.Filled.Email),
    Pins("Pins", Icons.Filled.Star),
    Vault("Vault", Icons.Filled.Lock),
    More("More", Icons.Filled.Menu),
}

// FragmentActivity because BiometricPrompt needs it
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AgentService.start(applicationContext)
        val start = intent?.getStringExtra("tab")?.let { t -> Tab.entries.firstOrNull { it.name == t } } ?: Tab.Setup
        setContent { LokiTheme { LokiRoot(this, start) } }
    }
}

@Composable
fun LokiTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = if (android.os.Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun LokiRoot(activity: FragmentActivity, start: Tab = Tab.Setup) {
    var tab by rememberSaveable { mutableStateOf(start) }
    var page by rememberSaveable { mutableStateOf("") }
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { if (t == Tab.More && tab == Tab.More) page = ""; tab = t },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 10.sp, maxLines = 1) },
                    )
                }
            }
        }
    ) { pad ->
        val m = Modifier.padding(pad)
        when (tab) {
            Tab.Setup -> SetupScreen(m, openSettings = { page = "Settings"; tab = Tab.More }, openPage = { page = it; tab = Tab.More })
            Tab.Agenda -> AgendaScreen(m)
            Tab.Chat -> ChatScreen(m)
            Tab.Pins -> PinsScreen(m)
            Tab.Vault -> VaultScreen(m, activity)
            Tab.More -> MoreScreen(m, page) { page = it }
        }
    }
}
