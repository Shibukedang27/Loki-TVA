package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.foundation.layout.Box
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.loki.agent.LokiApp
import com.loki.agent.agent.Agent
import com.loki.agent.vault.PasswordGenerator
import com.loki.agent.vault.VaultEntry
import kotlinx.coroutines.delay

private val clipHandler = Handler(Looper.getMainLooper())

/** Copies with the "sensitive" flag (hidden in the clipboard preview) and wipes it after 30 s. */
fun copySensitive(ctx: Context, label: String, value: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    val clip = ClipData.newPlainText("loki-vault", value)
    clip.description.extras = PersistableBundle().apply {
        if (Build.VERSION.SDK_INT >= 33) putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        else putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    cm.setPrimaryClip(clip)
    Toast.makeText(ctx, "$label copied, clears in 30 s", Toast.LENGTH_SHORT).show()
    clipHandler.removeCallbacksAndMessages(null)
    clipHandler.postDelayed({
        try {
            val d = cm.primaryClipDescription
            if (d == null || d.label == "loki-vault") cm.clearPrimaryClip()
        } catch (e: Exception) {
            cm.clearPrimaryClip()
        }
    }, 30_000L)
}

@Composable
fun VaultScreen(modifier: Modifier, activity: FragmentActivity) {
    val ctx = activity.applicationContext
    val repo = (activity.application as LokiApp).vault
    var version by remember { mutableIntStateOf(0) }
    var unlocked by remember { mutableStateOf(repo.isUnlocked) }
    var lastTouch by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var editing by remember { mutableStateOf<VaultEntry?>(null) }
    var passDialog by remember { mutableStateOf<String?>(null) } // "export" or "import"
    var pendingImport by remember { mutableStateOf<ByteArray?>(null) }
    var pendingExportUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var search by remember { mutableStateOf("") }
    var pickerOpen by remember { mutableStateOf(false) } // file picker pauses the app, don't lock then

    fun lock() { repo.lock(); unlocked = false; editing = null; passDialog = null }

    // no screenshots / recents preview while the vault tab is open
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            repo.lock()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!pickerOpen) lock() }
    LaunchedEffect(unlocked, lastTouch) {
        if (unlocked) {
            delay(Agent.settings(ctx).vaultAutoLockSeconds.coerceAtLeast(15) * 1000L)
            lock()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        pickerOpen = false
        if (uri != null) { pendingExportUri = uri; passDialog = "export" }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerOpen = false
        if (uri != null) {
            pendingImport = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            passDialog = "import"
        }
    }

    fun unlock() {
        try {
            repo.prepareKey()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Set a screen lock (PIN/fingerprint) on the phone first.", Toast.LENGTH_LONG).show()
            return
        }
        val authenticators = if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        else BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    repo.unlockAfterAuth()
                    unlocked = true
                    lastTouch = SystemClock.elapsedRealtime()
                    Agent.log(ctx).add("vault", "Vault unlocked")
                } catch (e: Exception) {
                    Toast.makeText(ctx, "Unlock failed: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                Toast.makeText(ctx, errString, Toast.LENGTH_SHORT).show()
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Loki vault")
                .setAllowedAuthenticators(authenticators)
                .build()
        )
    }

    Column(
        modifier.fillMaxSize().padding(12.dp).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    lastTouch = SystemClock.elapsedRealtime()
                }
            }
        }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { HudHeader("loki // vault", "Vault") }
            if (unlocked) HudTextButton(onClick = { lock() }) { Text("LOCK") }
        }
        if (!unlocked) {
            Text("Passwords are encrypted with a key kept in the phone's secure hardware. Unlock with fingerprint or screen lock.")
            HudButton(onClick = { unlock() }, modifier = Modifier.padding(top = 12.dp)) { Text("UNLOCK") }
            return@Column
        }
        if (version < 0) return@Column
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HudButton(onClick = { editing = VaultEntry(title = "") }) { Text("ADD") }
            HudOutlineButton(onClick = { pickerOpen = true; exportLauncher.launch("loki-vault-backup.lvb") }) { Text("EXPORT") }
            HudOutlineButton(onClick = { pickerOpen = true; importLauncher.launch(arrayOf("*/*")) }) { Text("IMPORT") }
        }
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
            label = { Text("Search") }, singleLine = true)
        val list = repo.entries.filter {
            search.isBlank() || it.title.contains(search, true) || it.username.contains(search, true) || it.url.contains(search, true)
        }
        if (list.isEmpty()) Text("No entries.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.id }) { e -> EntryCard(ctx, e) { editing = e } }
        }
    }

    editing?.let { e ->
        EditDialog(e, onDismiss = { editing = null }, onDelete = {
            com.loki.agent.web.LoginVault.set(e.id, "", "", "", false); repo.delete(e.id); Agent.log(ctx).add("vault", "Deleted entry ${e.title}"); editing = null; version++
        }) { updated ->
            repo.upsert(updated); Agent.log(ctx).add("vault", "Saved entry ${updated.title}"); editing = null; version++
        }
    }

    passDialog?.let { mode ->
        PassphraseDialog(mode, onDismiss = { passDialog = null; pendingImport = null; pendingExportUri = null }) { pass ->
            try {
                if (mode == "export") {
                    val bytes = repo.exportBackup(pass)
                    pendingExportUri?.let { uri -> ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
                    Agent.log(ctx).add("vault", "Exported encrypted backup")
                    Toast.makeText(ctx, "Backup saved. Keep the passphrase safe, it can't be recovered.", Toast.LENGTH_LONG).show()
                } else {
                    val n = repo.importBackup(pass, pendingImport ?: ByteArray(0))
                    Agent.log(ctx).add("vault", "Imported $n entries from backup")
                    Toast.makeText(ctx, "Imported $n entries", Toast.LENGTH_SHORT).show()
                }
            } catch (ex: Exception) {
                Toast.makeText(ctx, if (mode == "import") "Wrong passphrase or not a Loki backup" else (ex.message ?: "Export failed"), Toast.LENGTH_LONG).show()
            } finally {
                pass.fill(' ')
                passDialog = null; pendingImport = null; pendingExportUri = null; version++
            }
        }
    }
}

@Composable
private fun EntryCard(ctx: Context, e: VaultEntry, onEdit: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    HudCard(Modifier.fillMaxWidth().clickable { onEdit() }) {
        Column(Modifier.padding(12.dp)) {
            Text(e.title, style = MaterialTheme.typography.titleMedium)
            if (e.username.isNotBlank()) Text(e.username, style = MaterialTheme.typography.bodySmall)
            if (e.url.isNotBlank()) Text(e.url, style = MaterialTheme.typography.bodySmall)
            Text(if (show) e.password else "••••••••", fontFamily = FontFamily.Monospace)
            Row {
                HudTextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
                if (e.username.isNotBlank()) HudTextButton(onClick = { copySensitive(ctx, "Username", e.username) }) { Text("COPY USER") }
                HudTextButton(onClick = { copySensitive(ctx, "Password", e.password) }) { Text("COPY PASSWORD") }
            }
        }
    }
}

@Composable
private fun EditDialog(e: VaultEntry, onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (VaultEntry) -> Unit) {
    var title by remember { mutableStateOf(e.title) }
    var user by remember { mutableStateOf(e.username) }
    var pass by remember { mutableStateOf(e.password) }
    var url by remember { mutableStateOf(e.url) }
    var notes by remember { mutableStateOf(e.notes) }
    var fill by remember { mutableStateOf(com.loki.agent.web.LoginVault.allowed(e.id)) }
    var length by remember { mutableStateOf("20") }
    var symbols by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (e.title.isEmpty()) "New entry" else "Edit entry") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(user, { user = it }, label = { Text("Username / email") }, singleLine = true)
                OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(length, { length = it }, label = { Text("Len") }, singleLine = true,
                        modifier = Modifier.width(70.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Checkbox(symbols, { symbols = it }); Text("!@#")
                    HudTextButton(onClick = {
                        pass = PasswordGenerator.generate(length.toIntOrNull()?.coerceIn(8, 64) ?: 20, symbols = symbols)
                    }) { Text("Generate") }
                }
                OutlinedTextField(url, { url = it }, label = { Text("Website") }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") })
                val site = com.loki.agent.web.Domains.registrable(com.loki.agent.web.Domains.host(url))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(fill && site != null, { fill = it }, enabled = site != null)
                    Text(if (site != null) "Loki may fill this login on $site (https, exactly that site)" else "Add the website to let Loki fill this login",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            HudTextButton(enabled = title.isNotBlank(), onClick = {
                val saved = e.copy(title = title.trim(), username = user.trim(), password = pass, url = url.trim(), notes = notes)
                com.loki.agent.web.LoginVault.set(saved.id, saved.url, saved.username, saved.password, fill)
                onSave(saved)
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (e.title.isNotEmpty()) HudTextButton(onClick = onDelete) { Text("DELETE") }
                HudTextButton(onClick = onDismiss) { Text("CANCEL") }
            }
        }
    )
}

@Composable
private fun PassphraseDialog(mode: String, onDismiss: () -> Unit, onOk: (CharArray) -> Unit) {
    var p1 by remember { mutableStateOf("") }
    var p2 by remember { mutableStateOf("") }
    val export = mode == "export"
    val ok = if (export) p1.length >= 8 && p1 == p2 else p1.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (export) "Backup passphrase" else "Passphrase for this backup") },
        text = {
            Column {
                OutlinedTextField(p1, { p1 = it }, label = { Text("Passphrase (8+ chars)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                if (export) OutlinedTextField(p2, { p2 = it }, label = { Text("Repeat") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = { HudTextButton(enabled = ok, onClick = { onOk(p1.toCharArray()); p1 = ""; p2 = "" }) { Text("OK") } },
        dismissButton = { HudTextButton(onClick = onDismiss) { Text("CANCEL") } }
    )
}
