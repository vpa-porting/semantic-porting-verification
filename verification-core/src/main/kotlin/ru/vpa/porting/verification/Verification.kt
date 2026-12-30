package ru.vpa.porting.verification

import java.lang.reflect.Array as JavaArray
import java.nio.file.Path

/** Ordinary values: null, numbers, booleans, strings, arrays, lists and string-keyed maps. */
typealias InputCase = Map<String, Any?>

/**
 * Freeze mutable values before calling a function. Unknown objects require an explicit projection.
 */
fun snapshotValue(value: Any?): Any? =
    when (value) {
        null,
        is String,
        is Number,
        is Boolean -> value
        is Char -> value.toString()
        is Map<*, *> ->
            value.entries
                .associate { (key, item) ->
                    require(key is String) { "Observation map keys must be strings" }
                    key to snapshotValue(item)
                }
                .toSortedMap()
        is Iterable<*> -> value.map(::snapshotValue)
        else -> {
            require(value.javaClass.isArray) {
                "Provide an observation projection for ${value.javaClass.name}"
            }
            (0 until JavaArray.getLength(value)).map { snapshotValue(JavaArray.get(value, it)) }
        }
    }

/** Stable identity also works after a JSON replay and ignores map insertion order. */
fun inputKey(input: InputCase): String = encodeValueKey(snapshotValue(input))

private fun encodeValueKey(value: Any?): String =
    when (value) {
        null -> "null"
        is String -> "s${value.length}:$value"
        is Number -> value.toString().let { "n${it.length}:$it" }
        is Boolean -> if (value) "true" else "false"
        is List<*> -> value.joinToString(",", "[", "]") { encodeValueKey(it) }
        is Map<*, *> ->
            value.entries.joinToString(",", "{", "}") {
                encodeValueKey(it.key) + encodeValueKey(it.value)
            }
        else -> error("Value was not projected: ${value.javaClass.name}")
    }

/** Structural value equality, with no JSON serialization. */
fun valuesEqual(a: Any?, b: Any?): Boolean {
    fun equal(x: Any?, y: Any?): Boolean =
        when {
            x is Number && y is Number -> x.toString() == y.toString()
            x is List<*> && y is List<*> ->
                x.size == y.size && x.indices.all { equal(x[it], y[it]) }
            x is Map<*, *> && y is Map<*, *> ->
                x.keys == y.keys && x.keys.all { equal(x[it], y[it]) }
            else -> x == y
        }
    return equal(snapshotValue(a), snapshotValue(b))
}

data class VerificationOptions(
    val sourceSpecification: String,
    val outputDirectory: String,
    val mode: String = "infer",
    val adapterClass: String = "",
    val adapterConfiguration: String? = null,
    val daikonJar: String? = null,
    val replayDirectory: String? = null,
    val suppliedSpecification: String? = null,
    val candidateSpecification: String? = null,
    val seed: Long = 1927,
    val cases: Int = 10_000,
    val repair: Boolean = true,
    val coverage: Boolean = true,
    val framework: String = "direct",
    val testMethod: String = "differential",
)

enum class VerificationStatus {
    PASSED,
    DIFFERENCES_FOUND,
    ERROR,
}

enum class RefinementStatus {
    DISABLED,
    SUPPLIED,
    UNCHANGED,
    NO_SEPARATOR,
    NO_LEGAL_CANDIDATE,
    CANDIDATE_COMPILE_ERROR,
    CANDIDATE_PREPARATION_ERROR,
    CANDIDATE_REJECTED,
    VALIDATION_FAILED,
    VALIDATED,
    INCOMPLETE,
}

class VerificationCompilationException(message: String) : IllegalStateException(message)

/** Completion of analysis is separate from agreement of the tested programs. */
data class VerificationResult(
    val status: VerificationStatus,
    val differencesBefore: Int,
    val differencesAfter: Int?,
    val refinement: RefinementStatus,
)

data class VerificationSubject(
    val id: String,
    val owner: String,
    val function: String,
    val columns: Map<String, String>,
    val inputs: Set<String>,
    val bindings: Map<String, String>,
    val metadata: Map<String, String> = emptyMap(),
    val resultField: String = "source_result",
    val exceptionField: String = "source_exception",
    val targetResultField: String = "target_result",
    val targetExceptionField: String = "target_exception",
    val parameterNames: List<String> = emptyList(),
    /** Exact exception type -> available zero-argument terminal actions, supplied by the models. */
    val exceptionActions: Map<String, List<String>> = emptyMap(),
)

/** Implement this boundary for another compiler, language, platform or test framework. */
interface VerificationAdapter : AutoCloseable {
    val subject: VerificationSubject

    fun loadSpecifications(specification: Path) {}

    fun replayInputs(rows: List<Observation>): List<InputCase>

    fun prepare(specification: Path): VerificationProgram

    override fun close() {}
}

interface VerificationProgram : AutoCloseable {
    /** Generate and execute inputs using the platform's testing engine, excluding prior inputs. */
    fun test(previous: List<InputCase>, seed: Long, runs: Int, directory: Path): List<Observation>

    /**
     * Observations and coverage must describe these executions; the core never fabricates
     * intermediate values.
     */
    fun observe(inputs: List<InputCase>, directory: Path): List<Observation>

    val planningEvidence: Map<String, String>
        get() = emptyMap()

    override fun close() {}
}
