package ru.vpa.porting.verification

import com.google.gson.JsonNull
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DaikonTraceTest {
    @Test fun `preserve values and split observations without feeding the label to Daikon`() {
        val json = DaikonTrace.json
        val values = mapOf("number" to json.toJsonTree(Long.MAX_VALUE),
            "flag" to json.toJsonTree(false), "data[..]" to json.toJsonTree(intArrayOf(-128, 0, 127)),
            "text" to json.toJsonTree("a\"\n\\b\ud800"), "unavailable" to JsonNull.INSTANCE)
        val rows = listOf(Observation(true, values), Observation(false, values + ("data[..]" to json.toJsonTree(intArrayOf()))))
        val directory = Files.createTempDirectory("daikon-trace")
        val files = DaikonTrace("foreign.function", mapOf("number" to "long", "flag" to "boolean",
            "data[..]" to "int[]", "text" to "java.lang.String", "unavailable" to "int"), rows).write(directory)
        val saved = Files.readAllLines(directory.resolve("observations.jsonl")).map { JsonParser.parseString(it) }
        assertEquals(rows.map { json.toJsonTree(it) }, saved)
        assertEquals(rows, DaikonTrace.read(directory))
        val differences = Files.readAllLines(directory.resolve("differences.jsonl"))
        assertEquals(listOf(json.toJsonTree(rows[1])), differences.map { JsonParser.parseString(it) })
        assertTrue(saved[0].asJsonObject.getAsJsonObject("values").get("unavailable").isJsonNull)
        assertEquals("a\"\n\\b\ud800", saved[0].asJsonObject.getAsJsonObject("values")["text"].asString)
        val matches = Files.readString(files[0])
        val mismatches = Files.readString(files[1])
        assertTrue(matches.contains("number\n9223372036854775807\n1"))
        assertTrue(matches.contains("flag\n0\n1"))
        assertTrue(matches.contains("data[..]\n[-128 0 127]\n1"))
        assertTrue(matches.contains("unavailable\nnonsensical\n2"))
        assertTrue(mismatches.contains("data[..]\n[]\n1"))
        assertTrue(!matches.contains("variable matches"))
    }

    @Test fun `reject missing fields and fractional integers rather than losing data`() {
        assertFailsWith<IllegalArgumentException> {
            DaikonTrace("example", mapOf("x" to "int"), listOf(Observation(true, emptyMap())))
        }
        assertFailsWith<ArithmeticException> {
            DaikonTrace("example", mapOf("x" to "int"), listOf(Observation(true,
                mapOf("x" to DaikonTrace.json.toJsonTree(1.5))))).write(Files.createTempDirectory("daikon-invalid"))
        }
    }
}
