package ru.vpa.porting.verification.jvm

import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.Path
import javax.lang.model.SourceVersion
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.InputCase
import ru.vpa.porting.verification.Observation
import ru.vpa.porting.verification.VerificationAdapter
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.VerificationProgram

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

    fun loadSpecifications(
        sourceSpecification: Path,
        targetSpecification: Path,
    ): List<JvmFunction> = describe(sourceSpecification = sourceSpecification)

    fun describe(sourceSpecification: Path): List<JvmFunction> =
        error("This backend requires explicit parameters or implementation of describe()")

    fun exceptionActions(
        sourceSpecification: Path,
        targetSpecification: Path,
    ): Map<String, List<String>> = emptyMap()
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
                    else ->
                        try {
                            Class.forName(name)
                        } catch (error: ClassNotFoundException) {
                            val separator = name.lastIndexOf('.')
                            if (separator < 0) throw error
                            resolveJvmType(name.replaceRange(separator, separator + 1, "$"))
                        }
                }
    }
}

/** The default JVM adapter is configured entirely through the verification Gradle block. */
class JvmCorpusAdapter
internal constructor(
    private val options: VerificationOptions,
    private val configured: JvmCorpusConfiguration,
    private val backend: JvmMigrationBackend =
        Class.forName(configured.backendClass).getConstructor().newInstance()
            as JvmMigrationBackend,
) : VerificationAdapter {
    constructor(
        options: VerificationOptions
    ) : this(
        options = options,
        configured =
            DaikonTrace.readJson(
                text = Files.readString(Path.of(requireNotNull(options.adapterConfiguration))),
                type = JvmCorpusConfiguration::class.java,
            ),
    )

    private lateinit var corpus: JvmCorpusConfiguration
    private lateinit var delegate: JvmVerificationAdapter

    override val subject
        get() = delegate.subject

    override fun loadSpecifications(specification: Path) {
        require(options.framework == "jazzer") {
            "The JVM corpus adapter supports framework= jazzer; got ${options.framework}"
        }
        val functions =
            backend.loadSpecifications(
                sourceSpecification = specification,
                targetSpecification =
                    Path.of(configured.directory)
                        .resolve("specs")
                        .resolve(configured.targetSpecification),
            )
        corpus = resolveConfiguration(configured = configured, modeled = functions)
        delegate =
            object :
                JvmVerificationAdapter(
                    options = options,
                    id = corpus.id,
                    call =
                        JvmCall(
                            owner = corpus.owner,
                            method = corpus.method,
                            argumentFields = corpus.parameters.keys.toList(),
                            parameterTypes = corpus.parameterTypes(),
                        ),
                    bindings = corpus.bindings,
                    exceptionActions =
                        backend.exceptionActions(
                            sourceSpecification = specification,
                            targetSpecification =
                                Path.of(corpus.directory)
                                    .resolve("specs")
                                    .resolve(corpus.targetSpecification),
                        ),
                ) {
                override fun migrate(specification: Path) =
                    migrateCorpus(specification = specification, sourceParent = sourceClassLoader)
            }
    }

    override fun prepare(specification: Path): VerificationProgram =
        delegate.prepare(specification = specification)

    override fun replayInputs(rows: List<Observation>): List<InputCase> =
        delegate.replayInputs(rows = rows)

    override fun close() {
        if (::delegate.isInitialized) delegate.close()
    }

    private fun migrateCorpus(specification: Path, sourceParent: ClassLoader): JvmMethods {

        val directory = Path.of(corpus.directory)
        val programs = Path.of(options.outputDirectory).resolve("programs")
        Files.createDirectories(programs)
        val output = Files.createTempDirectory(programs, "candidate-")
        val source =
            if (corpus.sourceDirectory.isBlank()) {
                val project = output.resolve("source")
                val file = project.resolve("src/main/java/${corpus.wrapperClass}.java")
                Files.createDirectories(file.parent)
                Files.writeString(file, generateProxy(corpus = corpus))
                project
            } else directory.resolve(corpus.sourceDirectory)
        Files.writeString(
            Path.of(options.outputDirectory).resolve("method.json"),
            DaikonTrace.jsonText(corpus),
        )
        val request =
            JvmMigrationRequest(
                sourceDirectory = source,
                generatedDirectory = output.resolve("generated"),
                sourceSpecification = specification,
                targetSpecification =
                    directory.resolve("specs").resolve(corpus.targetSpecification),
                libraries = corpus.libraries.map(Path::of),
            )
        val result = backend.migrate(request = request)
        check(result.skippedCalls == 0 && result.migratedCalls > 0) {
            "Migration skipped calls or produced no migration: $result"
        }
        val expected = if (corpus.sourceDirectory.isBlank()) 1 else corpus.expectedCalls
        check(expected == 0 || result.migratedCalls == expected) {
            "Unexpected migrated call count: $result"
        }
        return JvmCompiler.compileAndLoad(
            sourceDirectory = request.sourceDirectory,
            generatedDirectory = request.generatedDirectory,
            outputDirectory = output,
            classpath = corpus.classpath.map(Path::of),
            wrapperClass = corpus.wrapperClass,
            sourceParent = sourceParent,
            evidence =
                result.evidence +
                    mapOf(
                        "migratedCalls" to result.migratedCalls.toString(),
                        "skippedCalls" to result.skippedCalls.toString(),
                    ),
        )
    }

    companion object {
        private fun resolveConfiguration(
            configured: JvmCorpusConfiguration,
            modeled: List<JvmFunction>,
        ): JvmCorpusConfiguration {
            if (configured.parameters.isNotEmpty())
                return configured.copy(method = configured.method.substringBefore('('))
            val functions = selectFunctions(configured = configured, modeled = modeled)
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
            return configured.copy(
                owner = function.owner,
                method = function.name,
                parameters = parameters,
            )
        }

        internal fun selectFunctions(
            configured: JvmCorpusConfiguration,
            modeled: List<JvmFunction>,
        ): List<JvmFunction> {
            val name = configured.method.substringBefore('(')
            val signature =
                configured.method
                    .takeIf { '(' in it }
                    ?.substringAfter('(')
                    ?.removeSuffix(")")
                    ?.split(',')
                    ?.filter { it.isNotBlank() }
                    ?.map { JvmCorpusConfiguration.resolveJvmType(it.trim()) }
            return modeled.filter {
                (configured.owner.isBlank() || it.owner == configured.owner) &&
                    (name.isBlank() || it.name == name) &&
                    (signature == null ||
                        it.parameters.values.map(JvmCorpusConfiguration::resolveJvmType) ==
                            signature)
            }
        }

        internal fun generateProxy(corpus: JvmCorpusConfiguration): String {
            val method =
                Class.forName(corpus.owner)
                    .getMethod(corpus.method, *corpus.parameterTypes().toTypedArray())
            require(Modifier.isStatic(method.modifiers)) {
                "Automatic proxies require a public static method"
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
            val returned = if (method.returnType == Void.TYPE) "" else "return "
            return """
                public class ${corpus.wrapperClass} {
                    public static ${method.returnType.canonicalName} ${method.name}(${declarations.joinToString()}) throws Throwable {
                        $returned${method.declaringClass.canonicalName}.${method.name}($arguments);
                    }
                }
            """
                .trimIndent()
        }
    }
}
