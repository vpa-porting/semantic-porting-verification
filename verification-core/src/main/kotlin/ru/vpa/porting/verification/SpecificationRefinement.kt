package ru.vpa.porting.verification

import java.nio.file.Files

internal data class RefinementProposal(
    val conditions: List<Condition>,
    val candidates: List<SpecificationRepair>,
)

internal data class RefinementValidation(val rows: List<Observation>, val validated: Boolean)

/**
 * Generates candidates without tests, then selects on saved cases and validates once on held-out
 * cases.
 */
internal class SpecificationRefinement(private val execution: VerificationExecution) {
    private val adapter = execution.adapter
    private val options = execution.options
    private val subject = execution.subject
    private val directory = execution.root.resolve("refinement")
    var status = RefinementStatus.INCOMPLETE
        private set

    fun generate(before: List<Observation>, predicates: List<Predicate>): RefinementProposal? {
        Files.createDirectories(directory)
        Files.copy(execution.original, directory.resolve("original.lsl"))
        options.candidateSpecification?.let { file ->
            return RefinementProposal(
                conditions = emptyList(),
                candidates =
                    listOf(
                        SpecificationRepair(
                            text = Files.readString(java.nio.file.Path.of(file)),
                            guard = "manual",
                            expression = "manual",
                            line = -1,
                            actions = emptyList(),
                        )
                    ),
            )
        }
        if (before.all { it.matches })
            return RefinementProposal(conditions = emptyList(), candidates = emptyList())
        val conditions =
            generateCandidateConditions(
                    predicates = predicates,
                    method = subject.id,
                    inputs = subject.inputs,
                )
                .filter { conditions ->
                    conditions.all {
                        it.variable in subject.bindings &&
                            (it.otherVariable == null || it.otherVariable in subject.bindings)
                    }
                }
                .map { evaluateConditions(conditions = it, rows = before) }
                .filter {
                    it.differences == before.count { row -> !row.matches } &&
                        it.matches == 0 &&
                        it.unknownDifferences == 0 &&
                        it.unknownMatches == 0
                }
                .minByOrNull { it.conditions.size }
                ?.conditions
                ?: return reject(
                    status = RefinementStatus.NO_SEPARATOR,
                    reason =
                        "No fully observed condition with LibSL bindings separates the saved differences",
                )
        val candidates =
            generateSpecificationRepairs(
                source = Files.readString(execution.original),
                owner = subject.owner,
                function = subject.function,
                bindings = subject.bindings,
                conditions = conditions,
                rows = before,
                resultField = subject.resultField,
                exceptionField = subject.exceptionField,
                parameterNames = subject.parameterNames,
            )
        if (candidates.isEmpty())
            return reject(
                status = RefinementStatus.NO_LEGAL_CANDIDATE,
                reason =
                    "No in-scope expression and semantic-action location can realize the inferred condition",
            )
        return RefinementProposal(conditions = conditions, candidates = candidates)
    }

    fun verify(
        baseline: VerificationProgram,
        before: List<Observation>,
        proposal: RefinementProposal,
    ): RefinementValidation? {
        if (before.all { it.matches } && proposal.candidates.isEmpty()) {
            Files.copy(execution.original, directory.resolve("validated.lsl"))
            writeResult(
                status = RefinementStatus.UNCHANGED,
                result = mapOf("candidateOrigin" to "unchanged"),
                description = "No differences observed; original specification copied unchanged.",
            )
            return RefinementValidation(rows = before, validated = true)
        }
        val cases = adapter.replayInputs(rows = before)
        val attempts = mutableListOf<Map<String, Any?>>()
        for ((index, repair) in proposal.candidates.withIndex()) {
            val file = directory.resolve("attempt-${index + 1}.lsl")
            Files.writeString(file, repair.text)
            val candidate =
                try {
                    execution.prepare(specification = file)
                } catch (error: Exception) {
                    attempts +=
                        mapOf(
                            "line" to repair.line,
                            "status" to
                                if (error is VerificationCompilationException)
                                    RefinementStatus.CANDIDATE_COMPILE_ERROR
                                else RefinementStatus.CANDIDATE_PREPARATION_ERROR,
                            "failure" to error.message,
                        )
                    continue
                }
            val after =
                execution.execute(
                    program = candidate,
                    inputs = cases,
                    phase = "refinement/attempt-${index + 1}",
                    specification = file,
                )
            val saved = compare(before = before, after = after, conditions = proposal.conditions)
            attempts +=
                mapOf(
                    "line" to repair.line,
                    "actions" to repair.actions,
                    "guard" to repair.guard,
                    "expression" to repair.expression,
                    "planningEvidence" to candidate.planningEvidence,
                    "result" to saved,
                    "counterexample" to after.firstOrNull { !it.matches },
                )
            if (saved["differencesAfter"] != 0 || saved["changedOutsideCondition"] != 0) continue
            Files.writeString(directory.resolve("candidate.lsl"), repair.text)
            execution.save(rows = before, phase = "refinement/saved/before")
            execution.save(rows = after, phase = "refinement/saved/after", specification = file)
            // No held-out observation influences candidate selection or causes another candidate to
            // be tried.
            val freshBefore =
                execution.test(
                    program = baseline,
                    previous = cases,
                    seed = options.seed + 2,
                    phase = "refinement/fresh/before",
                )
            val freshAfter =
                execution.execute(
                    program = candidate,
                    inputs = adapter.replayInputs(rows = freshBefore),
                    phase = "refinement/fresh/after",
                    specification = file,
                )
            val fresh =
                compare(before = freshBefore, after = freshAfter, conditions = proposal.conditions)
            val heldOutPassed =
                freshAfter.all { it.matches } && fresh["changedOutsideCondition"] == 0
            // Rebuild the complete exported candidate and fuzz it independently. Its failures
            // never feed another proposal; saved and previous held-out inputs are excluded.
            val finalRows =
                if (heldOutPassed)
                    execution.test(
                        program =
                            execution.prepare(specification = directory.resolve("candidate.lsl")),
                        previous = cases + adapter.replayInputs(rows = freshBefore),
                        seed = options.seed + 3,
                        phase = "refinement/differential",
                        specification = directory.resolve("candidate.lsl"),
                    )
                else freshAfter
            val results =
                listOf(mapOf("dataset" to "saved") + saved, mapOf("dataset" to "fresh") + fresh)
            val passed =
                finalRows.all { it.matches } &&
                    results.all {
                        it["differencesAfter"] == 0 &&
                            it["introduced"] == 0 &&
                            it["changedOutsideCondition"] == 0
                    }
            if (passed)
                Files.copy(directory.resolve("candidate.lsl"), directory.resolve("validated.lsl"))
            writeResult(
                status =
                    if (passed) RefinementStatus.VALIDATED else RefinementStatus.VALIDATION_FAILED,
                result =
                    mapOf(
                        "candidateOrigin" to
                            if (options.candidateSpecification == null) "automatic" else "manual",
                        "conditions" to proposal.conditions,
                        "guard" to repair.guard,
                        "resultExpression" to repair.expression,
                        "beforeActions" to repair.actions,
                        "specificationLine" to repair.line,
                        "attempts" to attempts,
                        "availableCandidates" to proposal.candidates.size,
                        "planningEvidence" to candidate.planningEvidence,
                        "datasets" to results,
                        "finalDifferential" to
                            mapOf(
                                "total" to finalRows.size,
                                "differences" to finalRows.count { !it.matches },
                                "executed" to heldOutPassed,
                            ),
                    ),
                description =
                    "Guard: ${repair.guard}; result: ${repair.expression}\nPlacement: before ${repair.actions} at LibSL line ${repair.line}\n${results.joinToString("\n")}\nFinal differential: ${finalRows.size} inputs, ${finalRows.count { !it.matches }} differences; executed: $heldOutPassed",
            )
            return RefinementValidation(rows = finalRows, validated = passed)
        }
        val status =
            when {
                attempts.any { "result" in it } -> RefinementStatus.CANDIDATE_REJECTED
                attempts.any { it["status"] == RefinementStatus.CANDIDATE_COMPILE_ERROR } ->
                    RefinementStatus.CANDIDATE_COMPILE_ERROR
                else -> RefinementStatus.CANDIDATE_PREPARATION_ERROR
            }
        return reject(
            status = status,
            reason = "No candidate passed preparation and the saved cases; see attempts",
            attempts = attempts,
        )
    }

    private fun compare(
        before: List<Observation>,
        after: List<Observation>,
        conditions: List<Condition>,
    ): Map<String, Int> =
        mapOf(
            "total" to before.size,
            "differencesBefore" to before.count { !it.matches },
            "differencesAfter" to after.count { !it.matches },
            "fixed" to before.zip(after).count { (a, b) -> !a.matches && b.matches },
            "introduced" to before.zip(after).count { (a, b) -> a.matches && !b.matches },
            "changedOutsideCondition" to
                before.zip(after).count { (a, b) ->
                    conditions.any { it.test(values = a.values) == false } && a != b
                },
        )

    private fun reject(
        status: RefinementStatus,
        reason: String,
        attempts: List<Map<String, Any?>> = emptyList(),
    ): Nothing? {
        writeResult(
            status = status,
            result =
                mapOf(
                    "reason" to reason,
                    "attempts" to attempts,
                ),
            description = "No validated specification: $reason",
        )
        return null
    }

    private fun writeResult(
        status: RefinementStatus,
        result: Map<String, Any?>,
        description: String,
    ) {
        this.status = status
        Files.writeString(
            directory.resolve("refinement.json"),
            DaikonTrace.jsonText(value = result + mapOf("validationStatus" to status)),
        )
        Files.writeString(directory.resolve("refinement.txt"), description + "\n")
        println("Refinement: $status; $description")
    }
}
