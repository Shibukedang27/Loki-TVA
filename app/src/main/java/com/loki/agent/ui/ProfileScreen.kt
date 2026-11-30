package com.loki.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.profile.BossProfile
import com.loki.agent.profile.Profiles
import com.loki.agent.ui.hud.*

/**
 * Boss profile: everything about the owner, typed by them, kept on this phone. Shown once on first run
 * (and once after the 1.7.3 upgrade); editable any time from CONFIG > Profile.
 */
@Composable
fun ProfileScreen(modifier: Modifier, firstRun: Boolean = false, done: () -> Unit = {}) {
    val ctx = LocalContext.current.applicationContext
    val start = remember { Profiles.load(ctx) }
    var name by remember { mutableStateOf(start.name) }
    var callMe by remember { mutableStateOf(start.callMe) }
    var emails by remember { mutableStateOf(start.emails.joinToString(", ")) }
    var phone by remember { mutableStateOf(start.phone) }
    var username by remember { mutableStateOf(start.username) }
    var selfChat by remember { mutableStateOf(start.selfChat) }
    var city by remember { mutableStateOf(start.city) }
    var tz by remember { mutableStateOf(start.timezone.ifBlank { java.util.TimeZone.getDefault().id }) }
    var lang by remember { mutableStateOf(start.language) }
    var work by remember { mutableStateOf(start.work) }
    var role by remember { mutableStateOf(start.role) }
    var goals by remember { mutableStateOf(start.goals) }
    var interests by remember { mutableStateOf(start.interests) }
    var nick by remember { mutableStateOf(start.nicknames) }
    var tone by remember { mutableStateOf(start.tone) }
    var prefs by remember { mutableStateOf(start.preferences) }
    var never by remember { mutableStateOf(start.never) }

    fun save() {
        Profiles.save(ctx, BossProfile(name.trim(), callMe.trim().ifBlank { "boss" },
            emails.split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }, phone.trim(), username.trim(), selfChat.trim(),
            city.trim(), tz.trim(), lang.trim(), work.trim(), role.trim(), goals.trim(), interests.trim(), nick.trim(), tone.trim(), prefs.trim(), never.trim()))
        done()
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HudHeader("config // boss profile", "PROFILE", if (firstRun) "first run" else "on this phone only")
        Text((if (firstRun) "Tell Loki about yourself. " else "") +
            "All of this stays on this phone. Loki uses it to talk to you, to message you, and to fill your name, email and phone into sign-up and login forms in Loki Browser. " +
            "Leave anything blank you don't want to share.", style = Hud.body.copy(color = Hud.Soft, fontSize = 14.sp))
        P("Your name", name) { name = it }
        P("What should Loki call you? (default: boss)", callMe) { callMe = it }
        P("Email(s), comma separated", emails, KeyboardType.Email) { emails = it }
        P("Phone (with country code)", phone, KeyboardType.Phone) { phone = it }
        P("Username you usually pick", username) { username = it }
        P("Your own chat's name in WhatsApp (for \"message me\")", selfChat) { selfChat = it }
        P("City", city) { city = it }
        P("Time zone", tz) { tz = it }
        P("Language", lang) { lang = it }
        P("Work or study (company, college)", work) { work = it }
        P("Role (student, developer, ...)", role) { role = it }
        P("Goals", goals, lines = 3) { goals = it }
        P("Interests", interests, lines = 3) { interests = it }
        P("Contacts' nicknames, one per line (mom = Amma)", nick, lines = 4) { nick = it }
        P("Writing tone you like (short, formal, friendly...)", tone) { tone = it }
        P("Other preferences", prefs, lines = 3) { prefs = it }
        P("Things Loki must never do, one per line", never, lines = 4) { never = it }
        HudButton(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("SAVE") }
        if (firstRun) HudTextButton(onClick = { Profiles.markSeen(ctx); done() }) { Text("SKIP FOR NOW") }
    }
}

@Composable
private fun P(label: String, value: String, type: KeyboardType = KeyboardType.Text, lines: Int = 1, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = lines == 1, minLines = lines,
        keyboardOptions = KeyboardOptions(keyboardType = type))
}
