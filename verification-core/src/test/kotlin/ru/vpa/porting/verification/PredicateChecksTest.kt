package ru.vpa.porting.verification

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PredicateChecksTest {
    private val negative = Condition("len", "<=", -1)
    private val nonNull = Condition("input_is_null", "==", false)

    @Test
    fun `review notes retain unbound hypotheses with observed coverage and model gaps`() {
        val subject =
            VerificationSubject(
                id = "method",
                owner = "Example",
                function = "call",
                columns = mapOf("len" to "int", "peer" to "int"),
                inputs = setOf("len", "peer"),
                bindings = emptyMap(),
            )
        val predicates =
            listOf(
                Predicate(
                    programPoint = "method.mismatches:::POINT",
                    condition = Condition(variable = "len", operator = ">=", constant = 1),
                ),
                Predicate(
                    programPoint = "method.mismatches:::POINT",
                    condition = Condition(variable = "peer", operator = ">", otherVariable = "len"),
                ),
                Predicate(
                    programPoint = "method.mismatches:::POINT",
                    display = "peer == len**2",
                    variables =
                        listOf(PredicateVariable("peer", "int"), PredicateVariable("len", "int")),
                    worthPrinting = true,
                    justified = true,
                    todo = "TODO: modeled relation",
                ),
                Predicate(
                    programPoint = "method.matches:::POINT",
                    condition = Condition(variable = "len", operator = "==", constant = 0),
                ),
            )
        val rows =
            listOf(1, 2, 0, null).map { value ->
                val matches = value == null || value == 0
                Observation(
                    matches = matches,
                    values =
                        mapOf(
                            "len" to value,
                            "peer" to value?.let { if (it == 0) 0 else it + 1 },
                            "source_exception" to if (matches) "" else "example.SourceFailure",
                            "target_exception" to if (matches) "" else "example.TargetFailure",
                        ),
                )
            }
        val notes =
            specificationNotes(subject = subject, predicates = predicates, rows = rows)
                .joinToString("\n")
        assertTrue(
            "Hypothesis: len >= 1; covers 2/2 differences, 0/2 matches; unknown on 1 inputs" in
                notes
        )
        assertTrue("Missing LibSL binding: len" in notes)
        assertTrue("Missing LibSL binding: peer, len" in notes)
        assertTrue("example.SourceFailure" in notes && "example.TargetFailure" in notes)
        assertTrue("Unconverted Daikon hypothesis: peer == len**2" in notes)
        assertTrue("not proven causes or accepted contracts" in notes)
        assertTrue("Hypothesis: len == 0" !in notes)
        assertTrue(
            specificationNotes(
                    subject = subject,
                    predicates = predicates,
                    rows = rows.filter { it.matches },
                )
                .isEmpty()
        )
    }

    @Test
    fun `integer ranges include their exact boundaries and missing values remain unknown`() {
        val condition = Condition(variable = "x", operator = "between", constant = listOf(0, 63))
        for (value in listOf(-1, 0, 1, 63, 64)) assertEquals(
            value in 0..63,
            condition.test(values = mapOf("x" to value)),
        )
        assertNull(condition.test(values = mapOf("x" to null)))
        assertEquals(
            "(((count) >= 0) && ((count) <= 63))",
            condition.toLibslExpression(bindings = mapOf("x" to "count")),
        )
        val candidates =
            generateCandidateConditions(
                predicates =
                    listOf(
                        Predicate(
                            programPoint = "method.mismatches:::POINT",
                            condition = Condition("x", "==", otherVariable = "x"),
                        )
                    ),
                method = "method",
                inputs = setOf("x"),
            )
        assertTrue(candidates.isEmpty())
    }

    @Test
    fun `retain low confidence native predicates as candidates for explicit validation`() {
        val candidates =
            generateCandidateConditions(
                predicates =
                    listOf(
                        Predicate(
                            programPoint = "method.mismatches:::POINT",
                            condition = negative,
                            justified = false,
                            worthPrinting = false,
                        )
                    ),
                method = "method",
                inputs = setOf("len"),
            )
        assertEquals(expected = listOf(listOf(negative)), actual = candidates)
        val assessment =
            evaluateConditions(
                conditions = candidates.single(),
                rows =
                    listOf(
                        Observation(matches = false, values = mapOf("len" to -1)),
                        Observation(matches = true, values = mapOf("len" to 0)),
                    ),
            )
        assertEquals(expected = 1, actual = assessment.differences)
        assertEquals(expected = 0, actual = assessment.matches)
    }

    @Test
    fun `count failures and false positives and preserve unknown values`() {
        fun row(matches: Boolean, len: Int, isNull: Boolean) =
            Observation(
                matches,
                mapOf("len" to len, "input_is_null" to isNull),
            )
        val rows = listOf(row(false, -2, false), row(true, -2, true), row(true, 0, false))
        assertEquals(
            Assessment(listOf(negative), 1, 1, 0, 0),
            evaluateConditions(listOf(negative), rows),
        )
        assertEquals(
            Assessment(listOf(negative, nonNull), 1, 0, 0, 0),
            evaluateConditions(listOf(negative, nonNull), rows),
        )
        assertNull(negative.test(mapOf("len" to null)))
        val unknown = Observation(true, mapOf("len" to null, "input_is_null" to true))
        assertEquals(1, evaluateConditions(listOf(negative), listOf(unknown)).unknownMatches)
        assertEquals(
            0,
            evaluateConditions(listOf(negative, nonNull), listOf(unknown)).unknownMatches,
        )
    }

    @Test
    fun `ignore output properties and unsupported native predicates`() {
        val native =
            listOf(
                Predicate("method.mismatches:::POINT", condition = negative),
                Predicate(
                    "method.mismatches:::POINT",
                    condition = Condition("source_result", "==", 0),
                ),
                Predicate("method.mismatches:::POINT", todo = "TODO: unsupported native type"),
                Predicate("method.matches:::POINT", condition = Condition("len", ">=", 0)),
            )
        assertEquals(
            listOf(listOf(negative)),
            generateCandidateConditions(native, "method", setOf("len")),
        )
    }

    @Test
    fun `compare long values exactly without converting to double`() {
        val condition = Condition("x", "<=", Long.MAX_VALUE - 1)
        assertEquals(false, condition.test(mapOf("x" to Long.MAX_VALUE)))
        assertTrue(condition.test(mapOf("x" to Long.MAX_VALUE - 1)) == true)
    }

    @Test
    fun `evaluate all scalar operators sets and relations with ordinary values`() {
        val input = mapOf("x" to 2, "y" to 3, "text" to "abc", "flag" to false)
        for (operator in listOf("<", "<=", "!=")) assertEquals(
            true,
            Condition("x", operator, otherVariable = "y").test(input),
        )
        for (operator in listOf(">", ">=", "==")) assertEquals(
            false,
            Condition("x", operator, otherVariable = "y").test(input),
        )
        assertEquals(true, Condition("text", "in", listOf("", "abc")).test(input))
        assertEquals(false, Condition("flag", "==", true).test(input))
        assertNull(Condition("x", "<=", otherVariable = "missing").test(input))
        assertTrue(
            Condition("text", "in", listOf("", "abc"))
                .toLibslExpression(mapOf("text" to "str"))
                .contains("||")
        )
        assertEquals(
            emptyList(),
            generateCandidateConditions(
                listOf(Predicate("method.mismatches:::POINT", todo = "TODO")),
                "method",
                setOf("x"),
            ),
        )
    }
}
