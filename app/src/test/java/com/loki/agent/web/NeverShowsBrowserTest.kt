package com.loki.agent.web

import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.loki.agent.agent.AndroidToolEnv
import com.loki.agent.brain.ChatCore
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LastTask
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.tools.BrowserAgent
import com.loki.agent.brain.tools.WaWeb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * His rule: the browser is never shown unless he asks ("open your browser") or taps Open browser.
 * Full chat tasks run here through the real Android pieces (AndroidToolEnv -> AndroidBrowserEnv ->
 * HiddenBrowser), with the page answered by a stub, and no activity may be started at all. When he's
 * needed (WhatsApp logged out) it's a notification whose tap opens the browser, not the browser itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NeverShowsBrowserTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val noModel: (List<ChatMsg>) -> LlmResult = { LlmResult.Ok("""{"action":"done","success":false,"answer":"stub"}""", "stub") }

    @Before fun setUp() {
        ChatCore.pending = null; LastTask.store = null; LastTask.clear()
        WaWeb.loginWait = 3_000; BrowserAgent.handoffWaitMs = 3_000
    }
    @After fun tearDown() { WaWeb.loginWait = 600_000; BrowserAgent.handoffWaitMs = 600_000 }

    /** Every notification seen while tasks ran (the login ping is cleared again once the task stops waiting). */
    private val seen = mutableListOf<android.app.Notification>()

    /** Runs [f] on a worker thread while the main looper runs, answering every page script with [answer]. */
    private fun <T> drive(answer: (String) -> String, f: () -> T): T {
        var out: Result<T>? = null
        val t = Thread { out = runCatching(f) }
        t.start()
        val answered = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val end = System.currentTimeMillis() + 120_000
        while (t.isAlive && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            HiddenBrowser.view()?.let { w ->
                val sw = shadowOf(w)
                val cb = sw.lastEvaluatedJavascriptCallback
                if (cb != null && answered.add(cb)) cb.onReceiveValue(answer(sw.lastEvaluatedJavascript ?: ""))
            }
            shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.forEach { n -> if (seen.none { it === n }) seen += n }
            Thread.sleep(5)
        }
        assertFalse("task still running", t.isAlive)
        return out!!.getOrThrow()
    }

    private fun page(js: String): String = when {
        js.endsWith("document.readyState") -> "\"complete\""
        js.contains("__wa.state()") -> "\"login\""          // WhatsApp Web logged out: he's needed
        js.contains("__lk.blocker()") -> "\"\""
        else -> "null"
    }

    @Test fun fullTasksNeverStartTheBrowserActivity() {
        val env = AndroidToolEnv(app)
        val said = listOf(
            "send hi to mithilesh on whatsapp",                                                          // WhatsApp Web task (logged out)
            "yeah mate can you send a message on whatsapp on your browser to mithilesh which greets him welcome to India",
            "don't open you just do it in background redo the task",                                     // redo
            "open youtube in your browser and search lofi songs",                                        // browser_task (agent loop)
            "open whatsapp",                                                                              // open_url
            "search lofi songs",                                                                          // web_search
        )
        val turns = said.map { m -> drive(::page) { ChatCore.respond(m, listOf(ChatMsg("user", m)), "sys", env, noModel) } }
        // nothing was put on his screen
        assertNull(shadowOf(app).nextStartedActivity)
        turns.forEach { assertFalse(it.reply, it.openBrowser) }
        // the work happened in the hidden browser, kept alive by the background service
        val tab = HiddenBrowser.current()
        assertNotNull(tab); assertNull(tab!!.borrowedBy)
        assertEquals(BrowserService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        // WhatsApp logged out -> a "Loki needs you" notification; ITS tap is what opens the browser
        val note = seen.firstOrNull { it.extras.getCharSequence("android.title")?.toString() == WaWeb.LOGIN_ASK }
        assertNotNull("login ping", note)
        assertEquals(BrowserActivity::class.java.name, shadowOf(note!!.contentIntent).savedIntent.component?.className)
        assertTrue(shadowOf(note.contentIntent).isActivityIntent)
        assertEquals(listOf("Take over", "I'm done", "Skip"), note.actions.map { it.title.toString() })
        assertTrue(shadowOf(note.actions[1].actionIntent).isBroadcastIntent)
        assertNull("the ping is cleared once the task stops waiting", Handoff.now.value)
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.none { it.extras.getCharSequence("android.title")?.toString() == WaWeb.LOGIN_ASK })
        assertTrue(turns[0].reply, turns[0].reply.contains("isn't logged in"))
        assertTrue(turns[2].reply, !turns[2].reply.contains("what do you need"))
    }

    /** He opens it himself: the same live WebView moves onto his screen, and back into hiding after. */
    @Test fun openingItByHandShowsTheSameHiddenPage() {
        val tab = HiddenBrowser.tab(app)!!
        val web = tab.web
        val c = Robolectric.buildActivity(BrowserActivity::class.java, Handoff.openIntent(app)).setup()
        assertSame(web, tab.web)
        assertSame(c.get(), tab.borrowedBy)
        assertTrue((web.parent as ViewGroup).context === c.get() || tab.borrowedBy != null)
        c.pause().stop().destroy()
        assertNull(tab.borrowedBy)
        assertSame(web, HiddenBrowser.view())
    }

    /** Source check: nothing but the explicit "open" paths builds an intent for the browser screen. */
    @Test fun onlyHisButtonsAndTheNotificationOpenTheBrowser() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/java") }.firstOrNull { it.isDirectory }
            ?: generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "src/main/java") }.first { it.isDirectory }
        val kt = root.walkTopDown().filter { it.extension == "kt" }.toList()
        val builders = kt.filter { it.readText().contains("BrowserActivity::class") }.map { it.name }
        assertEquals(listOf("HiddenBrowser.kt"), builders)
        val openers = kt.filter { it.readText().contains("Handoff.openIntent(") }.map { it.name }.toSet()
        assertEquals(setOf("ChatScreen.kt", "SetupScreen.kt", "ConfigScreen.kt"), openers)
        // ...and the "Loki needs you" notification's tap
        assertTrue(kt.first { it.name == "HiddenBrowser.kt" }.readText().contains("PendingIntent.getActivity(ctx, 41, openIntent(ctx)"))
        // no task code starts activities at all
        kt.filter { it.path.contains("/brain/") || it.name in setOf("LiveBrowser.kt", "AndroidToolEnv.kt", "FlowJobs.kt", "Messaging.kt") }.forEach {
            assertFalse(it.name, it.readText().contains("startActivity("))
        }
    }

    /** The notification's I'm done / Skip reach the waiting task; nothing answers when nobody is waiting. */
    @Test fun notificationButtonsAnswerTheWaitingTask() {
        HandoffReceiver().onReceive(app, android.content.Intent(Handoff.ACTION).putExtra("what", "skip"))
        assertNull(Handoff.takeReply())
        Handoff.ask(app, WaWeb.LOGIN_ASK, WaWeb.HOME)
        HandoffReceiver().onReceive(app, android.content.Intent(Handoff.ACTION).putExtra("what", "skip"))
        assertEquals("skip", AndroidBrowserEnv(app).userReply())
        Handoff.done(app)
        assertNull(Handoff.now.value)
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
