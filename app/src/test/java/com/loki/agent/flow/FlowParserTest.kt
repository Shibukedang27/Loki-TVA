package com.loki.agent.flow

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class FlowParserTest {
    private fun bad(json: String) {
        try { FlowParser.parseSteps(JSONArray(json)); fail("should reject $json") } catch (e: FlowFormatException) { }
    }

    @Test fun parsesAllStepKinds() {
        val steps = FlowParser.parseSteps(JSONArray("""[
          {"do":"open","url":"https://www.pinterest.com/pin-creation-tool/"},
          {"do":"wait","sel":["a","b"],"timeout":40},
          {"do":"click","text":"Publish","optional":true},
          {"do":"type","sel":"#t","text":"{{title}}"},
          {"do":"upload","sel":"input[type=file]"},
          {"do":"sleep","min":3,"max":6},
          {"do":"js","code":"return 1"}
        ]"""))
        assertEquals(listOf("open", "wait", "click", "type", "upload", "sleep", "js"), steps.map { it.op })
        assertEquals(listOf("a", "b"), steps[1].sels)
        assertEquals(40, steps[1].timeoutSec)
        assertTrue(steps[2].optional)
        assertEquals(listOf("#t"), steps[3].sels)
        assertEquals(3.0, steps[5].minSec, 0.0)
    }

    @Test fun rejectsBrokenSteps() {
        bad("[]")
        bad("""[{"do":"fly"}]""")
        bad("""[{"do":"open"}]""")
        bad("""[{"do":"type","text":"x"}]""")
        bad("""[{"do":"type","sel":"#a"}]""")
        bad("""[{"do":"click"}]""")
        bad("""[{"do":"js","code":""}]""")
        bad("""[{"do":"sleep","min":5,"max":1}]""")
        bad("""["open"]""")
    }

    @Test fun parsesJobFromBridge() {
        val job = FlowParser.parseJob("""{"id":"20261129-pin0","label":"Pin 1","steps":[{"do":"sleep"}],
            "vars":{"title":"Stand","image_b64":"AAA"}}""")
        assertEquals("20261129-pin0", job.id)
        assertEquals("Stand", job.vars["title"])
        try { FlowParser.parseJob("""{"steps":[{"do":"sleep"}]}"""); fail() } catch (e: FlowFormatException) { }
        try { FlowParser.parseJob("nope"); fail() } catch (e: FlowFormatException) { }
    }

    @Test fun realPinterestFlowFileParses() {
        // the flow shipped in mac/flows must always be valid
        val f = listOf(File("src/main/assets/flows/pinterest_pin.json"), File("app/src/main/assets/flows/pinterest_pin.json")).first { it.exists() }
        val o = org.json.JSONObject(f.readText())
        val steps = FlowParser.parseSteps(o.getJSONArray("steps"))
        assertEquals("open", steps.first().op)
        assertTrue(steps.any { it.op == "upload" })
        assertTrue(FlowParser.isAllowedUrl(steps.first().url, com.loki.agent.flow.FlowRunnerTest.HOSTS))
    }

    @Test fun fillVars() {
        assertEquals("Hi Ravi, x", FlowParser.fill("Hi {{name}}, {{missing}}x", mapOf("name" to "Ravi")))
    }

    @Test fun urlAllowList() {
        val hosts = listOf("pinterest.com")
        assertTrue(FlowParser.isAllowedUrl("https://www.pinterest.com/pin-creation-tool/", hosts))
        assertTrue(FlowParser.isAllowedUrl("https://pinterest.com", hosts))
        assertFalse(FlowParser.isAllowedUrl("http://www.pinterest.com/", hosts))
        assertFalse(FlowParser.isAllowedUrl("https://evilpinterest.com/", hosts))
        assertFalse(FlowParser.isAllowedUrl("https://pinterest.com.evil.io/", hosts))
        assertFalse(FlowParser.isAllowedUrl("javascript:alert(1)", hosts))
    }

    @Test fun jsResultDecoding() {
        assertEquals("y", FlowParser.decodeJsResult("\"y\""))
        assertEquals("a\"b\nc", FlowParser.decodeJsResult("\"a\\\"b\\nc\""))
        assertEquals("null", FlowParser.decodeJsResult("null"))
        assertEquals("false", FlowParser.decodeJsResult("false"))
        assertNull(FlowParser.decodeJsResult(null))
    }
}
