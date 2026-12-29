package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions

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

class JvmCoverageTest {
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
