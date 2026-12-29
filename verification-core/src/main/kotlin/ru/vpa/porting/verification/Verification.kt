package ru.vpa.porting.verification

import com.google.gson.JsonElement
import java.nio.file.Path
import java.util.Random

typealias InputCase = Map<String, JsonElement>

/** Stable identity for nested JSON inputs, independent of object field insertion order. */
fun inputKey(input: InputCase): String {
    fun key(value: JsonElement): String = when {
        value.isJsonObject -> value.asJsonObject.entrySet().sortedBy { it.key }
            .joinToString(",", "{", "}") { DaikonTrace.jsonText(it.key) + ":" + key(it.value) }
        value.isJsonArray -> value.asJsonArray.joinToString(",", "[", "]") { key(it) }
        else -> DaikonTrace.jsonText(value)
    }
    return key(DaikonTrace.json.toJsonTree(input))
}

data class VerificationOptions(
    val sourceSpecification: String,
    val outputDirectory: String,
    val mode: String = "infer",
    val adapterClass: String = "",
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
    /** Observations and coverage must describe these executions; the core never fabricates intermediate values. */
    fun observe(inputs: List<InputCase>, directory: Path): List<Observation>
    val planningEvidence: Map<String, String> get() = emptyMap()
    override fun close() {}
}

/** Shared bounded generator. An adapter supplies domain values, not the verification algorithm. */
fun uniqueInputs(previous: List<InputCase>, seed: Long, count: Int,
                 generate: (Random) -> InputCase, initial: List<InputCase> = emptyList()): List<InputCase> {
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
