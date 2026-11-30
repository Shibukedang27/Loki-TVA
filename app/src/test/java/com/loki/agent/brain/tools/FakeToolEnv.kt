package com.loki.agent.brain.tools

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

/** In-memory ToolEnv that records what the tools did. */
class FakeToolEnv(override var now: LocalDateTime = LocalDateTime.of(2026, 11, 30, 9, 0)) : ToolEnv {
    val reminders = linkedMapOf<Long, Pair<LocalDateTime, String>>()
    var nextId = 118L
    var planned: Pair<List<String>, String> = listOf("p1", "p2") to "ok"
    val skipped = mutableListOf<String>()
    var postResult: Pair<String?, String> = null to "Desk lamp"
    var imageResult: Pair<File?, String> = null to "quota hit"
    val deleted = mutableListOf<String>()
    val opened = mutableListOf<String>()
    val calls = mutableListOf<String>()
    override var apps: com.loki.agent.apps.AppEnv? = null

    override fun addReminder(at: LocalDateTime, text: String): Long { calls += "add"; val id = nextId++; reminders[id] = at to text; return id }
    override fun removeReminder(id: Long): Boolean { calls += "remove"; return reminders.remove(id) != null }
    override fun reminders() = reminders.map { Triple(it.key, it.value.first, it.value.second) }
    override fun agenda(date: LocalDate) = "Agenda for $date"
    override fun jobs(days: Int) = "Jobs for $days days"
    override fun planPins(): Pair<List<String>, String> { calls += "plan"; return planned }
    override fun skipPins(ids: List<String>) { skipped += ids }
    override fun pinQueue() = "2 waiting"
    override fun postApprovedPin(): Pair<String?, String> { calls += "post"; return postResult }
    override fun makeImage(prompt: String): Pair<File?, String> { calls += "image"; return imageResult }
    override fun deleteImage(path: String): Boolean { deleted += path; return true }
    override fun openSite(url: String): Boolean { opened += url; return true }
    /** Packages "installed" on the fake phone. */
    var installed = mutableSetOf<String>()
    val appsOpened = mutableListOf<String>()
    val dialed = mutableListOf<String>()
    override var caps: Caps = Caps()
    override fun openApp(packages: List<String>, links: List<String>): Boolean {
        val p = packages.firstOrNull { it in installed } ?: return false
        appsOpened += p; return true
    }
    override fun dial(number: String): Boolean { dialed += number; return true }
    override var browser: BrowserEnv? = null
    override var mode: Mode = Mode.ASK
    override var ownerName: String = "Mithilesh"
    override var ownerNumber: String = ""
    var contactList: ContactLookup = ContactLookup(false, emptyList())
    override fun contacts() = contactList
    val sms = mutableListOf<Pair<String, String>>()
    override fun openSms(number: String, text: String): Boolean { sms += number to text; return true }
}
