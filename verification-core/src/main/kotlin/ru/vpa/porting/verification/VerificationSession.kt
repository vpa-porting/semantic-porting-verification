package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path

/** The visible research pipeline. Platform execution and refinement details live separately. */
class VerificationSession(
    private val adapter: VerificationAdapter,
    private val options: VerificationOptions,
) {
    fun run(): VerificationResult {
        // 1. Load the source/target models through the platform adapter.
        adapter.loadSpecifications(specification = Path.of(options.sourceSpecification))
        val execution = VerificationExecution(adapter = adapter, options = options)
        execution.start()
        return execution.use {
            try {
                val specification =
                    options.suppliedSpecification?.let(Path::of) ?: execution.original
                // 2. Generate and compile the original and migrated test classes.
                val program = execution.prepare(specification = specification)
                // 3. Run the configured fuzzing engine (Jazzer for JVM), or replay saved inputs.
                val rows =
                    if (options.replayDirectory == null) {
                        execution.test(
                            program = program,
                            previous = emptyList(),
                            seed = options.seed,
                            phase =
                                if (
                                    options.mode == "differential" ||
                                        options.suppliedSpecification != null
                                )
                                    "differential"
                                else "learn",
                            specification = specification,
                        )
                    } else replay(execution = execution, program = program)
                // 4. Collect both successful and failing observations.
                val (matches, mismatches) = rows.partition { it.matches }
                println("Observed inputs: ${matches.size} match, ${mismatches.size} differ")
                if (options.mode == "differential" || options.suppliedSpecification != null) {
                    return@use execution.finish(
                        before = rows,
                        refinement =
                            if (options.suppliedSpecification == null) RefinementStatus.DISABLED
                            else RefinementStatus.SUPPLIED,
                    )
                }
                require(options.mode == "infer") { "Unsupported mode: ${options.mode}" }
                // 5. Pass labeled observations to Daikon, obtain and assess its predicates.
                val predicates = inferPredicates(execution = execution)
                val previous = adapter.replayInputs(rows = rows)
                val checked =
                    if (options.replayDirectory == null)
                        execution.test(
                            program = program,
                            previous = previous,
                            seed = options.seed + 1,
                            phase = "validation",
                        )
                    else emptyList()
                val candidates =
                    generateCandidateConditions(
                        predicates = predicates,
                        method = execution.subject.id,
                        inputs = execution.subject.inputs,
                    )
                writeAssessments(
                    directory = execution.analysisDirectory,
                    candidates = candidates,
                    rows = rows,
                )
                if (checked.isNotEmpty())
                    writeAssessments(
                        directory = execution.root.resolve("validation"),
                        candidates = candidates,
                        rows = checked,
                    )
                val allRows = rows + checked
                execution.writeSpecificationNotes(rows = allRows, predicates = predicates)
                // 6. TODO: SEPARATE SMT PREDICATE VERIFICATION BEFORE REFINEMENT.
                // Build formulas in the selected semantic-action context; check reachability,
                // redundancy and action preconditions; obtain distinguishing witnesses.
                // Save SAT/UNSAT/UNKNOWN, formulas and witnesses; never equate model SAT with
                // truth about the original black box. The migration-plan check is not this step.
                if (!options.repair && options.candidateSpecification == null)
                    return@use execution.finish(before = allRows)
                val refinement = SpecificationRefinement(execution = execution)
                // 7. Generate complete candidate specifications from the inferred predicates.
                val proposal =
                    refinement.generate(before = allRows, predicates = predicates)
                        ?: return@use execution.finish(
                            before = allRows,
                            refinement = refinement.status,
                        )
                // 8. Replan, compile and differentially validate saved and held-out inputs.
                val after =
                    refinement.verify(baseline = program, before = allRows, proposal = proposal)
                execution.finish(
                    before = allRows,
                    after = after?.rows,
                    refinement = refinement.status,
                )
            } catch (error: Throwable) {
                execution.recordFailure(error = error)
                throw error
            } finally {
                // 9. Write the final report, including failures and all produced artifacts.
                execution.writeReport()
            }
        }
    }

    private fun replay(
        execution: VerificationExecution,
        program: VerificationProgram,
    ): List<Observation> {
        val from = Path.of(requireNotNull(options.replayDirectory))
        val schema = DaikonTrace.readObject(file = from.resolve("schema.json"))
        require(
            schema["method"] == execution.subject.id &&
                schema["columns"] == execution.subject.columns
        ) {
            "Saved observations describe another subject or observation schema"
        }
        val saved = DaikonTrace.read(directory = from)
        val rows =
            execution.execute(
                program = program,
                inputs = adapter.replayInputs(rows = saved),
                phase = "replay",
            )
        execution.analysisDirectory = execution.root.resolve("replay")
        execution.copyPredicates(from = from, to = execution.analysisDirectory)
        Files.writeString(
            execution.analysisDirectory.resolve("replay.json"),
            DaikonTrace.jsonText(
                value = mapOf("changedObservations" to saved.zip(rows).count { (a, b) -> a != b })
            ),
        )
        return rows
    }

    private fun inferPredicates(execution: VerificationExecution): List<Predicate> {
        val directory = execution.analysisDirectory
        if (options.replayDirectory == null) {
            val jar =
                Path.of(
                    requireNotNull(options.daikonJar) {
                        "Configure a Daikon jar or use differential mode"
                    }
                )
            runDaikon(
                jar = jar,
                traces = listOf("matches.dtrace", "mismatches.dtrace").map(directory::resolve),
                directory = directory,
            )
        }
        return DaikonTrace.readPredicates(directory = directory)
    }

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            require(args.size == 1) { "Usage: VerificationSession <configuration.json>" }
            val options =
                DaikonTrace.readJson(
                    text = Files.readString(Path.of(args.single())),
                    type = VerificationOptions::class.java,
                )
            val type = Class.forName(options.adapterClass)
            require(VerificationAdapter::class.java.isAssignableFrom(type)) {
                "Adapter must implement VerificationAdapter"
            }
            val adapter =
                type.getConstructor(VerificationOptions::class.java).newInstance(options)
                    as VerificationAdapter
            val result = VerificationSession(adapter = adapter, options = options).run()
            check(result.status == VerificationStatus.PASSED) {
                "${result.status}; see ${options.outputDirectory}/report.md"
            }
        }
    }
}
