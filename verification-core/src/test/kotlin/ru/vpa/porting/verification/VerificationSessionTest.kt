package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerificationSessionTest {
    @Test
    fun `nested object key order cannot turn a previous input into a held-out input`() {
        val a = mapOf("object" to mapOf("a" to 1, "b" to mapOf("x" to 2, "y" to 3)))
        val b = mapOf("object" to mapOf("b" to mapOf("y" to 3, "x" to 2), "a" to 1))
        assertEquals(inputKey(a), inputKey(b))
        assertTrue(inputKey(mapOf("x" to -0.0)) != inputKey(mapOf("x" to 0.0)))
        assertEquals(
            inputKey(mapOf("x" to longArrayOf(Long.MAX_VALUE))),
            inputKey(mapOf("x" to listOf(Long.MAX_VALUE))),
        )
    }

    /** Models an external execution protocol; the core only receives JSON observations. */
    private class Adapter(private val differs: Boolean) : VerificationAdapter {
        var closed = false
        override val subject =
            VerificationSubject(
                "external.example",
                "Example",
                "call",
                mapOf(
                    "x" to "int",
                    "source_result" to "int",
                    "target_result" to "int",
                    "source_exception" to "java.lang.String",
                    "target_exception" to "java.lang.String",
                ),
                setOf("x"),
                mapOf("x" to "value"),
                mapOf("sourceLanguage" to "external"),
            )

        private fun input(x: Int) = mapOf("x" to x)

        override fun replayInputs(rows: List<Observation>) = rows.map {
            mapOf("x" to it.values.getValue("x"))
        }

        override fun prepare(specification: Path) =
            object : VerificationProgram {
                override fun test(
                    previous: List<InputCase>,
                    seed: Long,
                    runs: Int,
                    directory: Path,
                ) =
                    observe(
                        inputs = listOf(input(x = 1), input(x = 2)).filter { it !in previous },
                        directory = directory,
                    )

                override fun observe(inputs: List<InputCase>, directory: Path) =
                    inputs.map { values ->
                        val x = (values.getValue("x") as Number).toInt()
                        Observation(
                            !differs,
                            values +
                                mapOf(
                                    "source_result" to x,
                                    "target_result" to if (differs) x + 1 else x,
                                    "source_exception" to "",
                                    "target_exception" to "",
                                ),
                        )
                    }
            }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `ordinary differential mode accepts a language-neutral adapter without Daikon`() {
        val directory = Files.createTempDirectory("verification-session")
        val specification =
            directory.resolve("original.lsl").also { Files.writeString(it, "original") }
        val adapter = Adapter(differs = false)
        val output = directory.resolve("result")
        VerificationSession(
                adapter = adapter,
                options =
                    VerificationOptions(
                        sourceSpecification = specification.toString(),
                        outputDirectory = output.toString(),
                        mode = "differential",
                    ),
            )
            .run()
        assertEquals(2, DaikonTrace.read(output.resolve("differential")).size)
        assertEquals("", Files.readString(output.resolve("differential/differences.jsonl")))
        assertTrue(Files.exists(output.resolve("report.md")))
        assertFalse(Files.exists(output.resolve("learn/command.json")))
        assertTrue(adapter.closed)
        assertEquals("original", Files.readString(specification))
    }

    @Test
    fun `failed differential runs retain every difference and finalize the report`() {
        val directory = Files.createTempDirectory("verification-failure")
        val specification =
            directory.resolve("original.lsl").also { Files.writeString(it, "original") }
        val adapter = Adapter(differs = true)
        val output = directory.resolve("result")
        val result =
            VerificationSession(
                    adapter = adapter,
                    options =
                        VerificationOptions(
                            sourceSpecification = specification.toString(),
                            outputDirectory = output.toString(),
                            mode = "differential",
                        ),
                )
                .run()
        assertEquals(VerificationStatus.DIFFERENCES_FOUND, result.status)
        assertEquals(2, Files.readAllLines(output.resolve("differential/differences.jsonl")).size)
        assertTrue(Files.readString(output.resolve("report.md")).contains("DIFFERENCES_FOUND"))
        assertFalse(Files.exists(output.resolve("failure.json")))
        assertFalse(Files.exists(output.resolve("refinement/validated.lsl")))
        assertTrue(adapter.closed)
    }

    @Test
    fun `inference without repair reports differences rather than a successful verification`() {
        val directory = Files.createTempDirectory("inference-status")
        val source = directory.resolve("original.lsl").also { Files.writeString(it, "fixture") }
        val saved = directory.resolve("saved")
        val adapter = Adapter(differs = true)
        val rows =
            adapter.prepare(source).use {
                it.observe(inputs = listOf(mapOf("x" to 1)), directory = directory)
            }
        DaikonTrace(
                method = adapter.subject.id,
                columns = adapter.subject.columns,
                observations = rows,
            )
            .write(directory = saved)
        Files.writeString(saved.resolve("predicates.json"), "[]")
        val output = directory.resolve("result")
        val result =
            VerificationSession(
                    adapter = adapter,
                    options =
                        VerificationOptions(
                            sourceSpecification = source.toString(),
                            outputDirectory = output.toString(),
                            replayDirectory = saved.toString(),
                            repair = false,
                        ),
                )
                .run()
        assertEquals(VerificationStatus.DIFFERENCES_FOUND, result.status)
        assertEquals(1, result.differencesBefore)
        assertEquals(null, result.differencesAfter)
        assertTrue(Files.readString(output.resolve("report.md")).contains("DIFFERENCES_FOUND"))
    }
}
