package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path
import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerificationSessionTest {
    @Test fun `nested object key order cannot turn a previous input into a held-out input`() {
        val a = mapOf("object" to JsonParser.parseString("""{"a":1,"b":{"x":2,"y":3}}"""))
        val b = mapOf("object" to JsonParser.parseString("""{"b":{"y":3,"x":2},"a":1}"""))
        assertEquals(inputKey(a), inputKey(b))
        assertFailsWith<IllegalStateException> { uniqueInputs(listOf(a), 42, 1, { b }) }
    }

    /** Models an external execution protocol; the core only receives JSON observations. */
    private class Adapter(private val differs: Boolean) : VerificationAdapter {
        var closed = false
        override val subject = VerificationSubject("external.example", "Example", "call",
            mapOf("x" to "int", "source_result" to "int", "target_result" to "int",
                "source_exception" to "java.lang.String", "target_exception" to "java.lang.String"),
            setOf("x"), mapOf("x" to "value"), mapOf("sourceLanguage" to "external"))
        private fun input(x: Int) = mapOf("x" to DaikonTrace.json.toJsonTree(x))
        override fun learningInputs() = listOf(input(1))
        override fun freshInputs(previous: List<InputCase>, seed: Long, count: Int) = listOf(input(2))
        override fun replayInputs(rows: List<Observation>) = rows.map { mapOf("x" to it.values.getValue("x")) }
        override fun prepare(specification: Path) = object : VerificationProgram {
            override fun observe(inputs: List<InputCase>, directory: Path) = inputs.map { values ->
                val x = values.getValue("x").asInt
                Observation(!differs, values + mapOf("source_result" to DaikonTrace.json.toJsonTree(x),
                    "target_result" to DaikonTrace.json.toJsonTree(if (differs) x + 1 else x),
                    "source_exception" to DaikonTrace.json.toJsonTree(""), "target_exception" to DaikonTrace.json.toJsonTree("")))
            }
        }
        override fun close() { closed = true }
    }

    @Test fun `ordinary differential mode accepts a language-neutral adapter without Daikon`() {
        val directory = Files.createTempDirectory("verification-session")
        val specification = directory.resolve("original.lsl").also { Files.writeString(it, "original") }
        val adapter = Adapter(false)
        val output = directory.resolve("result")
        VerificationSession(adapter, VerificationOptions(specification.toString(), output.toString(), mode = "differential")).run()
        assertEquals(2, DaikonTrace.read(output.resolve("differential")).size)
        assertEquals("", Files.readString(output.resolve("differential/differences.jsonl")))
        assertTrue(Files.exists(output.resolve("report.md")))
        assertFalse(Files.exists(output.resolve("learn/command.json")))
        assertTrue(adapter.closed)
        assertEquals("original", Files.readString(specification))
    }

    @Test fun `failed differential runs retain every difference and finalize the report`() {
        val directory = Files.createTempDirectory("verification-failure")
        val specification = directory.resolve("original.lsl").also { Files.writeString(it, "original") }
        val adapter = Adapter(true)
        val output = directory.resolve("result")
        assertFailsWith<IllegalStateException> {
            VerificationSession(adapter, VerificationOptions(specification.toString(), output.toString(), mode = "differential")).run()
        }
        assertEquals(2, Files.readAllLines(output.resolve("differential/differences.jsonl")).size)
        assertTrue(Files.readString(output.resolve("report.md")).contains("failure.json"))
        assertFalse(Files.exists(output.resolve("refinement/validated.lsl")))
        assertTrue(adapter.closed)
    }
}
