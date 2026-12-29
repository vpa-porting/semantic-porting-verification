package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.InputCase
import ru.vpa.porting.verification.VerificationOptions

data class JvmMigrationRequest(
    val sourceDirectory: Path,
    val generatedDirectory: Path,
    val sourceSpecification: Path,
    val targetSpecification: Path,
    val libraries: List<Path>,
)

data class JvmMigrationResult(
    val migratedCalls: Int,
    val skippedCalls: Int,
    val evidence: Map<String, String> = emptyMap(),
)

fun interface JvmMigrationBackend {
    fun migrate(request: JvmMigrationRequest): JvmMigrationResult
}

/** Data-only configuration written by Gradle; no library-specific classes or generators. */
data class JvmCorpusConfiguration(
    val id: String,
    val directory: String,
    val sourceDirectory: String,
    val targetSpecification: String,
    val backendClass: String,
    val owner: String,
    val method: String,
    val parameters: Map<String, String>,
    val inputs: Map<String, List<Any?>>,
    val libraries: List<String>,
    val classpath: List<String>,
    val bindings: Map<String, String> = emptyMap(),
    val wrapperClass: String = "Api",
    val expectedCalls: Int = 0,
    val maxSize: Int = 40,
    val alphabet: String = "abcdefghijklmnopqrstuvwxyz0123456789\u0000\ud83d\ude00",
) {
    fun parameterTypes(): List<Class<*>> =
        parameters.values.map { name ->
            when (name) {
                "boolean" -> Boolean::class.javaPrimitiveType!!
                "byte" -> Byte::class.javaPrimitiveType!!
                "short" -> Short::class.javaPrimitiveType!!
                "int" -> Int::class.javaPrimitiveType!!
                "long" -> Long::class.javaPrimitiveType!!
                "float" -> Float::class.javaPrimitiveType!!
                "double" -> Double::class.javaPrimitiveType!!
                "char" -> Char::class.javaPrimitiveType!!
                "byte[]" -> ByteArray::class.java
                else -> Class.forName(name)
            }
        }

    fun learningInputs(): List<InputCase> {
        require(inputs.keys == parameters.keys) { "Input domains must match method parameters" }
        return inputs.entries.fold(listOf(emptyMap())) { rows: List<InputCase>, (name, values) ->
            require(values.isNotEmpty() && rows.size.toLong() * values.size <= 10_000) {
                "Input product must contain 1..10000 cases"
            }
            rows.flatMap { row -> values.map { row + (name to it) } }
        }
    }

    fun randomInput(random: Random): InputCase =
        parameters.keys.zip(parameterTypes()).associate { (name, type) ->
            val value: Any? =
                when {
                    !type.isPrimitive && random.nextInt(5) == 0 -> null
                    type == ByteArray::class.java ->
                        ByteArray(random.nextInt(maxSize + 1)).also(random::nextBytes)
                    type == String::class.java || type == CharSequence::class.java ->
                        buildString {
                            repeat(random.nextInt(maxSize + 1)) {
                                append(alphabet[random.nextInt(alphabet.length)])
                            }
                        }
                    type == Boolean::class.javaPrimitiveType -> random.nextBoolean()
                    type == Int::class.javaPrimitiveType -> random.nextInt(129) - 64
                    else -> error("Configure an adapter for random ${type.name} inputs")
                }
            name to value
        }
}

/** The default JVM adapter is configured entirely through the verification Gradle block. */
class JvmCorpusAdapter
private constructor(options: VerificationOptions, private val corpus: JvmCorpusConfiguration) :
    JvmVerificationAdapter(
        options,
        corpus.id,
        JvmCall(
            corpus.owner,
            corpus.method,
            corpus.parameters.keys.toList(),
            corpus.parameterTypes(),
        ),
        corpus.learningInputs(),
        corpus::randomInput,
        corpus.bindings,
    ) {

    constructor(
        options: VerificationOptions
    ) : this(
        options,
        DaikonTrace.readJson(
            Files.readString(Path.of(requireNotNull(options.adapterConfiguration))),
            JvmCorpusConfiguration::class.java,
        ),
    )

    private val backend =
        Class.forName(corpus.backendClass).getConstructor().newInstance() as JvmMigrationBackend

    init {
        require(corpus.maxSize in 1..10_000 && corpus.alphabet.isNotEmpty())
    }

    override fun migrate(specification: Path): JvmMethods {
        val directory = Path.of(corpus.directory)
        val programs = Path.of(options.outputDirectory).resolve("programs")
        Files.createDirectories(programs)
        val output = Files.createTempDirectory(programs, "candidate-")
        val request =
            JvmMigrationRequest(
                directory.resolve(corpus.sourceDirectory),
                output.resolve("generated"),
                specification,
                directory.resolve("specs").resolve(corpus.targetSpecification),
                corpus.libraries.map(Path::of),
            )
        val result = backend.migrate(request)
        check(result.skippedCalls == 0 && result.migratedCalls > 0) {
            "Migration skipped calls or produced no migration: $result"
        }
        check(corpus.expectedCalls == 0 || result.migratedCalls == corpus.expectedCalls) {
            "Unexpected migrated call count: $result"
        }
        return JvmCompiler.compileAndLoad(
            request.sourceDirectory,
            request.generatedDirectory,
            output,
            corpus.classpath.map(Path::of),
            corpus.wrapperClass,
            sourceClassLoader,
            result.evidence +
                mapOf(
                    "migratedCalls" to result.migratedCalls.toString(),
                    "skippedCalls" to result.skippedCalls.toString(),
                ),
        )
    }
}
