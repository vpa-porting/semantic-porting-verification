package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path

/**
 * Runs the same pipeline for JVM and non-JVM adapters. No migration frontend or JUnit dependency.
 */
class VerificationSession(
    private val adapter: VerificationAdapter,
    private val options: VerificationOptions,
) {
    private val subject = adapter.subject
    private val root = Path.of(options.outputDirectory)
    private val original = Path.of(options.sourceSpecification)
    private val programs = mutableListOf<VerificationProgram>()

    private fun prepare(file: Path) = adapter.prepare(file).also { programs += it }

    private fun readPredicates(directory: Path) = DaikonTrace.readPredicates(directory)

    private fun copyPredicates(from: Path, to: Path) {
        for (name in listOf("predicates.json", "predicate-support.json")) {
            if (Files.exists(from.resolve(name))) Files.copy(from.resolve(name), to.resolve(name))
        }
    }

    private fun execute(
        program: VerificationProgram,
        inputs: List<InputCase>,
        phase: String,
        specification: Path = original,
    ): List<Observation> {
        val output = root.resolve(phase)
        Files.createDirectories(output)
        val rows = program.observe(inputs, output)
        require(rows.size == inputs.size) {
            "Adapter returned ${rows.size} observations for ${inputs.size} inputs"
        }
        DaikonTrace(subject.id, subject.columns, rows, subject.inputs, subject.bindings)
            .write(
                output,
                subject.metadata +
                    mapOf(
                        "phase" to phase,
                        "sourceSpecification" to specification.toString(),
                        "framework" to options.framework,
                        "testMethod" to options.testMethod,
                    ),
            )
        return rows
    }

    fun run() {
        require(options.testMethod == "differential") {
            "Unsupported test method: ${options.testMethod}"
        }
        require(!Files.exists(root)) { "Choose a fresh output directory: $root" }
        Files.createDirectories(root)
        Files.writeString(
            root.resolve("session.json"),
            DaikonTrace.jsonText(mapOf("options" to options, "subject" to subject)),
        )
        var native = root.resolve("learn")
        try {
            if (options.mode == "differential" || options.suppliedSpecification != null) {
                val specification = options.suppliedSpecification?.let(Path::of) ?: original
                val learning = adapter.learningInputs()
                val cases = learning + generateFreshInputs(learning, options.seed)
                val rows = execute(prepare(specification), cases, "differential", specification)
                check(rows.all { it.matches }) {
                    "Supplied specification differs; see ${root.resolve("differential/differences.jsonl")}"
                }
                return
            }
            val baseline = prepare(original)
            if (options.replayDirectory != null) {
                val from = Path.of(options.replayDirectory)
                val schema = DaikonTrace.readObject(from.resolve("schema.json"))
                require(schema["method"] == subject.id && schema["columns"] == subject.columns) {
                    "Saved observations describe another subject or observation schema"
                }
                val saved = DaikonTrace.read(from)
                val cases = adapter.replayInputs(saved)
                val rows = execute(baseline, cases, "replay")
                native = root.resolve("replay")
                copyPredicates(from, native)
                val conditions =
                    generateCandidateConditions(readPredicates(native), subject.id, subject.inputs)
                writeAssessments(
                    native,
                    conditions,
                    rows,
                    mapOf("changedObservations" to saved.zip(rows).count { (a, b) -> a != b }),
                )
                if (options.repair) refineSpecification(baseline, cases, rows, native)
                return
            }
            require(options.mode == "infer") { "Unsupported mode: ${options.mode}" }
            val jar =
                Path.of(
                    requireNotNull(options.daikonJar) {
                        "Configure a Daikon jar or use differential mode"
                    }
                )
            val learning = adapter.learningInputs()
            val rows = execute(baseline, learning, "learn")
            val traces = listOf("matches.dtrace", "mismatches.dtrace").map { native.resolve(it) }
            runDaikon(jar, traces, native)
            val validation = generateFreshInputs(learning, options.seed)
            val checked = execute(baseline, validation, "validation")
            val output = root.resolve("validation")
            copyPredicates(native, output)
            if (rows.any { !it.matches }) {
                val conditions =
                    generateCandidateConditions(readPredicates(native), subject.id, subject.inputs)
                writeAssessments(native, conditions, rows)
                writeAssessments(output, conditions, checked)
            }
            if (options.repair)
                refineSpecification(baseline, learning + validation, rows + checked, native)
        } catch (error: Throwable) {
            Files.writeString(
                root.resolve("failure.json"),
                DaikonTrace.jsonText(
                    mapOf(
                        "type" to error.javaClass.name,
                        "message" to error.message,
                    )
                ),
            )
            throw error
        } finally {
            try {
                writeVerificationReport(root, native)
            } finally {
                programs.asReversed().forEach { it.close() }
                adapter.close()
            }
        }
    }

    private fun generateFreshInputs(previous: List<InputCase>, seed: Long): List<InputCase> =
        adapter.freshInputs(previous, seed, options.cases).also { generated ->
            require(generated.isNotEmpty()) { "Held-out inputs are required" }
            val saved = previous.map(::inputKey).toSet()
            require(generated.none { inputKey(it) in saved }) {
                "Held-out inputs overlap with previous inputs"
            }
        }

    private fun compareObservations(
        old: List<Observation>,
        updated: List<Observation>,
        conditions: List<Condition>,
    ) =
        mapOf(
            "total" to old.size,
            "differencesBefore" to old.count { !it.matches },
            "differencesAfter" to updated.count { !it.matches },
            "fixed" to old.zip(updated).count { (a, b) -> !a.matches && b.matches },
            "introduced" to old.zip(updated).count { (a, b) -> a.matches && !b.matches },
            "changedOutsideCondition" to
                old.zip(updated).count { (a, b) ->
                    conditions.any { it.test(a.values) == false } && a != b
                },
        )

    private fun refineSpecification(
        baseline: VerificationProgram,
        cases: List<InputCase>,
        before: List<Observation>,
        native: Path,
    ) {
        val directory = root.resolve("refinement")
        Files.createDirectories(directory)
        Files.copy(original, directory.resolve("original.lsl"))
        val attempts = mutableListOf<Map<String, Any?>>()
        fun reject(reason: String): Nothing {
            Files.writeString(
                directory.resolve("refinement.json"),
                DaikonTrace.jsonText(
                    mapOf(
                        "validationStatus" to "not_found",
                        "reason" to reason,
                        "attempts" to attempts,
                    )
                ),
            )
            Files.writeString(
                directory.resolve("refinement.txt"),
                "No validated specification: $reason\n",
            )
            error(reason)
        }
        if (before.all { it.matches }) {
            Files.copy(original, directory.resolve("validated.lsl"))
            Files.writeString(
                directory.resolve("refinement.json"),
                DaikonTrace.jsonText(
                    mapOf(
                        "candidateOrigin" to "unchanged",
                        "validationStatus" to "passed",
                        "reason" to "No differences observed",
                    )
                ),
            )
            Files.writeString(
                directory.resolve("refinement.txt"),
                "No differences observed; original specification copied unchanged.\n",
            )
            return
        }
        val candidates =
            generateCandidateConditions(readPredicates(native), subject.id, subject.inputs)
        val count = before.count { !it.matches }
        val hypothesis =
            candidates
                .map { evaluateConditions(it, before) }
                .filter {
                    it.differences == count &&
                        it.matches == 0 &&
                        it.unknownDifferences == 0 &&
                        it.unknownMatches == 0
                }
                .minByOrNull { it.conditions.size }
                ?: reject("No fully observed condition separates the saved differences")
        val manual = options.candidateSpecification
        val repairs =
            if (manual != null)
                listOf(
                    SpecificationRepair(
                        Files.readString(Path.of(manual)),
                        "manual",
                        "manual",
                        -1,
                        emptyList(),
                    )
                )
            else
                generateSpecificationRepairs(
                    Files.readString(original),
                    subject.owner,
                    subject.function,
                    subject.bindings,
                    hypothesis.conditions,
                    before,
                    resultField = subject.resultField,
                    exceptionField = subject.exceptionField,
                )
        var selected: Pair<SpecificationRepair, VerificationProgram>? = null
        var updated = emptyList<Observation>()
        for ((index, repair) in repairs.withIndex()) {
            val file = directory.resolve("attempt-${index + 1}.lsl")
            Files.writeString(file, repair.text)
            try {
                val program = prepare(file)
                val rows = execute(program, cases, "refinement/attempt-${index + 1}", file)
                val result = compareObservations(before, rows, hypothesis.conditions)
                attempts +=
                    mapOf(
                        "line" to repair.line,
                        "actions" to repair.actions,
                        "guard" to repair.guard,
                        "expression" to repair.expression,
                        "planningEvidence" to program.planningEvidence,
                        "result" to result,
                        "counterexample" to rows.firstOrNull { !it.matches },
                    )
                if (result["differencesAfter"] == 0 && result["changedOutsideCondition"] == 0) {
                    selected = repair to program
                    updated = rows
                    break
                }
            } catch (e: Exception) {
                attempts +=
                    mapOf(
                        "line" to repair.line,
                        "expression" to repair.expression,
                        "failure" to (e.message ?: e.javaClass.name),
                    )
            }
        }
        val (repair, candidate) =
            selected ?: reject("No repair passed the saved cases within ${repairs.size} candidates")
        Files.writeString(directory.resolve("candidate.lsl"), repair.text)
        fun record(
            label: String,
            old: List<Observation>,
            after: List<Observation>,
        ): Map<String, Any> {
            for ((phase, rows) in listOf("before" to old, "after" to after)) {
                val output = directory.resolve("$label/$phase")
                if (!Files.exists(output.resolve("observations.jsonl")))
                    DaikonTrace(subject.id, subject.columns, rows, subject.inputs, subject.bindings)
                        .write(
                            output,
                            subject.metadata + mapOf("phase" to "refinement/$label/$phase"),
                        )
                copyPredicates(native, output)
                writeAssessments(output, candidates, rows)
            }
            return mapOf("dataset" to label) +
                compareObservations(old, after, hypothesis.conditions)
        }
        val saved = record("saved", before, updated)
        // The held-out dataset is evaluated once, after selecting on saved observations.
        val fresh = generateFreshInputs(cases, options.seed + 1)
        val old = execute(baseline, fresh, "refinement/fresh/before")
        val after =
            execute(candidate, fresh, "refinement/fresh/after", directory.resolve("candidate.lsl"))
        val results = listOf(saved, record("fresh", old, after))
        val passed = results.all {
            it["differencesAfter"] == 0 &&
                it["introduced"] == 0 &&
                it["changedOutsideCondition"] == 0
        }
        if (passed)
            Files.copy(directory.resolve("candidate.lsl"), directory.resolve("validated.lsl"))
        Files.writeString(
            directory.resolve("refinement.json"),
            DaikonTrace.jsonText(
                mapOf(
                    "candidateOrigin" to if (manual == null) "automatic" else "manual",
                    "validationStatus" to if (passed) "passed" else "failed",
                    "conditions" to hypothesis.conditions,
                    "guard" to repair.guard,
                    "resultExpression" to repair.expression,
                    "beforeActions" to repair.actions,
                    "specificationLine" to repair.line,
                    "attempts" to attempts,
                    "availableCandidates" to repairs.size,
                    "planningEvidence" to candidate.planningEvidence,
                    "datasets" to results,
                )
            ),
        )
        Files.writeString(
            directory.resolve("refinement.txt"),
            buildString {
                appendLine(
                    "Candidate: ${if (manual == null) "automatic" else "manual"}; validation: ${if (passed) "passed" else "failed"}"
                )
                appendLine("Guard: ${repair.guard}; result: ${repair.expression}")
                appendLine(
                    "Placement: before ${repair.actions} at LibSL line ${repair.line}; tried ${attempts.size}/${repairs.size}"
                )
                results.forEach { appendLine(it) }
            },
        )
        check(passed) { "Candidate failed held-out checks; see $directory" }
    }

    /** CLI used by Gradle; the adapter can execute any language or external framework. */
    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            require(args.size == 1) { "Usage: VerificationSession <configuration.json>" }
            val config = DaikonTrace.readObject(Path.of(args[0]))
            fun text(name: String) = config[name] as? String
            val options =
                VerificationOptions(
                    sourceSpecification = requireNotNull(text("sourceSpecification")),
                    outputDirectory = requireNotNull(text("outputDirectory")),
                    adapterClass = requireNotNull(text("adapterClass")),
                    adapterConfiguration = text("adapterConfiguration"),
                    mode = text("mode") ?: "infer",
                    daikonJar = text("daikonJar"),
                    replayDirectory = text("replayDirectory"),
                    suppliedSpecification = text("suppliedSpecification"),
                    candidateSpecification = text("candidateSpecification"),
                    seed = (config["seed"] as? Number)?.toLong() ?: 1927,
                    cases = (config["cases"] as? Number)?.toInt() ?: 200,
                    repair = config["repair"] as? Boolean ?: true,
                    coverage = config["coverage"] as? Boolean ?: true,
                    framework = text("framework") ?: "direct",
                    testMethod = text("testMethod") ?: "differential",
                )
            val type = Class.forName(options.adapterClass)
            require(VerificationAdapter::class.java.isAssignableFrom(type)) {
                "Adapter must implement VerificationAdapter"
            }
            val adapter =
                type.getConstructor(VerificationOptions::class.java).newInstance(options)
                    as VerificationAdapter
            VerificationSession(adapter, options).run()
        }
    }
}
