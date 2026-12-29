package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.inputKey
import ru.vpa.porting.verification.uniqueInputs

class CoverageTarget {
    fun choose(value: Int): Int = if (value < 0) -1 else 1
}

class OriginalArrayApi {
    companion object {
        @JvmField val EMPTY = byteArrayOf()

        @JvmStatic
        fun transform(data: ByteArray?, n: Int): ByteArray? {
            require(n >= 0)
            if (data != null && data.isNotEmpty()) data[0] = (data[0] + n).toByte()
            return data
        }
    }
}

class GeneratedArrayApi {
    companion object {
        @JvmStatic fun transform(data: ByteArray?, n: Int) = OriginalArrayApi.transform(data, n)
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
            )
        configure(config)
        assertFailsWith<IllegalArgumentException> { JvmCorpusAdapter(options) }
        configure(config.copy(owner = "", method = "copyOf(byte[], int)"))
        JvmCorpusAdapter(options).use { adapter ->
            assertEquals(108, adapter.learningInputs().size)
            assertEquals("data", adapter.subject.bindings["data[..]"])
        }
        configure(
            config.copy(
                owner = "",
                method = "copyOf(byte[], int)",
                inputs = mapOf("size" to listOf(1)),
            )
        )
        JvmCorpusAdapter(options).use { assertEquals(6, it.learningInputs().size) }
        configure(
            config.copy(
                owner = "",
                method = "copyOf(byte[], int)",
                inputs = mapOf("typo" to listOf(1)),
            )
        )
        assertFailsWith<IllegalArgumentException> { JvmCorpusAdapter(options) }
    }

    @Test
    fun `generate two disjoint integer validation datasets`() {
        val config =
            JvmCorpusConfiguration(
                "fixture",
                "",
                "",
                "",
                "",
                "java.lang.Math",
                "abs",
                mapOf("value" to "int"),
                mapOf("value" to ((-8..8).toList() + 64)),
                emptyList(),
                emptyList(),
            )
        val learning = config.learningInputs()
        val validation = uniqueInputs(learning, 42, 200, config::randomInput)
        val holdout = uniqueInputs(learning + validation, 43, 200, config::randomInput)
        assertEquals(200, validation.size)
        assertEquals(200, holdout.size)
        assertTrue(validation.toSet().intersect(holdout.toSet()).isEmpty())
    }

    @Test
    fun `generate varied reproducible inputs without corpus tuning`() {
        val config =
            JvmCorpusConfiguration(
                "fixture",
                "",
                "",
                "",
                "",
                "",
                "",
                linkedMapOf("text" to "java.lang.String", "data[..]" to "byte[]"),
                mapOf("text" to listOf(null, "", "ab", "😀"), "data[..]" to listOf(null)),
                emptyList(),
                emptyList(),
            )
        fun generate(): List<Map<String, Any?>> {
            val random = Random(1927)
            return List(512) { config.randomInput(random) }
        }
        val inputs = generate()
        assertEquals(inputs.map(::inputKey), generate().map(::inputKey))
        assertTrue(inputs.any { it["text"] == null })
        val strings = inputs.mapNotNull { it["text"] as? String }
        assertTrue(strings.any { it.isEmpty() })
        assertTrue(strings.any { it.isNotEmpty() && it.all { c -> c in "ab" } })
        assertTrue(strings.any { it.codePoints().anyMatch { c -> c > 127 } })
        assertTrue(
            strings.all {
                it.codePointCount(0, it.length) <= 2048 &&
                    it.codePoints().noneMatch { c -> c in 0xD800..0xDFFF }
            }
        )
        assertTrue(inputs.any { it["data[..]"] == null })
        val arrays = inputs.mapNotNull { it["data[..]"] as? ByteArray }
        assertTrue(arrays.any { it.isEmpty() })
        assertTrue(arrays.any { it.size in 1..16 })
        assertTrue(arrays.any { it.size >= 1024 })
        assertTrue(arrays.all { it.size <= 2048 })
    }

    @Test
    fun `derive observations and replay native values without exposing a JSON library`() {
        val directory = Files.createTempDirectory("jvm-observations")
        val specification =
            directory.resolve("source.lsl").also { Files.writeString(it, "fixture") }
        val reference = OriginalArrayApi::class.java.name + ".EMPTY"
        val inputs =
            listOf(
                mapOf("data[..]" to byteArrayOf(1), "n" to 2),
                mapOf("data[..]" to null, "n" to -1),
                mapOf("data[..]" to mapOf("\$field" to reference), "n" to 0),
            )
        val options =
            VerificationOptions(
                specification.toString(),
                directory.resolve("out").toString(),
                coverage = false,
            )
        val adapter =
            object :
                JvmVerificationAdapter(
                    options,
                    "jvm.fixture",
                    JvmCall(
                        OriginalArrayApi::class.java.name,
                        "transform",
                        listOf("data[..]", "n"),
                        listOf(ByteArray::class.java, Int::class.javaPrimitiveType!!),
                        ByteArray::class.java,
                    ),
                    inputs,
                    { inputs[0] },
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
