package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SpecificationRepairTest {
    @Test
    fun `skip derived predicates without LibSL bindings when a bound alternative exists`() {
        val directory = Files.createTempDirectory("bound-refinement")
        val source = directory.resolve("source.lsl")
        Files.writeString(
            source,
            """
            libsl "1.0.0"; library Example version "1";
            define action VALUE(n: int32): int32;
            type Example {}
            automaton Example: Example {
                fun choose(count: int32): int32 { result = action VALUE(count); }
            }
            """
                .trimIndent(),
        )
        val adapter =
            object : VerificationAdapter {
                override val subject =
                    VerificationSubject(
                        id = "fixture",
                        owner = "Example",
                        function = "choose",
                        columns = mapOf("limit" to "int", "derived" to "int"),
                        inputs = setOf("limit", "derived"),
                        bindings = mapOf("limit" to "count"),
                    )

                override fun replayInputs(rows: List<Observation>): List<InputCase> =
                    error("Not needed during candidate generation")

                override fun prepare(specification: Path): VerificationProgram =
                    error("Generation must not execute a candidate")
            }
        val rows =
            listOf(-2, -1, 0).map { value ->
                Observation(
                    matches = value == 0,
                    values =
                        mapOf(
                            "limit" to value,
                            "derived" to value,
                            "source_result" to 0,
                            "source_exception" to "",
                        ),
                )
            }
        val predicates =
            listOf("derived", "limit").map { name ->
                Predicate(
                    programPoint = "fixture.mismatches:::POINT",
                    condition = Condition(variable = name, operator = "<=", constant = -1),
                )
            }
        val execution =
            VerificationExecution(
                adapter = adapter,
                options =
                    VerificationOptions(
                        sourceSpecification = source.toString(),
                        outputDirectory = directory.resolve("result").toString(),
                    ),
            )
        val proposal =
            SpecificationRefinement(execution = execution)
                .generate(before = rows, predicates = predicates)
        assertEquals(expected = "limit", actual = proposal.conditions.single().variable)
        assertTrue(proposal.candidates.isNotEmpty())
        assertTrue(
            proposal.candidates.all { it.guard.contains("count") && !it.guard.contains("derived") }
        )
    }

    private val guard = listOf(Condition("limit", "<=", -1))

    private fun row(input: Any, result: Any) =
        Observation(
            false,
            mapOf(
                "data" to input,
                "limit" to -2,
                "source_result" to result,
                "source_exception" to "",
            ),
        )

    @Test
    fun `use grammar locations and bindings while preserving the rest of the complete specification`() {
        val source =
            """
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
            """
                .trimIndent()
        val repairs =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "renamed"),
                guard,
                listOf(row("abc", ""), row("xyz", "")),
            )
        val repair = repairs.first()
        assertEquals(listOf("CUT"), repair.actions)
        assertEquals("\"\"", repair.expression)
        assertTrue(repair.guard.contains("count"))
        assertTrue(repair.text.contains("result = action CUT(renamed, count);"))
        assertTrue(repair.text.contains("fun other(): string { result = \"{}\"; }"))
        assertTrue(repair.text.startsWith("libsl \"1.0.0\";"))
    }

    @Test
    fun `consider array literals and input expressions for non-scalar outputs`() {
        val source =
            """
            libsl "1.0.0"; library Example version "1";
            define action COPY(data: array<int8>): array<int8>;
            type Example {}
            automaton Example: Example {
                fun choose(items: array<int8>, count: int32): array<int8> {
                    result = action COPY(items);
                }
            }
            """
                .trimIndent()
        val repairs =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "items"),
                guard,
                listOf(row(intArrayOf(1, 2), intArrayOf(1, 2))),
            )
        assertTrue(repairs.any { it.expression == "[1, 2]" })
        assertTrue(repairs.any { it.expression == "items" })
        val varying =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "items"),
                guard,
                listOf(row(intArrayOf(1, 2), intArrayOf(1, 2)), row(intArrayOf(3), intArrayOf(3)))
                    .map { row ->
                        row.copy(
                            values =
                                row.values - "source_result" +
                                    ("source_result[..]" to row.values.getValue("source_result"))
                        )
                    },
                resultField = "source_result[..]",
            )
        assertTrue(varying.any { it.expression == "items" })
        assertTrue(varying.none { it.expression.startsWith("[") })
    }
}
