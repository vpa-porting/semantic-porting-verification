package ru.vpa.porting.verification.jvm

import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import javax.lang.model.SourceVersion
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

data class JvmFunction(
    val owner: String,
    val name: String,
    val parameters: Map<String, String>,
    val hasReceiver: Boolean = false,
)

fun interface JvmMigrationBackend {
    fun migrate(request: JvmMigrationRequest): JvmMigrationResult

    fun describe(sourceSpecification: Path): List<JvmFunction> =
        error("This backend requires explicit parameters or implementation of describe()")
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
) {
    fun parameterTypes(): List<Class<*>> = parameters.values.map(::resolveJvmType)

    companion object {
        fun resolveJvmType(name: String): Class<*> =
            if (name.endsWith("[]"))
                java.lang.reflect.Array.newInstance(resolveJvmType(name.removeSuffix("[]")), 0)
                    .javaClass
            else
                when (name) {
                    "boolean" -> Boolean::class.javaPrimitiveType!!
                    "byte" -> Byte::class.javaPrimitiveType!!
                    "short" -> Short::class.javaPrimitiveType!!
                    "int" -> Int::class.javaPrimitiveType!!
                    "long" -> Long::class.javaPrimitiveType!!
                    "float" -> Float::class.javaPrimitiveType!!
                    "double" -> Double::class.javaPrimitiveType!!
                    "char" -> Char::class.javaPrimitiveType!!
                    "String" -> String::class.java
                    "Object" -> Any::class.java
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
                        ByteArray(randomSize(random)).also(random::nextBytes)
                    type == String::class.java || type == CharSequence::class.java ->
                        randomString(name, random)
                    type == Boolean::class.javaPrimitiveType -> random.nextBoolean()
                    type == Int::class.javaPrimitiveType -> random.nextInt(2049) - 1024
                    else -> error("Configure an adapter for random ${type.name} inputs")
                }
            name to value
        }

    private fun randomSize(random: Random): Int =
        when (random.nextInt(3)) {
            0 -> random.nextInt(17)
            1 -> 1 shl random.nextInt(12)
            else -> random.nextInt(2049)
        }

    private fun randomString(name: String, random: Random): String {
        val examples = inputs[name].orEmpty().filterIsInstance<String>().filter { it.isNotEmpty() }
        val example = examples.takeIf { it.isNotEmpty() }?.let { it[random.nextInt(it.size)] }
        val points = example?.codePoints()?.toArray()
        val profile = random.nextInt(3)
        return buildString {
            repeat(randomSize(random)) {
                val point =
                    when {
                        profile == 0 && points != null -> points[random.nextInt(points.size)]
                        profile == 2 ->
                            random.nextInt(0x110000 - 0x800).let {
                                if (it >= 0xD800) it + 0x800 else it
                            }
                        else -> random.nextInt(128)
                    }
                appendCodePoint(point)
            }
        }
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

    constructor(options: VerificationOptions) : this(options, resolveConfiguration(options))

    private val backend =
        Class.forName(corpus.backendClass).getConstructor().newInstance() as JvmMigrationBackend

    override fun migrate(specification: Path): JvmMethods {
        val directory = Path.of(corpus.directory)
        val programs = Path.of(options.outputDirectory).resolve("programs")
        Files.createDirectories(programs)
        val output = Files.createTempDirectory(programs, "candidate-")
        val source =
            if (corpus.sourceDirectory.isBlank()) {
                val project = output.resolve("source")
                val file = project.resolve("src/main/java/${corpus.wrapperClass}.java")
                Files.createDirectories(file.parent)
                Files.writeString(file, generateProxy(corpus))
                project
            } else directory.resolve(corpus.sourceDirectory)
        Files.writeString(
            Path.of(options.outputDirectory).resolve("method.json"),
            DaikonTrace.jsonText(corpus),
        )
        val request =
            JvmMigrationRequest(
                source,
                output.resolve("generated"),
                specification,
                directory.resolve("specs").resolve(corpus.targetSpecification),
                corpus.libraries.map(Path::of),
            )
        val result = backend.migrate(request)
        check(result.skippedCalls == 0 && result.migratedCalls > 0) {
            "Migration skipped calls or produced no migration: $result"
        }
        val expected = if (corpus.sourceDirectory.isBlank()) 1 else corpus.expectedCalls
        check(expected == 0 || result.migratedCalls == expected) {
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

    companion object {
        private fun resolveConfiguration(options: VerificationOptions): JvmCorpusConfiguration {
            val configured =
                DaikonTrace.readJson(
                    Files.readString(Path.of(requireNotNull(options.adapterConfiguration))),
                    JvmCorpusConfiguration::class.java,
                )
            if (configured.parameters.isNotEmpty())
                return configured.copy(method = configured.method.substringBefore('('))
            val backend =
                Class.forName(configured.backendClass).getConstructor().newInstance()
                    as JvmMigrationBackend
            val name = configured.method.substringBefore('(')
            val signature =
                configured.method
                    .takeIf { '(' in it }
                    ?.substringAfter('(')
                    ?.removeSuffix(")")
                    ?.split(',')
                    ?.filter { it.isNotBlank() }
                    ?.map { JvmCorpusConfiguration.resolveJvmType(it.trim()) }
            val functions =
                backend.describe(Path.of(options.sourceSpecification)).filter {
                    (configured.owner.isBlank() || it.owner == configured.owner) &&
                        (name.isBlank() || it.name == name) &&
                        (signature == null ||
                            it.parameters.values.map(JvmCorpusConfiguration::resolveJvmType) ==
                                signature)
                }
            require(functions.size == 1) {
                "Choose one modeled overload for ${configured.owner}.${configured.method}: " +
                    functions.joinToString {
                        "${it.owner}.${it.name}(${it.parameters.values.joinToString()})"
                    }
            }
            val function = functions.single()
            require(!function.hasReceiver) {
                "Automatic proxies currently support static methods only"
            }
            val parameters =
                function.parameters.mapKeys { (name, type) ->
                    if (JvmCorpusConfiguration.resolveJvmType(type).isArray) "$name[..]" else name
                }
            val original = Class.forName(function.owner)
            val inputs = parameters.mapValues { (field, type) ->
                configured.inputs[field]
                    ?: configured.inputs[field.removeSuffix("[..]")]
                    ?: defaultInputs(JvmCorpusConfiguration.resolveJvmType(type), original)
            }
            require(configured.inputs.keys.all { key -> key in inputs || "$key[..]" in inputs }) {
                "Input override names do not match the selected specification method"
            }
            return configured.copy(
                owner = function.owner,
                method = function.name,
                parameters = parameters,
                inputs = inputs,
            )
        }

        private fun defaultInputs(type: Class<*>, owner: Class<*>): List<Any?> =
            when (type) {
                String::class.java,
                CharSequence::class.java ->
                    listOf(null, "", "a", "abc", "abcdef", "A\u0000\ud83d\ude00")
                Int::class.javaPrimitiveType -> (-8..8).toList() + 64
                Boolean::class.javaPrimitiveType -> listOf(false, true)
                ByteArray::class.java ->
                    listOf(
                        null,
                        byteArrayOf(),
                        byteArrayOf(0),
                        byteArrayOf(1, 2, 3),
                        ByteArray(16) { (it * 17).toByte() },
                        byteArrayOf(-128, 127),
                    ) +
                        owner.fields
                            .sortedBy { it.name }
                            .filter {
                                Modifier.isPublic(it.modifiers) &&
                                    Modifier.isStatic(it.modifiers) &&
                                    Modifier.isFinal(it.modifiers) &&
                                    it.type == type &&
                                    (it.get(null) as? ByteArray)?.isEmpty() == true
                            }
                            .map { mapOf("\$field" to "${it.declaringClass.name}.${it.name}") }
                else ->
                    error(
                        "Automatic input generation is not supported for ${type.name}; configure an adapter"
                    )
            }

        internal fun generateProxy(corpus: JvmCorpusConfiguration): String {
            val method =
                Class.forName(corpus.owner)
                    .getMethod(corpus.method, *corpus.parameterTypes().toTypedArray())
            require(Modifier.isStatic(method.modifiers) && method.returnType != Void.TYPE) {
                "Automatic proxies require a public static method with an observable return value"
            }
            require(corpus.wrapperClass.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                "Use a simple proxy class name"
            }
            val names = corpus.parameters.keys.map { it.removeSuffix("[..]") }
            require(names.all { SourceVersion.isIdentifier(it) && !SourceVersion.isKeyword(it) }) {
                "Proxy parameters must have valid Java names"
            }
            val declarations =
                method.parameterTypes.mapIndexed { index, type ->
                    "${type.canonicalName} ${names[index]}"
                }
            val arguments = names.joinToString()
            return """
                public class ${corpus.wrapperClass} {
                    public static ${method.returnType.canonicalName} ${method.name}(${declarations.joinToString()}) throws Throwable {
                        return ${method.declaringClass.canonicalName}.${method.name}($arguments);
                    }
                }
            """
                .trimIndent()
        }
    }
}
