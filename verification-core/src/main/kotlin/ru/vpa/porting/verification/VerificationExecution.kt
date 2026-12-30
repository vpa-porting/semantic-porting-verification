package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Owns prepared programs, observed datasets and run artifacts. */
internal class VerificationExecution(
    val adapter: VerificationAdapter,
    val options: VerificationOptions,
) : AutoCloseable {
    val subject = adapter.subject
    val root: Path = Path.of(options.outputDirectory)
    val original: Path = Path.of(options.sourceSpecification)
    var analysisDirectory: Path = root.resolve("learn")
    private val programs = mutableListOf<VerificationProgram>()

    fun start() {
        require(options.testMethod == "differential") {
            "Unsupported test method: ${options.testMethod}"
        }
        require(options.mode in setOf("infer", "differential")) {
            "Unsupported mode: ${options.mode}"
        }
        require(options.cases in 1..10_000) { "Fuzzing budget must be 1..10000 runs" }
        require(!Files.exists(root)) { "Choose a fresh output directory: $root" }
        Files.createDirectories(root)
        Files.writeString(
            root.resolve("session.json"),
            DaikonTrace.jsonText(value = mapOf("options" to options, "subject" to subject)),
        )
    }

    fun prepare(specification: Path): VerificationProgram =
        adapter.prepare(specification = specification).also { programs += it }

    fun test(
        program: VerificationProgram,
        previous: List<InputCase>,
        seed: Long,
        phase: String,
        specification: Path = original,
    ): List<Observation> {
        val directory = root.resolve(phase)
        Files.createDirectories(directory)
        val rows =
            program.test(
                previous = previous,
                seed = seed,
                runs = options.cases,
                directory = directory,
            )
        val inputs = adapter.replayInputs(rows = rows)
        val excluded = previous.map(::inputKey).toSet()
        require(inputs.isNotEmpty()) { "The testing engine produced no new inputs; see $directory" }
        require(inputs.none { inputKey(input = it) in excluded }) {
            "New inputs overlap with previous inputs"
        }
        require(inputs.map(::inputKey).distinct().size == inputs.size) {
            "Testing engine returned duplicate inputs"
        }
        save(rows = rows, phase = phase, specification = specification)
        return rows
    }

    fun execute(
        program: VerificationProgram,
        inputs: List<InputCase>,
        phase: String,
        specification: Path = original,
    ): List<Observation> {
        val directory = root.resolve(phase)
        Files.createDirectories(directory)
        val rows = program.observe(inputs = inputs, directory = directory)
        require(rows.size == inputs.size) {
            "Adapter returned ${rows.size} observations for ${inputs.size} inputs"
        }
        save(rows = rows, phase = phase, specification = specification)
        return rows
    }

    fun save(rows: List<Observation>, phase: String, specification: Path = original) {
        DaikonTrace(
                method = subject.id,
                columns = subject.columns,
                observations = rows,
                inputs = subject.inputs,
                bindings = subject.bindings,
            )
            .write(
                directory = root.resolve(phase),
                metadata =
                    subject.metadata +
                        mapOf(
                            "phase" to phase,
                            "sourceSpecification" to specification.toString(),
                            "framework" to options.framework,
                            "testMethod" to options.testMethod,
                        ),
            )
        if (root.resolve(phase) != analysisDirectory)
            copyPredicates(from = analysisDirectory, to = root.resolve(phase))
    }

    fun copyPredicates(from: Path, to: Path) {
        if (from == to) return
        for (name in listOf("predicates.json", "predicate-support.json")) {
            if (Files.exists(from.resolve(name)))
                Files.copy(
                    from.resolve(name),
                    to.resolve(name),
                    StandardCopyOption.REPLACE_EXISTING,
                )
        }
    }

    fun recordFailure(error: Throwable) {
        Files.writeString(
            root.resolve("failure.json"),
            DaikonTrace.jsonText(
                value = mapOf("type" to error.javaClass.name, "message" to error.message)
            ),
        )
    }

    fun writeReport() = writeVerificationReport(directory = root, daikon = analysisDirectory)

    override fun close() {
        try {
            programs.asReversed().forEach { it.close() }
        } finally {
            adapter.close()
        }
    }
}
