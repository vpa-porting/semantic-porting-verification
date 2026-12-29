package ru.vpa.porting.verification

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpecificationRepairTest {
    private val json = DaikonTrace.json
    private val guard = listOf(Condition("limit", "<=", json.toJsonTree(-1)))
    private fun row(input: Any, result: Any) = Observation(false, mapOf(
        "data" to json.toJsonTree(input), "limit" to json.toJsonTree(-2),
        "source_result" to json.toJsonTree(result), "source_exception" to json.toJsonTree("")))

    @Test fun `use grammar locations and bindings while preserving the rest of the complete specification`() {
        val source = """
            libsl "1.0.0";
            library Example version "1";
            // Preserve Unicode offsets: 🧪 and braces {}.
            define action CUT(data: string, n: int32): string;
            type Example {}
            automaton Example: Example {
                fun choose(renamed: string, count: int32): string {
                    result = action CUT(renamed, count);
                }
                // Keep this method and its braces inside a string untouched.
                fun other(): string { result = "{}"; }
            }
        """.trimIndent()
        val repairs = specificationRepairs(source, "Example", "choose",
            mapOf("limit" to "count", "data" to "renamed"), guard, listOf(row("abc", ""), row("xyz", "")))
        val repair = repairs.first()
        assertEquals(listOf("CUT"), repair.actions)
        assertEquals("\"\"", repair.expression)
        assertTrue(repair.guard.contains("count"))
        assertTrue(repair.text.contains("result = action CUT(renamed, count);"))
        assertTrue(repair.text.contains("fun other(): string { result = \"{}\"; }"))
        assertTrue(repair.text.startsWith("libsl \"1.0.0\";"))
    }

    @Test fun `consider array literals and input expressions for non-scalar outputs`() {
        val source = """
            libsl "1.0.0"; library Example version "1";
            define action COPY(data: array<int8>): array<int8>;
            type Example {}
            automaton Example: Example {
                fun choose(items: array<int8>, count: int32): array<int8> {
                    result = action COPY(items);
                }
            }
        """.trimIndent()
        val repairs = specificationRepairs(source, "Example", "choose", mapOf("limit" to "count", "data" to "items"),
            guard, listOf(row(intArrayOf(1, 2), intArrayOf(1, 2))))
        assertTrue(repairs.any { it.expression == "[1, 2]" })
        assertTrue(repairs.any { it.expression == "items" })
        val varying = specificationRepairs(source, "Example", "choose", mapOf("limit" to "count", "data" to "items"),
            guard, listOf(row(intArrayOf(1, 2), intArrayOf(1, 2)), row(intArrayOf(3), intArrayOf(3))).map { row ->
                row.copy(values = row.values - "source_result" + ("source_result[..]" to row.values.getValue("source_result")))
            }, resultField = "source_result[..]")
        assertTrue(varying.any { it.expression == "items" })
        assertTrue(varying.none { it.expression.startsWith("[") })
    }
}
