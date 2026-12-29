package ru.vpa.porting.verification

import com.google.gson.JsonNull
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PredicateChecksTest {
    private val json = DaikonTrace.json
    private val negative = Condition("len", "<=", json.toJsonTree(-1))
    private val nonNull = Condition("input_is_null", "==", json.toJsonTree(false))

    @Test fun `count failures and false positives and preserve unknown values`() {
        fun row(matches: Boolean, len: Int, isNull: Boolean) = Observation(matches,
            mapOf("len" to json.toJsonTree(len), "input_is_null" to json.toJsonTree(isNull)))
        val rows = listOf(row(false, -2, false), row(true, -2, true), row(true, 0, false))
        assertEquals(Assessment(listOf(negative), 1, 1, 0, 0), assess(listOf(negative), rows))
        assertEquals(Assessment(listOf(negative, nonNull), 1, 0, 0, 0), assess(listOf(negative, nonNull), rows))
        assertNull(negative.test(mapOf("len" to JsonNull.INSTANCE)))
        val unknown = Observation(true, mapOf("len" to JsonNull.INSTANCE, "input_is_null" to json.toJsonTree(true)))
        assertEquals(1, assess(listOf(negative), listOf(unknown)).unknownMatches)
        assertEquals(0, assess(listOf(negative, nonNull), listOf(unknown)).unknownMatches)
    }

    @Test fun `ignore output properties and unsupported native predicates`() {
        val native = JsonParser.parseString("""[
          {"programPoint":"method.mismatches:::POINT","condition":{"variable":"len","operator":"<=","constant":-1}},
          {"programPoint":"method.mismatches:::POINT","condition":{"variable":"source_result","operator":"==","constant":0}},
          {"programPoint":"method.mismatches:::POINT","condition":null},
          {"programPoint":"method.matches:::POINT","condition":{"variable":"len","operator":">=","constant":0}}
        ]""").asJsonArray
        assertEquals(listOf(listOf(negative)), candidateConditions(native, "method", setOf("len")))
    }

    @Test fun `compare long values exactly without converting to double`() {
        val condition = Condition("x", "<=", json.toJsonTree(Long.MAX_VALUE - 1))
        assertEquals(false, condition.test(mapOf("x" to json.toJsonTree(Long.MAX_VALUE))))
        assertTrue(condition.test(mapOf("x" to json.toJsonTree(Long.MAX_VALUE - 1))) == true)
    }
}
