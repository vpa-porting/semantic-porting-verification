package ru.vpa.porting.verification

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

/** An index of actual artifacts. A replay explicitly distinguishes reused predicates from a Daikon run. */
fun writeVerificationReport(directory: Path, daikon: Path) {
    fun relative(file: Path) = directory.toAbsolutePath().normalize()
        .relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/')
    val differences = Files.walk(directory).use { paths ->
        paths.filter { it.fileName.toString() == "differences.jsonl" }.sorted().toList()
    }
    Files.writeString(directory.resolve("report.md"), buildString {
        fun link(file: Path) { appendLine("- [${relative(file)}](${relative(file)})") }
        appendLine("# Specification verification\n")
        for (name in listOf("session.json", "failure.json")) {
            val file = directory.resolve(name)
            if (Files.exists(file)) link(file)
        }
        appendLine()
        appendLine("## 1. Inputs with different outcomes\n")
        appendLine("Every JSONL entry contains the inputs and both results/exception classes. All differences are saved.\n")
        for (file in differences) {
            val count = Files.lines(file).use { it.count() }
            appendLine("- [${relative(file)}](${relative(file)}): $count differences")
            val coverage = file.resolveSibling("coverage.json")
            if (Files.exists(coverage)) link(coverage)
        }
        appendLine("\n## 2. Exact input passed to Daikon\n")
        val command = daikon.resolve("command.json")
        if (Files.exists(command)) {
            link(command)
            for (arg in JsonParser.parseString(Files.readString(command)).asJsonArray) {
                if (arg.asString.endsWith(".dtrace")) link(Path.of(arg.asString))
            }
        } else appendLine("Daikon was not run for this dataset. Existing predicates, if present, are reused.")
        appendLine("\n## 3. Daikon output\n")
        for (name in listOf("daikon.txt", "result.inv.gz", "predicates.json")) {
            val file = daikon.resolve(name)
            if (Files.exists(file)) link(file)
        }
        appendLine(when {
            Files.exists(daikon.resolve("daikon.txt")) ->
                "\nRaw output is in daikon.txt; predicates.json contains native invariants read through the API."
            Files.exists(daikon.resolve("predicates.json")) ->
                "\nThe native predicates in predicates.json were reused from the earlier run."
            else -> "\nNo Daikon output is available for this dataset."
        })
        appendLine("\n## 4. Complete source specification and validation\n")
        val repair = directory.resolve("refinement")
        if (Files.exists(repair.resolve("refinement.json"))) {
            val result = JsonParser.parseString(Files.readString(repair.resolve("refinement.json"))).asJsonObject
            appendLine("Candidate origin: ${result["candidateOrigin"] ?: "unavailable"}; validation: ${result["validationStatus"]}.\n")
            appendLine("Validation concerns the recorded and held-out test inputs. validated.lsl is exported only after successful checks.\n")
            for (name in listOf("original.lsl", "candidate.lsl", "validated.lsl", "refinement.json", "refinement.txt")) {
                val file = repair.resolve(name)
                if (Files.exists(file)) link(file)
            }
            appendLine("\nOur composed condition and the validation results:\n")
            appendLine("```text\n${Files.readString(repair.resolve("refinement.txt"))}```")
        } else appendLine("No completed specification refinement. Differential-only checks and checks with repair disabled do not synthesize a specification; execution failures are recorded in failure.json.")
    })
    println("Open verification report: ${directory.resolve("report.md")}")
}
