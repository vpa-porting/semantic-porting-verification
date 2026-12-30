package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.inputKey

class OriginalStateApi {
    enum class Style {
        LOWER,
        UPPER,
    }

    companion object {
        @JvmStatic
        fun append(
            chars: CharArray?,
            code: Char,
            number: Byte,
            style: Style?,
            builder: StringBuilder?,
        ): StringBuilder {
            if (chars != null && chars.isNotEmpty()) chars[0] = code
            return builder!!.append(chars?.concatToString()).append(number).append(style?.name)
        }

        @JvmStatic
        fun write(input: Path, output: Path, options: Array<OpenOption>) {
            Files.write(output, Files.readAllBytes(input), *options)
            throw IllegalArgumentException("after writing")
        }
    }
}

class GeneratedStateApi {
    companion object {
        @JvmStatic
        fun append(
            chars: CharArray?,
            code: Char,
            number: Byte,
            style: OriginalStateApi.Style?,
            builder: StringBuilder?,
        ) =
            OriginalStateApi.append(
                chars = chars,
                code = code,
                number = number,
                style = style,
                builder = builder,
            )

        @JvmStatic
        fun write(input: Path, output: Path, options: Array<OpenOption>) =
            OriginalStateApi.write(input = input, output = output, options = options)
    }
}

class IncorrectFileApi {
    companion object {
        @JvmStatic
        fun write(input: Path, output: Path, options: Array<OpenOption>) {
            Files.write(output, byteArrayOf(99), *options)
            throw IllegalArgumentException("same exception, different state")
        }
    }
}

class JvmStateTest {
    private fun adapter(
        directory: Path,
        method: String,
        parameters: Map<String, Class<*>>,
        target: Class<*> = GeneratedStateApi::class.java,
    ): JvmVerificationAdapter {
        val specification =
            directory.resolve("source.lsl").also { Files.writeString(it, "fixture") }
        return object :
            JvmVerificationAdapter(
                options =
                    VerificationOptions(
                        sourceSpecification = specification.toString(),
                        outputDirectory = directory.toString(),
                        coverage = false,
                    ),
                id = "fixture.$method",
                call =
                    JvmCall(
                        owner = OriginalStateApi::class.java.name,
                        method = method,
                        argumentFields = parameters.keys.toList(),
                        parameterTypes = parameters.values.toList(),
                    ),
            ) {
            override fun migrate(specification: Path) =
                JvmMethods(source = OriginalStateApi::class.java, target = target)
        }
    }

    @Test
    fun `snapshot and replay chars enums and independent builders including argument mutations`() {
        val directory = Files.createTempDirectory("mutable-values")
        assertEquals(
            OriginalStateApi.Style::class.java,
            JvmCorpusConfiguration.resolveJvmType(OriginalStateApi.Style::class.java.canonicalName),
        )
        adapter(
                directory = directory,
                method = "append",
                parameters =
                    linkedMapOf(
                        "chars[..]" to CharArray::class.java,
                        "code" to Char::class.javaPrimitiveType!!,
                        "number" to Byte::class.javaPrimitiveType!!,
                        "style" to OriginalStateApi.Style::class.java,
                        "builder" to StringBuilder::class.java,
                    ),
            )
            .use { adapter ->
                adapter.prepare(specification = directory.resolve("source.lsl")).use { program ->
                    val input =
                        mapOf(
                            "chars[..]" to listOf("a", "\ud800"),
                            "code" to "Z",
                            "number" to -128,
                            "style" to "UPPER",
                            "builder" to "prefix",
                        )
                    val rows = program.observe(inputs = listOf(input), directory = directory)
                    assertTrue(rows.single().matches)
                    assertEquals("prefixZ\ud800-128UPPER", rows.single().values["source_result"])
                    assertEquals(
                        listOf("Z", "\ud800"),
                        rows.single().values["source_chars_after[..]"],
                    )
                    assertEquals(true, rows.single().values["source_builder_after_is_result"])
                    DaikonTrace(
                            method = adapter.subject.id,
                            columns = adapter.subject.columns,
                            observations = rows,
                        )
                        .write(directory = directory)
                    assertEquals(
                        rows,
                        program.observe(
                            inputs =
                                adapter.replayInputs(
                                    rows = DaikonTrace.read(directory = directory)
                                ),
                            directory = directory,
                        ),
                    )
                    val fuzzed =
                        program.test(
                            previous = emptyList(),
                            seed = 1927,
                            runs = 1000,
                            directory = directory.resolve("fuzzed"),
                        )
                    assertTrue(fuzzed.isNotEmpty() && fuzzed.all { it.matches })
                    assertTrue(fuzzed.any { it.values["style"] == "UPPER" })
                }
            }
    }

    @Test
    fun `compare void file effects after exceptions and reproduce files from saved observations`() {
        val directory = Files.createTempDirectory("file-values")
        val parameters =
            linkedMapOf(
                "input" to Path::class.java,
                "output" to Path::class.java,
                "options[..]" to Array<OpenOption>::class.java,
            )
        val input =
            mapOf(
                "input" to mapOf("exists" to true, "bytes" to listOf(1, 2)),
                "output" to mapOf("exists" to false, "bytes" to emptyList<Byte>()),
                "options[..]" to emptyList<String>(),
            )
        for (target in listOf(GeneratedStateApi::class.java, IncorrectFileApi::class.java)) {
            adapter(
                    directory = directory,
                    method = "write",
                    parameters = parameters,
                    target = target,
                )
                .use { adapter ->
                    adapter.prepare(specification = directory.resolve("source.lsl")).use { program
                        ->
                        val rows = program.observe(inputs = listOf(input), directory = directory)
                        assertEquals(target == GeneratedStateApi::class.java, rows.single().matches)
                        assertEquals(
                            "java.lang.IllegalArgumentException",
                            rows.single().values["source_exception"],
                        )
                        assertEquals(
                            rows.single().values["source_exception"],
                            rows.single().values["target_exception"],
                        )
                        assertEquals(
                            listOf<Byte>(1, 2),
                            rows.single().values["source_output_after_bytes[..]"],
                        )
                        assertEquals(false, rows.single().values["output_exists"])
                        if (target == GeneratedStateApi::class.java) {
                            val fuzzed =
                                program.test(
                                    previous = emptyList(),
                                    seed = 1927,
                                    runs = 1000,
                                    directory = directory.resolve("fuzzed"),
                                )
                            assertTrue(fuzzed.isNotEmpty() && fuzzed.all { it.matches })
                            val replayed = adapter.replayInputs(rows = fuzzed)
                            assertEquals(fuzzed.size, replayed.map(::inputKey).distinct().size)
                            assertEquals(
                                fuzzed,
                                program.observe(inputs = replayed, directory = directory),
                            )
                        }
                        DaikonTrace(
                                method = adapter.subject.id,
                                columns = adapter.subject.columns,
                                observations = rows,
                            )
                            .write(directory = directory)
                        assertEquals(
                            rows,
                            program.observe(
                                inputs =
                                    adapter.replayInputs(
                                        rows = DaikonTrace.read(directory = directory)
                                    ),
                                directory = directory,
                            ),
                        )
                    }
                }
        }
    }
}
