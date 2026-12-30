package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path

/**
 * An index of actual artifacts. A replay explicitly distinguishes reused predicates from a Daikon
 * run.
 */
fun writeVerificationReport(directory: Path, daikon: Path) {
    fun relative(file: Path) =
        directory
            .toAbsolutePath()
            .normalize()
            .relativize(file.toAbsolutePath().normalize())
            .toString()
            .replace('\\', '/')
    val differences =
        Files.walk(directory).use { paths ->
            paths.filter { it.fileName.toString() == "differences.jsonl" }.sorted().toList()
        }
    Files.writeString(
        directory.resolve("report.md"),
        buildString {
            fun link(file: Path) {
                appendLine("- [${relative(file)}](${relative(file)})")
            }
            appendLine("# Specification verification\n")
            val resultFile = directory.resolve("result.json")
            if (Files.exists(resultFile)) {
                val result = DaikonTrace.readObject(file = resultFile)
                appendLine(
                    "Result: **${result["status"]}**. Differences before: ${result["differencesBefore"]}; after: ${result["differencesAfter"] ?: "no accepted candidate"}. Refinement: **${result["refinement"]}**.\n"
                )
            }
            for (name in listOf("result.json", "session.json", "method.json", "failure.json")) {
                val file = directory.resolve(name)
                if (Files.exists(file)) link(file)
            }
            appendLine()
            appendLine("## 1. Inputs with different outcomes\n")
            appendLine(
                "Every JSONL entry contains the inputs and both results/exception classes. All differences are saved.\n"
            )
            for (file in differences) {
                val count = Files.lines(file).use { it.count() }
                appendLine("- [${relative(file)}](${relative(file)}): $count differences")
                val coverage = file.resolveSibling("coverage.json")
                if (Files.exists(coverage)) link(coverage)
                for (name in
                    listOf(
                        "jazzer.json",
                        "jazzer-config.json",
                        "jazzer-command.json",
                        "jazzer.log",
                        "jazzer-coverage.txt",
                        "jazzer-observations.jsonl",
                        "replay.json",
                    )) {
                    val artifact = file.resolveSibling(name)
                    if (Files.exists(artifact)) link(artifact)
                }
            }
            appendLine("\n## 2. Exact input passed to Daikon\n")
            val command = daikon.resolve("command.json")
            if (Files.exists(command)) {
                link(command)
                for (arg in
                    DaikonTrace.readJson(Files.readString(command), Array<String>::class.java)) {
                    if (arg.endsWith(".dtrace")) link(Path.of(arg))
                }
            } else
                appendLine(
                    "Daikon was not run for this dataset. Existing predicates, if present, are reused."
                )
            appendLine("\n## 3. Daikon output\n")
            for (name in
                listOf(
                    "daikon.txt",
                    "result.inv.gz",
                    "predicates.json",
                    "predicate-support.json",
                )) {
                val file = daikon.resolve(name)
                if (Files.exists(file)) link(file)
            }
            appendLine(
                when {
                    Files.exists(daikon.resolve("daikon.txt")) ->
                        "\nRaw output is in daikon.txt; predicates.json contains native invariants read through the API."
                    Files.exists(daikon.resolve("predicates.json")) ->
                        "\nThe native predicates in predicates.json were reused from the earlier run."
                    else -> "\nNo Daikon output is available for this dataset."
                }
            )
            if (Files.exists(daikon.resolve("predicates.json"))) {
                val predicates = DaikonTrace.readPredicates(daikon)
                val unsupported = predicates.filter { it.condition == null }
                appendLine(
                    "\nStructured conditions: ${predicates.size - unsupported.size}/${predicates.size} observed invariant instances."
                )
                appendLine(
                    "${unsupported.size} unconverted instances are retained in the raw export. They are not used as specification guards. Class-by-class limitations are in predicate-support.json."
                )
                val assessment = daikon.resolve("evaluation.txt")
                if (Files.exists(assessment)) {
                    appendLine(
                        "\nInput conditions associated with differences (observed correlations, not proven causes):\n"
                    )
                    link(daikon.resolve("evaluation.json"))
                    appendLine("```text")
                    Files.readAllLines(assessment).take(7).forEach { appendLine(it) }
                    appendLine("```")
                }
            }
            appendLine("\n## 4. Complete source specification and validation\n")
            val annotated = directory.resolve("annotated.lsl")
            if (Files.exists(annotated)) {
                appendLine(
                    "Source copy with method-local review comments. These hypotheses do not modify behavior or establish a successful refinement.\n"
                )
                link(annotated)
                appendLine()
            }
            val repair = directory.resolve("refinement")
            if (Files.exists(repair.resolve("refinement.json"))) {
                val result = DaikonTrace.readObject(repair.resolve("refinement.json"))
                appendLine(
                    "Candidate origin: ${result["candidateOrigin"] ?: "unavailable"}; validation: **${result["validationStatus"]}**.\n"
                )
                result["reason"]?.let { appendLine("Reason: $it\n") }
                val unmapped = result["unmappedExceptionTypes"] as? List<*>
                if (!unmapped.isNullOrEmpty())
                    appendLine(
                        "Source exception types without an available terminal action: ${unmapped.joinToString()}.\n"
                    )
                val errors =
                    (result["attempts"] as? List<*>)
                        ?.filterIsInstance<Map<*, *>>()
                        ?.filter { it["failure"] != null }
                        .orEmpty()
                if (errors.isNotEmpty())
                    appendLine(
                        "Candidate errors: ${errors.groupingBy { it["status"] }.eachCount()}. Full compiler/planner messages: refinement.json.\n"
                    )
                appendLine(
                    "Validation concerns the recorded and held-out test inputs. validated.lsl is exported only after successful checks.\n"
                )
                for (name in
                    listOf(
                        "original.lsl",
                        "candidate.lsl",
                        "validated.lsl",
                        "refinement.json",
                        "refinement.txt",
                    )) {
                    val file = repair.resolve(name)
                    if (Files.exists(file)) link(file)
                }
                appendLine("\nOur composed condition and the validation results:\n")
                appendLine("```text\n${Files.readString(repair.resolve("refinement.txt"))}```")
            } else
                appendLine(
                    "No updated specification was validated. See the result above; disabled refinement and execution errors do not establish equivalence."
                )
        },
    )
    println("Open verification report: ${directory.resolve("report.md")}")
}
