package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.VerificationResult
import ru.vpa.porting.verification.VerificationSession
import ru.vpa.porting.verification.VerificationStatus

/** Run every selected modeled overload, retaining each report even when another method fails. */
object JvmCorpusRunner {
    private data class MethodResult(
        val signature: String,
        val directory: String,
        val error: String?,
        val result: VerificationResult? = null,
    ) {
        val status = result?.status ?: VerificationStatus.ERROR
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val options =
            DaikonTrace.readJson(
                text = Files.readString(Path.of(args.single())),
                type = VerificationOptions::class.java,
            )
        val configured =
            DaikonTrace.readJson(
                text = Files.readString(Path.of(requireNotNull(options.adapterConfiguration))),
                type = JvmCorpusConfiguration::class.java,
            )
        val backend =
            Class.forName(configured.backendClass).getConstructor().newInstance()
                as JvmMigrationBackend
        val modeled =
            backend.loadSpecifications(
                sourceSpecification = Path.of(options.sourceSpecification),
                targetSpecification =
                    Path.of(configured.directory)
                        .resolve("specs")
                        .resolve(configured.targetSpecification),
            )
        val functions = JvmCorpusAdapter.selectFunctions(configured = configured, modeled = modeled)
        require(functions.isNotEmpty()) { "No modeled functions match ${configured.method}" }
        require(configured.method.isBlank() || functions.size == 1) {
            "Choose a complete overload signature"
        }
        fun configuration(function: JvmFunction): JvmCorpusConfiguration {
            val signature =
                "${function.owner}.${function.name}(${function.parameters.values.joinToString()})"
            return configured.copy(
                id =
                    if (modeled.size == 1) configured.id
                    else configured.id + "." + signature.replace(Regex("[^A-Za-z0-9_.]"), "_"),
                owner = function.owner,
                method = "${function.name}(${function.parameters.values.joinToString()})",
            )
        }
        if (functions.size == 1) {
            val result =
                runSession(
                    options = options,
                    configured = configuration(function = functions.single()),
                    backend = backend,
                )
            check(result.status == VerificationStatus.PASSED) {
                "${result.status}; see ${options.outputDirectory}/report.md"
            }
            return
        }
        require(configured.sourceDirectory.isBlank() && configured.parameters.isEmpty()) {
            "A manually authored proxy must select one method"
        }
        require(options.replayDirectory == null) {
            "Select one method to replay its saved observations"
        }
        val root = Path.of(options.outputDirectory)
        require(!Files.exists(root)) { "Choose a fresh output directory: $root" }
        Files.createDirectories(root)
        val results = functions.mapIndexed { index, function ->
            val signature =
                "${function.owner}.${function.name}(${function.parameters.values.joinToString()})"
            val name = "${index + 1}-${function.name}"
            val methodOptions = options.copy(outputDirectory = root.resolve(name).toString())
            println("Verifying ${index + 1}/${functions.size}: $signature")
            var result: VerificationResult? = null
            val failure =
                try {
                    result =
                        runSession(
                            options = methodOptions,
                            configured = configuration(function = function),
                            backend = backend,
                        )
                    null
                } catch (error: Exception) {
                    Files.createDirectories(root.resolve(name))
                    Files.writeString(
                        root.resolve(name).resolve("failure.json"),
                        DaikonTrace.jsonText(
                            value =
                                mapOf(
                                    "type" to error.javaClass.name,
                                    "message" to error.message,
                                )
                        ),
                    )
                    error.message ?: error.javaClass.name
                }
            MethodResult(
                signature = signature,
                directory = name,
                error = failure,
                result = result,
            )
        }
        writeReport(root = root, results = results)
        check(results.all { it.status == VerificationStatus.PASSED }) {
            "Some methods failed; see ${root.resolve("report.md")}"
        }
    }

    private fun runSession(
        options: VerificationOptions,
        configured: JvmCorpusConfiguration,
        backend: JvmMigrationBackend,
    ): VerificationResult =
        VerificationSession(
                adapter =
                    JvmCorpusAdapter(options = options, configured = configured, backend = backend),
                options = options,
            )
            .run()

    private fun writeReport(root: Path, results: List<MethodResult>) {
        Files.writeString(root.resolve("methods.json"), DaikonTrace.jsonText(value = results))
        Files.writeString(
            root.resolve("report.md"),
            buildString {
                appendLine("# ${root.fileName}")
                appendLine()
                for (result in results) {
                    val directory = root.resolve(result.directory)
                    val report =
                        if (Files.exists(directory.resolve("report.md"))) "report.md"
                        else "failure.json"
                    appendLine(
                        "- [${result.signature}](${result.directory}/$report): ${result.status}"
                    )
                }
            },
        )
        println("Open corpus report: ${root.resolve("report.md")}")
    }
}
