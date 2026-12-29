package ru.vpa.porting.verification

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import java.nio.file.Files
import java.nio.file.Path

/** Small portable condition format. Unknown/missing values never silently become false. */
data class Condition(val variable: String, val operator: String, val constant: JsonElement) {
    fun test(values: Map<String, JsonElement>): Boolean? {
        val value = values[variable] ?: return null
        if (!value.isJsonPrimitive || !constant.isJsonPrimitive) return null
        val a = value.asJsonPrimitive
        val b = constant.asJsonPrimitive
        if (a.isNumber && b.isNumber) {
            val comparison = a.asBigDecimal.compareTo(b.asBigDecimal)
            return when (operator) { "<=" -> comparison <= 0; ">=" -> comparison >= 0; "==" -> comparison == 0; else -> null }
        }
        if (operator != "==") return null
        return when {
            a.isBoolean && b.isBoolean -> a.asBoolean == b.asBoolean
            a.isString && b.isString -> a.asString == b.asString
            else -> null
        }
    }
}

data class Assessment(val conditions: List<Condition>, val differences: Int, val matches: Int,
                      val unknownDifferences: Int, val unknownMatches: Int)

fun assess(conditions: List<Condition>, rows: List<Observation>): Assessment {
    var differences = 0; var matches = 0; var unknownDifferences = 0; var unknownMatches = 0
    for (row in rows) {
        val values = conditions.map { it.test(row.values) }
        val result = when { false in values -> false; null in values -> null; else -> true }
        when {
            result == true && row.matches -> matches++
            result == true -> differences++
            result == null && row.matches -> unknownMatches++
            result == null -> unknownDifferences++
        }
    }
    return Assessment(conditions, differences, matches, unknownDifferences, unknownMatches)
}

/** Only pre-state conditions from the difference cohort; try atoms and pairs within a small budget. */
fun candidateConditions(predicates: JsonArray, method: String, inputs: Set<String>, maxCandidates: Int = 128): List<List<Condition>> {
    require(maxCandidates > 0)
    val atoms = predicates.map { it.asJsonObject }
        .filter { it["programPoint"].asString == "$method.mismatches:::POINT" }
        .mapNotNull { it["condition"]?.takeUnless { value -> value.isJsonNull } }
        .map { DaikonTrace.json.fromJson(it, Condition::class.java) }
        .filter { it.variable in inputs }.distinctBy { Triple(it.variable, it.operator, it.constant.toString()) }
    require(atoms.isNotEmpty()) { "No supported input predicates; generate a report with structured API conditions first" }
    return buildList {
        for (atom in atoms) if (size < maxCandidates) add(listOf(atom))
        for (i in atoms.indices) for (j in i + 1 until atoms.size) {
            if (size >= maxCandidates) return@buildList
            add(listOf(atoms[i], atoms[j]))
        }
    }
}

/** Reports are artifacts, not source files or patches. Counts cover the full evaluated dataset. */
fun writeAssessments(directory: Path, candidates: List<List<Condition>>, rows: List<Observation>,
                     metadata: Map<String, Any> = emptyMap()) {
    val results = candidates.map { assess(it, rows) }
    val report = metadata + mapOf("total" to rows.size, "differences" to rows.count { !it.matches },
        "candidateCount" to candidates.size, "assessments" to results)
    Files.writeString(directory.resolve("evaluation.json"), DaikonTrace.jsonText(report))
    Files.writeString(directory.resolve("evaluation.txt"), buildString {
        appendLine("${rows.size} executions, ${rows.count { !it.matches }} differences")
        appendLine("condition | differences covered | matches covered | unknown differences | unknown matches")
        for (result in results) {
            val label = result.conditions.joinToString(" && ") { "${it.variable} ${it.operator} ${it.constant}" }
            appendLine("$label | ${result.differences} | ${result.matches} | ${result.unknownDifferences} | ${result.unknownMatches}")
        }
    })
}
