package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path

data class PredicateVariable(val name: String, val declaredType: String)

data class PredicateSupport(
    val kind: String,
    val registered: Boolean,
    val status: String,
    val todo: String?,
)

data class Predicate(
    val programPoint: String,
    val groupSamples: Int = 0,
    val kind: String = "",
    val variables: List<PredicateVariable> = emptyList(),
    val condition: Condition? = null,
    val display: String = "",
    val justified: Boolean? = null,
    val worthPrinting: Boolean? = null,
    val todo: String? = null,
)

/** Small portable condition format. Unknown/missing values never silently become false. */
// TODO(next release): separate SMT reachability/redundancy queries, action-precondition
// checks, and distinguishing inputs for competing predicates. Always retain SAT/UNSAT/UNKNOWN.
data class Condition(
    val variable: String,
    val operator: String,
    val constant: Any? = null,
    val otherVariable: String? = null,
) {
    fun test(values: Map<String, Any?>): Boolean? {
        val a = values[variable] ?: return null
        val b = if (otherVariable == null) constant else values[otherVariable]
        if (b == null) return null
        if (operator == "between") {
            val bounds = b as? List<*> ?: return null
            if (bounds.size != 2) return null
            val lower = copy(operator = ">=", constant = bounds[0]).test(values = values)
            val upper = copy(operator = "<=", constant = bounds[1]).test(values = values)
            return when {
                lower == false || upper == false -> false
                lower == null || upper == null -> null
                else -> true
            }
        }
        if (operator == "in") return (b as? List<*>)?.any { valuesEqual(a, it) }
        if (a is Number && b is Number) {
            val comparison =
                a.toString()
                    .toBigDecimalOrNull()
                    ?.compareTo(b.toString().toBigDecimalOrNull() ?: return null) ?: return null
            return when (operator) {
                "<=" -> comparison <= 0
                ">=" -> comparison >= 0
                "<" -> comparison < 0
                ">" -> comparison > 0
                "==" -> comparison == 0
                "!=" -> comparison != 0
                else -> null
            }
        }
        if (!((a is Boolean && b is Boolean) || (a is String && b is String))) return null
        return when (operator) {
            "==" -> a == b
            "!=" -> a != b
            else -> null
        }
    }

    fun toLibslExpression(bindings: Map<String, String>): String {
        val left = bindings[variable] ?: error("No LibSL binding for $variable")
        if (operator == "between") {
            val bounds = constant as List<*>
            require(bounds.size == 2)
            return "(${copy(operator = ">=", constant = bounds[0]).toLibslExpression(bindings)} && ${copy(operator = "<=", constant = bounds[1]).toLibslExpression(bindings)})"
        }
        if (operator == "in") {
            val values = constant as List<*>
            require(values.isNotEmpty())
            return values.joinToString(" || ", "(", ")") {
                "(($left) == ${DaikonTrace.jsonText(it)})"
            }
        }
        require(operator in setOf("==", "!=", "<=", ">=", "<", ">"))
        val right =
            otherVariable?.let { bindings[it] ?: error("No LibSL binding for $it") }
                ?: DaikonTrace.jsonText(constant)
        return "(($left) $operator $right)"
    }
}

data class Assessment(
    val conditions: List<Condition>,
    val differences: Int,
    val matches: Int,
    val unknownDifferences: Int,
    val unknownMatches: Int,
)

fun evaluateConditions(conditions: List<Condition>, rows: List<Observation>): Assessment {
    var differences = 0
    var matches = 0
    var unknownDifferences = 0
    var unknownMatches = 0
    for (row in rows) {
        val values = conditions.map { it.test(row.values) }
        val result =
            when {
                false in values -> false
                null in values -> null
                else -> true
            }
        when {
            result == true && row.matches -> matches++
            result == true -> differences++
            result == null && row.matches -> unknownMatches++
            result == null -> unknownDifferences++
        }
    }
    return Assessment(conditions, differences, matches, unknownDifferences, unknownMatches)
}

/**
 * Only pre-state conditions from the difference cohort; try atoms and pairs within a small budget.
 */
// TODO: larger conjunctions, disjunctions between hypotheses, and output/state relations.
// The search budget is explicit; exporting all native predicates does not mean trying every
// composition.
fun generateCandidateConditions(
    predicates: List<Predicate>,
    method: String,
    inputs: Set<String>,
    maxCandidates: Int = 128,
): List<List<Condition>> {
    require(maxCandidates > 0)
    val atoms =
        predicates
            // Native confidence/printing flags are metadata, not a proof or our test oracle.
            .filter { it.programPoint == "$method.mismatches:::POINT" }
            .mapNotNull { it.condition }
            .filter {
                it.variable in inputs &&
                    (it.otherVariable == null || it.otherVariable in inputs) &&
                    it.variable != it.otherVariable
            }
            .distinctBy {
                listOf(
                    it.variable,
                    it.operator,
                    it.otherVariable,
                    inputKey(mapOf("constant" to it.constant)),
                )
            }
    return buildList {
        for (atom in atoms) if (size < maxCandidates) add(listOf(atom))
        for (i in atoms.indices) for (j in i + 1 until atoms.size) {
            if (size >= maxCandidates) return@buildList
            add(listOf(atoms[i], atoms[j]))
        }
    }
}

/** Reports are artifacts, not source files or patches. Counts cover the full evaluated dataset. */
fun writeAssessments(
    directory: Path,
    candidates: List<List<Condition>>,
    rows: List<Observation>,
    metadata: Map<String, Any> = emptyMap(),
) {
    val results =
        candidates
            .map { evaluateConditions(conditions = it, rows = rows) }
            .filter {
                val matches = rows.count { row -> row.matches }
                it.differences > 0 && (matches == 0 || it.matches < matches)
            }
            .sortedWith(
                compareBy<Assessment> { it.unknownDifferences + it.unknownMatches }
                    .thenBy { it.matches }
                    .thenByDescending { it.differences }
                    .thenBy { it.conditions.size }
            )
    val report =
        metadata +
            mapOf(
                "total" to rows.size,
                "differences" to rows.count { !it.matches },
                "candidateCount" to results.size,
                "assessments" to results,
            )
    Files.writeString(directory.resolve("evaluation.json"), DaikonTrace.jsonText(report))
    Files.writeString(
        directory.resolve("evaluation.txt"),
        buildString {
            appendLine("${rows.size} executions, ${rows.count { !it.matches }} differences")
            appendLine(
                "condition | differences covered | matches covered | unknown differences | unknown matches"
            )
            for (result in results) {
                val label =
                    result.conditions.joinToString(" && ") {
                        "${it.variable} ${it.operator} ${it.otherVariable ?: it.constant}"
                    }
                appendLine(
                    "$label | ${result.differences} | ${result.matches} | ${result.unknownDifferences} | ${result.unknownMatches}"
                )
            }
        },
    )
}
