package com.loki.agent.pins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

class PinLogicTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val day = LocalDate.of(2026, 12, 1)
    private fun at(h: Int, m: Int = 0) = day.atTime(LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()

    // ---- CSV + links ----

    @Test fun csvWithQuotesAndHeaderInAnyOrder() {
        val csv = "\uFEFFLink,Title,Description,Tags\r\n" +
            "https://www.amazon.in/dp/B0TEST?ref=x,\"Desk lamp, LED\",\"Warm light, \"\"3 modes\"\"\",\"desk, study\"\n" +
            ",,no title here,\n" +
            "nolink,Plain idea,\"line one\nline two\",\n"
        var n = 0
        val (items, problems) = Csv.products(csv) { "id${n++}" }
        assertEquals(2, items.size)
        assertEquals("Desk lamp, LED", items[0].title)
        assertEquals("Warm light, \"3 modes\"", items[0].description)
        assertEquals("desk, study", items[0].tags)
        assertEquals("line one\nline two", items[1].description)
        assertTrue(problems.any { it.contains("no title") })
        assertTrue(problems.any { it.contains("http") })
    }

    @Test fun csvNeedsTitleColumn() {
        val (items, problems) = Csv.products("name2,url\nx,y\n") { "a" }
        assertTrue(items.isEmpty()); assertTrue(problems.single().contains("title"))
    }

    @Test fun amazonTag() {
        assertEquals("https://www.amazon.in/dp/B0X?ref=abc&tag=mytag-21", AmazonLink.withTag("https://www.amazon.in/dp/B0X?ref=abc&tag=old-21", "mytag-21"))
        assertEquals("https://amazon.com/dp/B0X?tag=t-20", AmazonLink.withTag("https://amazon.com/dp/B0X", "t-20"))
        assertEquals("https://amzn.to/3abc", AmazonLink.withTag("https://amzn.to/3abc", "t-21"))
        assertEquals("https://flipkart.com/x", AmazonLink.withTag("https://flipkart.com/x", "t-21"))
        assertEquals("https://www.amazon.in/dp/B0X", AmazonLink.withTag("https://www.amazon.in/dp/B0X", ""))
    }

    // ---- planner ----

    @Test fun timesAreInsideTheWindowAndSpacedOut() {
        repeat(50) { seed ->
            val t = PinPlanner.times(day, 3, zone, at(6), Random(seed))
            assertEquals(3, t.size)
            assertTrue(t.all { it in at(10) until at(20) })
            assertEquals(t.sorted(), t)
            assertTrue(t.zipWithNext().all { (a, b) -> b - a >= 45 * 60_000L })
        }
    }

    @Test fun noTimesInThePast() {
        val t = PinPlanner.times(day, 2, zone, at(15), Random(1))
        assertTrue(t.all { it > at(15) })
        assertTrue(PinPlanner.times(day, 2, zone, at(21), Random(1)).isEmpty())
    }

    @Test fun pickPrefersProductsNotPinnedLately() {
        val now = at(9)
        val ps = listOf(Product("a", "A", lastPinned = now - 3_600_000L), Product("b", "B"), Product("c", "C", lastPinned = now - 10 * 86_400_000L))
        val picks = PinPlanner.pick(ps, 2, now, rnd = Random(3))
        assertEquals(setOf("b", "c"), picks.map { it.id }.toSet())
        assertEquals(3, PinPlanner.pick(ps, 5, now).size)
    }

    private fun pin(id: String, st: PinStatus, t: Long, posted: Long = 0) = PinItem(id, "p", "T", "D", "", "", "/x.jpg", t, st, postedAt = posted)

    @Test fun capAndDuePins() {
        val q = listOf(pin("1", PinStatus.POSTED, at(10), at(10, 5)), pin("2", PinStatus.APPROVED, at(12)), pin("3", PinStatus.REVIEW, at(11)))
        assertEquals("2", PinPlanner.due(q, at(12, 1), zone, cap = 2)?.id)
        assertNull("not time yet", PinPlanner.due(q, at(11, 30), zone, cap = 2))
        assertNull("cap reached", PinPlanner.due(q, at(13), zone, cap = 1))
        assertNull("review pins never post", PinPlanner.due(listOf(q[2]), at(13), zone, cap = 2))
        assertNull("one at a time", PinPlanner.due(q + pin("4", PinStatus.POSTING, at(11)), at(13), zone, cap = 5))
        assertEquals(0, PinPlanner.toPlan(q, day, zone, cap = 2))
        assertEquals(1, PinPlanner.toPlan(q + pin("5", PinStatus.SKIPPED, at(14)), day, zone, cap = 4))
    }

    // ---- text ----

    @Test fun imagePromptAsksForNoText() {
        val p = Product("a", "Bamboo desk organiser", "Keeps pens and notes tidy")
        val prompt = PinText.imagePrompt(p, "cozy")
        assertTrue(prompt.contains("Bamboo desk organiser"))
        assertTrue(prompt.contains("Keeps pens and notes tidy"))
        assertTrue(prompt.contains(PinText.STYLES.getValue("cozy")))
        assertTrue(prompt.contains("No text"))
        assertTrue(prompt.contains("2:3"))
        val bg = PinText.imagePrompt(p, "unknown-style", background = true)
        assertTrue(bg.contains("empty styled background"))
        assertTrue(bg.contains(PinText.STYLES.getValue("clean")))
    }

    @Test fun writerPromptHasProduct() {
        val m = PinText.writerMessages(Product("a", "Lamp", "Warm", tags = "desk"), hasLink = true)
        assertEquals("system", m[0].role)
        assertTrue(m[0].content.contains("JSON"))
        assertTrue(m[1].content.contains("Lamp") && m[1].content.contains("product page"))
    }

    @Test fun parsesModelJsonEvenWithChatter() {
        val raw = "Sure! Here it is:\n```json\n{\"title\": \"Tidy desk in 5 minutes \uD83D\uDE00\", \"description\": \"A bamboo organiser that keeps pens, notes and your phone in one place.\", \"hashtags\": [\"#desk setup\", \"study\", \"Study\", \"x\"]}\n```"
        val c = PinText.parseWriter(raw)!!
        assertEquals("Tidy desk in 5 minutes", c.title)
        assertEquals(listOf("#DeskSetup", "#Study"), c.hashtags)
        assertNull(PinText.parseWriter("no json here"))
        assertNull(PinText.parseWriter("{\"title\":\"\",\"description\":\"\"}"))
    }

    @Test fun descriptionKeepsDisclosureUnder500() {
        val disc = "As an Amazon Associate I earn from qualifying purchases."
        val copy = PinCopy("T", "word ".repeat(200).trim(), (1..6).map { "#Tag$it" })
        val d = PinText.description(copy, disc, affiliate = true)
        assertTrue(d.length <= 500)
        assertTrue(d.endsWith(disc))
        assertFalse(d.contains("#Tag"))   // hashtags go first when space runs out
        val short = PinText.description(PinCopy("T", "Nice lamp.", listOf("#Lamp")), disc, affiliate = false)
        assertEquals("Nice lamp.\n\n#Lamp", short)
    }

    @Test fun fallbackCopy() {
        val c = PinText.fallback(Product("a", "Study lamp", tags = "desk, study room"))
        assertEquals("Study lamp", c.title)
        assertTrue(c.hashtags.contains("#Desk") && c.hashtags.contains("#StudyRoom"))
    }

    // ---- overlay layout ----

    private val measure = { s: String, size: Float -> s.length * size * 0.55f }

    @Test fun shortTitleUsesBigTextAtTheBottom() {
        val l = PinLayout.title("Desk lamp", "", measure)
        assertEquals(PinLayout.MAX_SIZE, l.size)
        assertEquals(listOf("Desk lamp"), l.lines)
        assertEquals(PinLayout.H - PinLayout.MARGIN, l.band.bottom)
        assertNull(l.brandBaseline)
    }

    @Test fun longTitleShrinksAndWraps() {
        val title = "The simple bamboo desk organiser that finally fixed my messy study table for good"
        val l = PinLayout.title(title, "Mithilesh Finds", measure)
        assertTrue(l.size < PinLayout.MAX_SIZE && l.size >= PinLayout.MIN_SIZE)
        assertTrue(l.lines.size <= PinLayout.MAX_LINES)
        val maxW = PinLayout.W - 2 * PinLayout.MARGIN - 40f
        assertTrue(l.lines.all { measure(it, l.size) <= maxW })
        assertEquals(title, l.lines.joinToString(" "))
        assertTrue(l.baselines.zipWithNext().all { (a, b) -> b > a })
        assertTrue(l.baselines.all { it > l.band.top && it < l.band.bottom })
        assertTrue(l.brandBaseline!! > l.baselines.last() && l.brandBaseline!! < l.band.bottom)
    }

    @Test fun hugeTitleGetsCutWithDots() {
        val l = PinLayout.title("word ".repeat(80), "", measure)
        assertEquals(PinLayout.MAX_LINES, l.lines.size)
        assertEquals(PinLayout.MIN_SIZE, l.size)
        assertTrue(l.lines.last().endsWith("..."))
    }

    @Test fun longWordIsBroken() {
        val lines = PinLayout.wrap("Supercalifragilisticexpialidocious", 300f, 50f, measure)
        assertTrue(lines.size > 1)
        assertTrue(lines.all { measure(it, 50f) <= 300f })
        assertEquals("Supercalifragilisticexpialidocious", lines.joinToString(""))
    }

    @Test fun cropAndFit() {
        val wide = PinLayout.coverCrop(2000, 1000, 1000, 1500)
        assertEquals(1000f / 1500f, wide.width / wide.height, 0.001f)
        assertEquals(1000f, wide.height); assertEquals((2000 - wide.width) / 2, wide.left, 0.01f)
        val tall = PinLayout.coverCrop(1000, 3000, 1000, 1500)
        assertEquals(1000f, tall.width); assertEquals(1500f, tall.height)
        val area = Box(100f, 100f, 900f, 900f)
        val fit = PinLayout.fitInside(1600, 800, area)
        assertEquals(800f, fit.width); assertEquals(400f, fit.height); assertEquals(300f, fit.top)
        val band = PinLayout.title("Lamp", "", measure).band
        assertTrue(PinLayout.photoArea(band).bottom < band.top)
    }
}
