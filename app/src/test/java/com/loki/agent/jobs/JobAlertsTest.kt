package com.loki.agent.jobs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class JobAlertsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDate.of(2026, 12, 1).atTime(15, 0).atZone(zone).toInstant().toEpochMilli()
    private fun gmail(title: String, text: String) = JobNotif(JobAlerts.GMAIL, "", title, text)

    @Test fun gmailKeywords() {
        assertEquals(JobKind.INTERVIEW, JobAlerts.classify(gmail("Priya (Acme HR)", "Interview invitation for SDE intern"), now)!!.kind)
        assertEquals(JobKind.OFFER, JobAlerts.classify(gmail("Acme", "Your offer letter from Acme"), now)!!.kind)
        assertEquals(JobKind.ASSIGNMENT, JobAlerts.classify(gmail("Acme", "Complete your HackerRank coding test"), now)!!.kind)
        assertEquals(JobKind.SHORTLIST, JobAlerts.classify(gmail("Acme", "You have been shortlisted"), now)!!.kind)
        assertEquals(JobKind.APPLICATION, JobAlerts.classify(gmail("Acme", "Thank you for applying to Acme"), now)!!.kind)
    }

    @Test fun rejectionWinsOverInterviewWord() {
        val a = JobAlerts.classify(gmail("Acme", "Unfortunately we will not move ahead after your interview"), now)!!
        assertEquals(JobKind.REJECTION, a.kind)
        assertFalse(JobAlerts.instant(a, everyJobNotif = false))
    }

    @Test fun ordinaryMailIsIgnored() {
        assertNull(JobAlerts.classify(gmail("Mom", "Dinner at 8?"), now))
        assertNull(JobAlerts.classify(gmail("Swiggy", "Your order is on the way"), now))
    }

    @Test fun mailFromAJobBoardIsKept() {
        val a = JobAlerts.classify(gmail("Internshala", "New internships matching your profile"), now)!!
        assertEquals("Gmail (Internshala)", a.source)
        assertEquals(JobKind.UPDATE, a.kind)
        assertFalse(JobAlerts.instant(a, false))
    }

    @Test fun jobAppsAreAlwaysLogged() {
        val li = JobAlerts.classify(JobNotif("com.linkedin.android", "", "LinkedIn", "5 new jobs for Android developer"), now)!!
        assertEquals("LinkedIn", li.source); assertEquals(JobKind.UPDATE, li.kind)
        val nk = JobAlerts.classify(JobNotif("naukriApp.appModules.login", "", "Naukri", "Recruiter viewed your application"), now)!!
        assertEquals(JobKind.APPLICATION, nk.kind)
        val unstop = JobAlerts.classify(JobNotif("com.some.newpkg", "Unstop", "Unstop", "You are shortlisted for round 2"), now)!!
        assertEquals("Unstop", unstop.source); assertEquals(JobKind.SHORTLIST, unstop.kind)
        assertTrue(JobAlerts.instant(unstop, false))
        assertNull(JobAlerts.classify(JobNotif("com.whatsapp", "WhatsApp", "Ravi", "interview tomorrow?"), now))
    }

    @Test fun otpsAreNeverPickedUp() {
        assertNull(JobAlerts.classify(JobNotif("com.linkedin.android", "", "LinkedIn", "Your verification code is 482913"), now))
    }

    @Test fun extraKeywords() {
        val extra = JobAlerts.parseExtra("hackathon, , ab")
        assertEquals(listOf("hackathon"), extra)
        assertEquals(JobKind.UPDATE, JobAlerts.classify(gmail("Devfolio", "Hackathon results are out"), now, extra)!!.kind)
    }

    @Test fun sameNotificationSameKey() {
        val a = JobAlerts.classify(gmail("Acme", "Interview on Monday"), now)!!
        val b = JobAlerts.classify(gmail("Acme", "Interview on Monday"), now + 1000)!!
        assertEquals(a.key, b.key)
    }

    @Test fun smsLineIsShortAndPlain() {
        val a = JobAlerts.classify(gmail("Acme HR", "Interview " + "x".repeat(400)), now)!!
        val line = JobAlerts.smsLine(a)
        assertTrue(line.startsWith("Loki: Interview - Gmail: Acme HR: Interview"))
        assertTrue(line.length <= 300)
    }

    @Test fun summaryAndAppsReply() {
        val list = listOf(
            JobAlerts.classify(gmail("Acme", "Interview on Monday"), now)!!,
            JobAlerts.classify(gmail("Beta", "Thank you for applying"), now)!!,
            JobAlerts.classify(JobNotif("com.linkedin.android", "", "LinkedIn", "New jobs"), now)!!,
            JobAlerts.classify(gmail("Old", "Interview last week"), now - 9 * 86_400_000L)!!,
        )
        val s = JobAlerts.summary(list, LocalDate.of(2026, 12, 1), zone, pinsPosted = 2, pinsWaiting = 1)
        assertTrue(s, s.startsWith("Loki 8pm: 2 job updates today."))
        assertTrue(s, s.contains("Interview: Acme (Gmail)") && s.contains("Application: Beta (Gmail)"))
        assertTrue(s, s.contains("Pins posted: 2.") && s.contains("1 pin(s) waiting"))
        assertFalse(s.contains("  "))
        assertEquals("Loki 8pm: no job updates today. Pins posted: 0.", JobAlerts.summary(emptyList(), LocalDate.of(2026, 12, 1), zone, 0, 0))
        val r = JobAlerts.appsReply(list, now)
        assertTrue(r, r.startsWith("Last 7 days: 1 interview, 1 application. Latest:"))
        assertEquals("No job updates in the last 7 days.", JobAlerts.appsReply(emptyList(), now))
    }
}
