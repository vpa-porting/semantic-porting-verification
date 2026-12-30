package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.inputKey

class CoverageTarget {
    fun choose(value: Int): Int = if (value < 0) -1 else 1
}

class OriginalArrayApi {
    companion object {
        @JvmField val EMPTY = byteArrayOf()

        @JvmStatic
        fun transform(data: ByteArray?, n: Int, offset: Int): ByteArray? {
            require(n >= 0)
            if (data != null && data.isNotEmpty()) data[0] = (data[0] + n + offset).toByte()
            return data
        }
    }
}

class GeneratedArrayApi {
    companion object {
        @JvmStatic
        fun transform(data: ByteArray?, n: Int, offset: Int) =
            OriginalArrayApi.transform(data = data, n = n, offset = offset)
    }
}

class DescriptorBackend : JvmMigrationBackend {
    override fun migrate(request: JvmMigrationRequest): JvmMigrationResult =
        error("Not used by discovery tests")

    override fun describe(sourceSpecification: Path) =
        listOf(
            JvmFunction(
                "java.util.Arrays",
                "copyOf",
                linkedMapOf("data" to "byte[]", "size" to "int"),
            ),
            JvmFunction(
                "java.util.Arrays",
                "copyOf",
                linkedMapOf("data" to "int[]", "size" to "int"),
            ),
        )
}

class JvmCoverageTest {
    @Test
    fun `infer modeled parameters and require disambiguation of overloads`() {
        val root = Files.createTempDirectory("proxy-discovery")
        val specification = root.resolve("source.lsl").also { Files.writeString(it, "fixture") }
        val config =
            JvmCorpusConfiguration(
                "fixture",
                root.toString(),
                "",
                "target.lsl",
                DescriptorBackend::class.java.name,
                "java.util.Arrays",
                "copyOf",
                emptyMap(),
                emptyList(),
                emptyList(),
            )
        val file = root.resolve("configuration.json")
        fun configure(configuration: JvmCorpusConfiguration) =
            Files.writeString(file, DaikonTrace.jsonText(configuration))
        val options =
            VerificationOptions(
                specification.toString(),
                root.resolve("output").toString(),
                adapterConfiguration = file.toString(),
                coverage = false,
                framework = "jazzer",
            )
        configure(config)
        assertFailsWith<IllegalArgumentException> {
            JvmCorpusAdapter(options = options).use {
                it.loadSpecifications(specification = specification)
            }
        }
        configure(config.copy(owner = "", method = "copyOf(byte[], int)"))
        JvmCorpusAdapter(options).use { adapter ->
            adapter.loadSpecifications(specification = specification)
            assertEquals("data", adapter.subject.bindings["data[..]"])
        }
    }

    @Test
    fun `derive observations and replay native values without exposing a JSON library`() {
        val directory = Files.createTempDirectory("jvm-observations")
        val specification =
            directory.resolve("source.lsl").also { Files.writeString(it, "fixture") }
        val reference = OriginalArrayApi::class.java.name + ".EMPTY"
        val inputs =
            listOf(
                mapOf("data[..]" to byteArrayOf(1), "n" to 2, "offset" to 0),
                mapOf("data[..]" to null, "n" to -1, "offset" to 0),
                mapOf("data[..]" to mapOf("\$field" to reference), "n" to 0, "offset" to 0),
            )
        val options =
            VerificationOptions(
                specification.toString(),
                directory.resolve("out").toString(),
                coverage = false,
                framework = "jazzer",
            )
        val adapter =
            object :
                JvmVerificationAdapter(
                    options = options,
                    id = "jvm.fixture",
                    call =
                        JvmCall(
                            OriginalArrayApi::class.java.name,
                            "transform",
                            listOf("data[..]", "n", "offset"),
                            listOf(
                                ByteArray::class.java,
                                Int::class.javaPrimitiveType!!,
                                Int::class.javaPrimitiveType!!,
                            ),
                            ByteArray::class.java,
                        ),
                ) {
                override fun migrate(specification: Path) =
                    JvmMethods(OriginalArrayApi::class.java, GeneratedArrayApi::class.java)
            }
        adapter.use {
            adapter.prepare(specification).use { program ->
                val rows = program.observe(inputs, directory)
                assertTrue(rows.all { it.matches })
                assertEquals(1, (inputs[0]["data[..]"] as ByteArray)[0].toInt())
                assertEquals(listOf<Byte>(1), rows[0].values["data[..]"])
                assertEquals(listOf<Byte>(3), rows[0].values["source_result[..]"])
                assertEquals(true, rows[0].values["source_aliases_input"])
                assertEquals(
                    "java.lang.IllegalArgumentException",
                    rows[1].values["source_exception"],
                )
                assertEquals(reference, rows[2].values["data_reference"])
                DaikonTrace(adapter.subject.id, adapter.subject.columns, rows).write(directory)
                assertEquals(
                    rows,
                    program.observe(adapter.replayInputs(DaikonTrace.read(directory)), directory),
                )
                val fuzzed =
                    program.test(
                        previous = emptyList(),
                        seed = 1927,
                        runs = 500,
                        directory = directory.resolve("fuzzed"),
                    )
                assertTrue(fuzzed.isNotEmpty())
                assertTrue(fuzzed.all { it.matches })
                assertTrue(fuzzed.any { it.values["data_is_null"] == false })
                assertTrue(fuzzed.any { it.values["data_reference"] == reference })
                assertTrue(fuzzed.any { it.values["source_exception"] == "" })
                assertTrue(
                    fuzzed.any {
                        it.values["source_exception"] == "java.lang.IllegalArgumentException"
                    }
                )
                val generated = adapter.replayInputs(rows = fuzzed)
                assertEquals(
                    expected = fuzzed,
                    actual =
                        program.observe(
                            inputs = generated,
                            directory = directory.resolve("replayed"),
                        ),
                )
                val fresh =
                    program.test(
                        previous = generated,
                        seed = 1928,
                        runs = 500,
                        directory = directory.resolve("fresh"),
                    )
                val used = generated.map(::inputKey).toSet()
                assertTrue(fresh.isNotEmpty())
                assertTrue(adapter.replayInputs(rows = fresh).none { inputKey(input = it) in used })
                val log = Files.readString(directory.resolve("fuzzed/jazzer.log"))
                assertTrue(
                    Regex("cov: (\\d+)").findAll(log).maxOf { it.groupValues[1].toInt() } > 1,
                    log,
                )
                assertTrue(
                    Files.readString(directory.resolve("fuzzed/jazzer-coverage.txt"))
                        .contains("JvmCoverageTest.kt")
                )
            }
        }
    }

    @Test
    fun `record real branch probes and reset between datasets`() {
        JvmCoverage("ru.vpa.porting.verification.jvm.CoverageTarget", "choose", "(I)I").use {
            coverage ->
            val type = coverage.loader.loadClass("ru.vpa.porting.verification.jvm.CoverageTarget")
            val target = type.getDeclaredConstructor().newInstance()
            val method = type.getMethod("choose", Int::class.javaPrimitiveType)
            val directory = Files.createTempDirectory("method-coverage")
            fun covered(): Int {
                coverage.write(directory)
                val result = DaikonTrace.readObject(directory.resolve("coverage.json"))
                assertEquals(2, (result["totalBranches"] as Number).toInt())
                return (result["coveredBranches"] as Number).toInt()
            }
            assertEquals(1, method.invoke(target, 0))
            assertEquals(1, covered())
            assertEquals(-1, method.invoke(target, -1))
            assertEquals(2, covered())
            coverage.reset()
            assertEquals(0, covered())
        }
    }
}
