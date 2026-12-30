package ru.vpa.porting.verification.jvm

import com.code_intelligence.jazzer.Jazzer
import com.code_intelligence.jazzer.api.FuzzedDataProvider
import java.io.BufferedWriter
import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.InputCase
import ru.vpa.porting.verification.Observation
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.VerificationProgram
import ru.vpa.porting.verification.VerificationSubject
import ru.vpa.porting.verification.inputKey

private data class FuzzConfiguration(
    val options: VerificationOptions,
    val subject: VerificationSubject,
    val parameters: Map<String, String>,
    val sourceName: String,
    val targetName: String,
    val sourcePath: String,
    val targetPath: String,
    val previous: List<InputCase>,
    val directory: String,
)

/** A standalone Jazzer worker reuses the same comparator as explicit differential replay. */
object JazzerInputs {
    internal fun run(
        options: VerificationOptions,
        subject: VerificationSubject,
        call: JvmCall,
        methods: JvmMethods,
        previous: List<InputCase>,
        seed: Long,
        runs: Int,
        directory: Path,
    ): List<Observation> {
        Files.createDirectories(directory)
        val config =
            FuzzConfiguration(
                options = options.copy(coverage = false),
                subject = subject,
                parameters =
                    call.argumentFields.zip(call.parameterTypes.map { it.typeName }).toMap(),
                sourceName = methods.source.name,
                targetName = methods.target.name,
                sourcePath = methods.source.protectionDomain.codeSource.location.toString(),
                targetPath = methods.target.protectionDomain.codeSource.location.toString(),
                previous = previous,
                directory = directory.toAbsolutePath().toString(),
            )
        val configuration = directory.resolve("jazzer-config.json")
        Files.writeString(configuration, DaikonTrace.jsonText(value = config))
        // Install Byte Buddy before main: dynamic self-attachment can fail in isolated JVMs.
        val agent = directory.resolve("jazzer-attachment-agent.jar")
        val manifest =
            Manifest().apply {
                mainAttributes.putValue("Manifest-Version", "1.0")
                mainAttributes.putValue(
                    "Premain-Class",
                    "com.code_intelligence.jazzer.third_party.net.bytebuddy.agent.Installer",
                )
                mainAttributes.putValue("Can-Retransform-Classes", "true")
                mainAttributes.putValue("Can-Redefine-Classes", "true")
            }
        val installer =
            "com/code_intelligence/jazzer/third_party/net/bytebuddy/agent/Installer.class"
        JarOutputStream(Files.newOutputStream(agent), manifest).use { jar ->
            jar.putNextEntry(JarEntry(installer))
            Jazzer::class.java.classLoader.getResourceAsStream(installer)!!.use { it.copyTo(jar) }
            jar.closeEntry()
        }
        val urls =
            generateSequence(JazzerInputs::class.java.classLoader) { it.parent }
                .filterIsInstance<URLClassLoader>()
                .flatMap { it.urLs.asSequence() }
                .map { Path.of(it.toURI()).toString() }
                .toList()
        val classpath =
            (System.getProperty("java.class.path").split(File.pathSeparator) + urls)
                .distinct()
                .joinToString(File.pathSeparator)
        val corpus = Files.createDirectories(directory.resolve("jazzer-corpus"))
        val command =
            listOf(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-javaagent:${agent.toAbsolutePath()}",
                "-cp",
                classpath,
                Jazzer::class.java.name,
                "--target_class=${JazzerInputs::class.java.name}",
                "--target_args=${configuration.toAbsolutePath()}",
                "--instrumentation_includes=${call.owner}**",
                "--custom_hook_includes=${call.owner}**",
                "--mutator_framework=false",
                "--coverage_report=${directory.resolve("jazzer-coverage.txt").toAbsolutePath()}",
                "-runs=$runs",
                "-seed=${seed and 0xffffffffL}",
                "-max_len=4096",
                "-len_control=0",
                "-timeout=10",
                "-rss_limit_mb=2048",
                "-artifact_prefix=${directory.toAbsolutePath()}/",
                corpus.toAbsolutePath().toString(),
            )
        Files.writeString(
            directory.resolve("jazzer-command.json"),
            DaikonTrace.jsonText(value = command),
        )
        val log = directory.resolve("jazzer.log")
        val process =
            ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor()
            error("Jazzer timed out; see $log")
        }
        check(process.exitValue() == 0) { "Jazzer failed; see $log:\n${Files.readString(log)}" }
        return Files.readAllLines(directory.resolve("jazzer-observations.jsonl"))
            .filter { it.isNotBlank() }
            .map { DaikonTrace.readJson(text = it, type = Observation::class.java) }
    }

    private lateinit var configuration: FuzzConfiguration
    private lateinit var adapter: JvmVerificationAdapter
    private lateinit var program: VerificationProgram
    private lateinit var writer: BufferedWriter
    private lateinit var parameters: List<Pair<String, Class<*>>>
    private val used = mutableSetOf<String>()
    private var executions = 0
    private var accepted = 0
    private var differences = 0
    private var sharedArrays: List<String> = emptyList()

    @JvmStatic
    fun fuzzerInitialize(args: Array<String>) {
        configuration =
            DaikonTrace.readJson(
                text = Files.readString(Path.of(args.single())),
                type = FuzzConfiguration::class.java,
            )
        val config = configuration
        parameters =
            config.parameters.map { (name, type) ->
                name to JvmCorpusConfiguration.resolveJvmType(name = type)
            }
        val call =
            JvmCall(
                owner = config.subject.owner,
                method = config.subject.function,
                argumentFields = config.parameters.keys.toList(),
                parameterTypes = parameters.map { it.second },
            )
        adapter =
            object :
                JvmVerificationAdapter(
                    options = config.options,
                    id = config.subject.id,
                    call = call,
                    bindings = config.subject.bindings,
                ) {
                override fun migrate(specification: Path): JvmMethods =
                    error("The worker loads classes already migrated by the parent")
            }
        val parent = Thread.currentThread().contextClassLoader
        val source = URLClassLoader(arrayOf(java.net.URI(config.sourcePath).toURL()), parent)
        val target = URLClassLoader(arrayOf(java.net.URI(config.targetPath).toURL()), parent)
        program =
            adapter.attach(
                methods =
                    JvmMethods(
                        source = source.loadClass(config.sourceName),
                        target = target.loadClass(config.targetName),
                        closeResources = {
                            try {
                                target.close()
                            } finally {
                                source.close()
                            }
                        },
                    )
            )
        sharedArrays =
            Class.forName(call.owner)
                .fields
                .filter {
                    Modifier.isStatic(it.modifiers) &&
                        Modifier.isFinal(it.modifiers) &&
                        it.type == ByteArray::class.java &&
                        (it.get(null) as? ByteArray)?.isEmpty() == true
                }
                .sortedBy { it.name }
                .map { "${it.declaringClass.name}.${it.name}" }
        used.clear()
        used += config.previous.map(::inputKey)
        writer =
            Files.newBufferedWriter(Path.of(config.directory).resolve("jazzer-observations.jsonl"))
    }

    @JvmStatic
    fun fuzzerTestOneInput(data: FuzzedDataProvider) {
        // Decode null/shared-reference choices first, so short inputs can reach non-null branches.
        val referenceModes =
            parameters
                .filter { !it.second.isPrimitive }
                .associate { (name, type) ->
                    name to
                        data.consumeInt(
                            0,
                            if (type == ByteArray::class.java) sharedArrays.size + 1 else 1,
                        )
                }
        // Scalars precede variable-size contents, which may use all remaining bytes.
        val input =
            parameters
                .sortedBy { !it.second.isPrimitive && !it.second.isEnum }
                .associate { (name, type) ->
                    val value: Any? =
                        when (type) {
                            Int::class.javaPrimitiveType -> data.consumeInt(-1024, 1024)
                            Byte::class.javaPrimitiveType -> data.consumeByte()
                            Char::class.javaPrimitiveType -> data.consumeChar().toString()
                            Boolean::class.javaPrimitiveType -> data.consumeBoolean()
                            else -> {
                                val mode = referenceModes.getValue(name)
                                when {
                                    mode == 0 -> null
                                    type == ByteArray::class.java && mode <= sharedArrays.size ->
                                        mapOf("\$field" to sharedArrays[mode - 1])
                                    type.isEnum ->
                                        (type.enumConstants[
                                                    data.consumeInt(
                                                        0,
                                                        type.enumConstants.lastIndex,
                                                    )]
                                                as Enum<*>)
                                            .name
                                    type.isArray -> {
                                        val count =
                                            data.consumeInt(0, minOf(2048, data.remainingBytes()))
                                        when (type.componentType) {
                                            Byte::class.javaPrimitiveType ->
                                                data.consumeBytes(count).toList()
                                            Char::class.javaPrimitiveType ->
                                                List(count / 2) { data.consumeChar().toString() }
                                            java.nio.file.OpenOption::class.java -> {
                                                val flags =
                                                    java.nio.file.StandardOpenOption.values()
                                                List(minOf(count, flags.size)) {
                                                    flags[data.consumeInt(0, flags.lastIndex)].name
                                                }
                                            }
                                            else ->
                                                error("Unsupported Jazzer array type: ${type.name}")
                                        }
                                    }
                                    type == String::class.java ||
                                        type == CharSequence::class.java ||
                                        type == StringBuilder::class.java ->
                                        data.consumeString(
                                            data.consumeInt(0, minOf(2048, data.remainingBytes()))
                                        )
                                    type == Path::class.java -> {
                                        val exists = data.consumeBoolean()
                                        mapOf(
                                            "exists" to exists,
                                            "bytes" to
                                                if (exists)
                                                    data
                                                        .consumeBytes(
                                                            data.consumeInt(
                                                                0,
                                                                minOf(2048, data.remainingBytes()),
                                                            )
                                                        )
                                                        .toList()
                                                else emptyList<Byte>(),
                                        )
                                    }
                                    else -> error("Unsupported Jazzer input type: ${type.name}")
                                }
                            }
                        }
                    name to value
                }
        executions++
        val row =
            program
                .observe(inputs = listOf(input), directory = Path.of(configuration.directory))
                .single()
        com.code_intelligence.jazzer.api.Jazzer.exploreState(
            (if (row.matches) 1 else 0).toByte(),
            configuration.subject.id.hashCode(),
        )
        if (used.add(inputKey(input = input))) {
            accepted++
            if (!row.matches) differences++
            writer.appendLine(DaikonTrace.jsonText(value = row))
            writer.flush()
        }
    }

    @JvmStatic
    fun fuzzerTearDown() {
        writer.close()
        Files.writeString(
            Path.of(configuration.directory).resolve("jazzer.json"),
            DaikonTrace.jsonText(
                value =
                    mapOf(
                        "engine" to "jazzer",
                        "executions" to executions,
                        "uniqueInputs" to accepted,
                        "differences" to differences,
                    )
            ),
        )
        try {
            program.close()
        } finally {
            adapter.close()
        }
    }
}
