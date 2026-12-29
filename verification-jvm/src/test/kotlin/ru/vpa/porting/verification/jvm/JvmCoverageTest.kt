package ru.vpa.porting.verification.jvm

import ru.vpa.porting.verification.DaikonTrace

import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import java.nio.file.Files
import kotlin.test.assertEquals

class CoverageTarget {
    fun choose(value: Int): Int = if (value < 0) -1 else 1
}

class JvmCoverageTest {
    @Test fun `record real branch probes and reset between datasets`() {
        JvmCoverage("ru.vpa.porting.verification.jvm.CoverageTarget", "choose", "(I)I").use { coverage ->
            val type = coverage.loader.loadClass("ru.vpa.porting.verification.jvm.CoverageTarget")
            val target = type.getDeclaredConstructor().newInstance()
            val method = type.getMethod("choose", Int::class.javaPrimitiveType)
            val directory = Files.createTempDirectory("method-coverage")
            fun covered(): Int {
                coverage.write(directory)
                val result = JsonParser.parseString(Files.readString(directory.resolve("coverage.json"))).asJsonObject
                assertEquals(2, result["totalBranches"].asInt)
                return result["coveredBranches"].asInt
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
