package ru.vpa.porting.verification

import java.lang.reflect.Array as JavaArray
import java.nio.file.Path
import java.util.Random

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
    val cases: Int = 200,
    val repair: Boolean = true,
    val coverage: Boolean = true,
    val framework: String = "direct",
    val testMethod: String = "differential",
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
)

/** Implement this boundary for another compiler, language, platform or test framework. */
interface VerificationAdapter : AutoCloseable {
    val subject: VerificationSubject

    fun learningInputs(): List<InputCase>

    fun freshInputs(previous: List<InputCase>, seed: Long, count: Int): List<InputCase>

    fun replayInputs(rows: List<Observation>): List<InputCase>

    fun prepare(specification: Path): VerificationProgram

    override fun close() {}
}

interface VerificationProgram : AutoCloseable {
    /**
     * Observations and coverage must describe these executions; the core never fabricates
     * intermediate values.
     */
    fun observe(inputs: List<InputCase>, directory: Path): List<Observation>

    val planningEvidence: Map<String, String>
        get() = emptyMap()

    override fun close() {}
}

/** Shared bounded generator. An adapter supplies domain values, not the verification algorithm. */
// TODO: coverage-guided generation and deriving domain inputs from the formal specification.
// A signature alone cannot identify valid encodings, shared instances or application state.
fun uniqueInputs(
    previous: List<InputCase>,
    seed: Long,
    count: Int,
    generate: (Random) -> InputCase,
    initial: List<InputCase> = emptyList(),
): List<InputCase> {
    require(count in 1..10_000)
    val random = Random(seed)
    val used = previous.map(::inputKey).toMutableSet()
    val result = mutableListOf<InputCase>()
    for (input in initial) if (result.size < count && used.add(inputKey(input))) result += input
    repeat(maxOf(1000, count * 100)) {
        if (result.size == count) return result
        val input = generate(random)
        if (used.add(inputKey(input))) result += input
    }
    error("The input generator did not produce $count new distinct inputs")
}
