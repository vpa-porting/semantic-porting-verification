package ru.vpa.porting.verification

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.Token
import org.jetbrains.research.libsl.LibSLLexer
import org.jetbrains.research.libsl.LibSLParser
import org.junit.jupiter.api.Test

class SpecificationRepairTest {
    @Test
    fun `review comments locate the right overload and preserve all executable tokens`() {
        val source =
            """
            libsl "1.0.0"; library Example version "1";
            // Keep Unicode offsets 🧪 and original comments.
            type Example {}
            automaton Example: Example {
                fun choose(value: string): string { result = value; }
                fun choose(other: int32): int32 { result = other; }
            }
            """
                .trimIndent()
        val subject =
            VerificationSubject(
                id = "method",
                owner = "Example",
                function = "choose",
                columns = emptyMap(),
                inputs = emptySet(),
                bindings = emptyMap(),
                parameterNames = listOf("other"),
            )
        val notes =
            listOf("Verification review: method", "native\nresult = 99;\r*/\u2028\u2029\ud800")
        val annotated = annotateSpecification(source = source, subject = subject, notes = notes)
        assertTrue(
            annotated.indexOf("fun choose(value:") < annotated.indexOf("Verification review")
        )
        assertTrue(
            annotated.indexOf("Verification review") < annotated.indexOf("fun choose(other:")
        )
        fun tokens(text: String): List<Pair<Int, String>> {
            val stream = CommonTokenStream(LibSLLexer(CharStreams.fromString(text)))
            val parser = LibSLParser(stream)
            parser.file()
            assertEquals(0, parser.numberOfSyntaxErrors)
            stream.fill()
            return stream.tokens
                .filter { it.channel == Token.DEFAULT_CHANNEL }
                .map { it.type to it.text }
        }
        assertEquals(tokens(text = source), tokens(text = annotated))
        val file = Files.createTempFile("annotated", ".lsl")
        Files.writeString(file, annotated)
        assertEquals(annotated, Files.readString(file))
        val ambiguous =
            annotateSpecification(
                source = source,
                subject = subject.copy(parameterNames = emptyList()),
                notes = notes,
            )
        assertTrue(ambiguous.startsWith("// Method location is ambiguous"))
        assertEquals(tokens(text = source), tokens(text = ambiguous))
    }

    @Test
    fun `exception entry guards use exact model bindings and preserve the complete old body`() {
        val source =
            """
            libsl "1.0.0"; library Example version "1";
            // Unicode offsets 🧪
            annotation Terminal();
            @Terminal define action REJECT_INPUT();
            define action KEEP(s: string): string;
            type Example {}
            automaton Example: Example {
                fun choose(value: string): string {
                    var saved: string = action KEEP(value);
                    result = saved;
                }
                fun choose(other: int32): int32 { result = other; }
            }
            """
                .trimIndent()
        val conditions =
            listOf(Condition(variable = "value_is_null", operator = "==", constant = true))
        val rows =
            listOf(false, true).map { matches ->
                Observation(
                    matches = matches,
                    values =
                        mapOf(
                            "value_is_null" to true,
                            "source_exception" to "example.InputRejected",
                        ),
                )
            }
        fun repairs(actions: Map<String, List<String>>, observations: List<Observation> = rows) =
            generateSpecificationRepairs(
                source = source,
                owner = "Example",
                function = "choose",
                parameterNames = listOf("value"),
                bindings = mapOf("value_is_null" to "value == null"),
                conditions = conditions,
                rows = observations,
                exceptionActions = actions,
            )
        val repair =
            repairs(actions = mapOf("example.InputRejected" to listOf("REJECT_INPUT"))).single()
        assertTrue(
            repair.text.lastIndexOf("action REJECT_INPUT();") < repair.text.indexOf("var saved:")
        )
        assertTrue("} else {" in repair.text)
        assertTrue("var saved: string = action KEEP(value);" in repair.text)
        assertTrue("result = saved;" in repair.text)
        assertTrue("fun choose(other: int32): int32 { result = other; }" in repair.text)
        assertEquals(conditions, repair.conditions)
        assertTrue(repairs(actions = emptyMap()).isEmpty())
        assertTrue(
            repairs(actions = mapOf("another.InputRejected" to listOf("REJECT_INPUT"))).isEmpty()
        )
        assertTrue(
            repairs(
                    actions = mapOf("example.InputRejected" to listOf("REJECT_INPUT")),
                    observations =
                        rows +
                            rows
                                .first()
                                .copy(values = rows.first().values + ("source_exception" to "")),
                )
                .isEmpty()
        )
    }

    @Test
    fun `result expressions cannot move before initialization or into sibling and outer blocks`() {
        val source =
            """
            libsl "1.0.0"; library Example version "1";
            define action VALUE(n: int32): string;
            define action KEEP(s: string): string;
            type Example {}
            automaton Example: Example {
                fun choose(flag: bool, count: int32): string {
                    var outer: string = action VALUE(count);
                    if (flag) {
                        var leftOnly: string = action VALUE(count);
                        result = action KEEP(leftOnly);
                    } else {
                        var rightOnly: string = action VALUE(count);
                        result = action KEEP(rightOnly);
                    }
                    result = action KEEP(outer);
                }
            }
            """
                .trimIndent()
        val repairs =
            generateSpecificationRepairs(
                source = source,
                owner = "Example",
                function = "choose",
                bindings = mapOf("limit" to "count"),
                conditions = guard,
                rows = listOf(row("a", "one"), row("b", "two")),
                limit = 100,
            )
        for (name in listOf("leftOnly", "rightOnly")) {
            val copies = repairs.filter { it.expression == "action KEEP($name)" }
            assertEquals(1, copies.size)
            assertEquals(
                source.lines().indexOfFirst { "result = action KEEP($name);" in it } + 1,
                copies.single().line,
            )
        }
        val outer = repairs.filter { it.expression == "action KEEP(outer)" }
        assertTrue(outer.isNotEmpty())
        assertTrue(outer.all { it.line > source.lines().indexOfFirst { "var outer:" in it } + 1 })
        val unknownGuard =
            generateSpecificationRepairs(
                source = source,
                owner = "Example",
                function = "choose",
                bindings = mapOf("limit" to "leftOnly"),
                conditions = guard,
                rows = listOf(row("a", "one")),
            )
        assertTrue(unknownGuard.isEmpty())
        val shadowed =
            source.replace(
                "result = action KEEP(rightOnly);",
                "var count: int32 = 10;\n                    result = action VALUE(count);",
            )
        val shadowRepairs =
            generateSpecificationRepairs(
                source = shadowed,
                owner = "Example",
                function = "choose",
                bindings = mapOf("limit" to "count"),
                conditions = guard,
                rows = listOf(row("a", "one"), row("b", "two")),
                limit = 100,
            )
        assertTrue(shadowRepairs.none { it.expression == "action VALUE(count)" })
    }

    @Test
    fun `missing separators and failed compilation have explicit different statuses`() {
        val directory = Files.createTempDirectory("refinement-diagnostics")
        val source = directory.resolve("source.lsl")
        Files.writeString(
            source,
            """
            libsl "1.0.0"; library Example version "1";
            define action VALUE(n: int32): int32;
            type Example {}
            automaton Example: Example { fun choose(count: int32): int32 { result = action VALUE(count); } }
            """
                .trimIndent(),
        )
        val adapter =
            object : VerificationAdapter {
                override val subject =
                    VerificationSubject(
                        id = "fixture",
                        owner = "Example",
                        function = "choose",
                        columns = mapOf("limit" to "int"),
                        inputs = setOf("limit"),
                        bindings = mapOf("limit" to "count"),
                    )

                override fun replayInputs(rows: List<Observation>) = rows.map {
                    mapOf("limit" to it.values.getValue("limit"))
                }

                override fun prepare(specification: Path): VerificationProgram =
                    throw VerificationCompilationException(
                        message = "fixture compiler rejected candidate"
                    )
            }
        val before = listOf(row(input = 1, result = 0))
        fun execution(name: String) =
            VerificationExecution(
                    adapter = adapter,
                    options =
                        VerificationOptions(
                            sourceSpecification = source.toString(),
                            outputDirectory = directory.resolve(name).toString(),
                        ),
                )
                .also { it.start() }
        val missing = SpecificationRefinement(execution = execution(name = "missing"))
        assertEquals(null, missing.generate(before = before, predicates = emptyList()))
        assertEquals(RefinementStatus.NO_SEPARATOR, missing.status)
        val unmapped = SpecificationRefinement(execution = execution(name = "unmapped"))
        assertEquals(
            null,
            unmapped.generate(
                before =
                    before.map {
                        it.copy(
                            values = it.values + ("source_exception" to "example.UnmodeledFailure")
                        )
                    },
                predicates =
                    listOf(
                        Predicate(
                            programPoint = "fixture.mismatches:::POINT",
                            condition = guard.single(),
                        )
                    ),
            ),
        )
        assertEquals(RefinementStatus.NO_LEGAL_CANDIDATE, unmapped.status)
        assertTrue(
            "example.UnmodeledFailure" in
                Files.readString(directory.resolve("unmapped/refinement/refinement.json"))
        )
        val failedExecution = execution(name = "failed")
        val refinement = SpecificationRefinement(execution = failedExecution)
        val proposal =
            requireNotNull(
                refinement.generate(
                    before = before,
                    predicates =
                        listOf(
                            Predicate(
                                programPoint = "fixture.mismatches:::POINT",
                                condition = guard.single(),
                            )
                        ),
                )
            )
        val unused =
            object : VerificationProgram {
                override fun test(
                    previous: List<InputCase>,
                    seed: Long,
                    runs: Int,
                    directory: Path,
                ): List<Observation> = error("Must not fuzz an uncompiled candidate")

                override fun observe(inputs: List<InputCase>, directory: Path): List<Observation> =
                    error("Must not execute an uncompiled candidate")
            }
        assertEquals(
            null,
            refinement.verify(baseline = unused, before = before, proposal = proposal),
        )
        assertEquals(RefinementStatus.CANDIDATE_COMPILE_ERROR, refinement.status)
        val result = failedExecution.finish(before = before, refinement = refinement.status)
        assertEquals(VerificationStatus.ERROR, result.status)
        failedExecution.writeReport()
        val report = Files.readString(directory.resolve("failed/report.md"))
        assertTrue("CANDIDATE_COMPILE_ERROR" in report)
        val details = Files.readString(directory.resolve("failed/refinement/refinement.json"))
        assertTrue("fixture compiler rejected candidate" in details)
        assertTrue(!Files.exists(directory.resolve("failed/refinement/validated.lsl")))
    }

    @Test
    fun `rebuilt candidate must pass independent differential fuzzing before export`() {
        for ((exceptional, introduceFailure) in
            listOf(false to false, false to true, true to false, true to true)) {
            val directory = Files.createTempDirectory("final-differential")
            val source = directory.resolve("source.lsl")
            Files.writeString(
                source,
                """
                libsl "1.0.0"; library Example version "1";
                define action VALUE(n: int32): int32;
                annotation Terminal();
                @Terminal define action REJECT_INPUT();
                type Example {}
                automaton Example: Example {
                    fun choose(count: int32): int32 { result = action VALUE(count); }
                }
                """
                    .trimIndent(),
            )
            val prepared = mutableListOf<Path>()
            val generated = mutableListOf<Pair<String, Boolean>>()
            val adapter =
                object : VerificationAdapter {
                    override val subject =
                        VerificationSubject(
                            id = "fixture",
                            owner = "Example",
                            function = "choose",
                            columns =
                                mapOf(
                                    "limit" to "int",
                                    "source_result" to "int",
                                    "target_result" to "int",
                                    "source_exception" to "java.lang.String",
                                    "target_exception" to "java.lang.String",
                                ),
                            inputs = setOf("limit"),
                            bindings = mapOf("limit" to "count"),
                            exceptionActions =
                                if (exceptional)
                                    mapOf("example.InputRejected" to listOf("REJECT_INPUT"))
                                else emptyMap(),
                        )

                    override fun replayInputs(rows: List<Observation>) = rows.map {
                        mapOf("limit" to it.values.getValue("limit"))
                    }

                    override fun prepare(specification: Path): VerificationProgram {
                        prepared.add(specification)
                        val text = Files.readString(specification)
                        val fixed = if (exceptional) "if (" in text else "result = 0;" in text
                        return object : VerificationProgram {
                            override fun observe(inputs: List<InputCase>, directory: Path) =
                                inputs.map { input ->
                                    val value = (input.getValue("limit") as Number).toInt()
                                    val expected = maxOf(value, 0)
                                    val actual = if (fixed) expected else value
                                    val sourceException =
                                        if (exceptional && value < 0) "example.InputRejected"
                                        else ""
                                    val targetException =
                                        if (fixed || value == -2) sourceException else ""
                                    Observation(
                                        matches =
                                            if (exceptional) sourceException == targetException
                                            else actual == expected,
                                        values =
                                            input +
                                                mapOf(
                                                    "source_result" to expected,
                                                    "target_result" to actual,
                                                    "source_exception" to sourceException,
                                                    "target_exception" to targetException,
                                                ),
                                    )
                                }

                            override fun test(
                                previous: List<InputCase>,
                                seed: Long,
                                runs: Int,
                                directory: Path,
                            ): List<Observation> {
                                generated += directory.fileName.toString() to fixed
                                val value = if (fixed) -4 else -3
                                val input = mapOf("limit" to value)
                                assertTrue(previous.none { inputKey(it) == inputKey(input) })
                                return observe(inputs = listOf(input), directory = directory).map {
                                    if (fixed && introduceFailure)
                                        it.copy(
                                            matches = false,
                                            values = it.values + ("target_result" to 99),
                                        )
                                    else it
                                }
                            }
                        }
                    }
                }
            val root = directory.resolve("result")
            val execution =
                VerificationExecution(
                    adapter = adapter,
                    options =
                        VerificationOptions(
                            sourceSpecification = source.toString(),
                            outputDirectory = root.toString(),
                        ),
                )
            execution.start()
            execution.use {
                val baseline = execution.prepare(specification = source)
                val before =
                    baseline.observe(
                        inputs =
                            listOf(mapOf("limit" to -1), mapOf("limit" to 1)) +
                                if (exceptional) listOf(mapOf("limit" to -2)) else emptyList(),
                        directory = root,
                    )
                val refinement = SpecificationRefinement(execution = execution)
                val proposal =
                    requireNotNull(
                        refinement.generate(
                            before = before,
                            predicates =
                                listOf(
                                    Predicate(
                                        programPoint = "fixture.mismatches:::POINT",
                                        condition = guard.single(),
                                    )
                                ),
                        )
                    )
                val after =
                    requireNotNull(
                        refinement.verify(baseline = baseline, before = before, proposal = proposal)
                    )
                assertEquals(listOf("before" to false, "differential" to true), generated)
                assertEquals("candidate.lsl", prepared.last().fileName.toString())
                assertEquals(introduceFailure, after.rows.any { !it.matches })
                assertEquals(!introduceFailure, after.validated)
                assertEquals(
                    !introduceFailure,
                    Files.exists(root.resolve("refinement/validated.lsl")),
                )
                assertTrue(Files.exists(root.resolve("refinement/differential/observations.jsonl")))
            }
        }
    }

    @Test
    fun `skip derived predicates without LibSL bindings when a bound alternative exists`() {
        val directory = Files.createTempDirectory("bound-refinement")
        val source = directory.resolve("source.lsl")
        Files.writeString(
            source,
            """
            libsl "1.0.0"; library Example version "1";
            define action VALUE(n: int32): int32;
            type Example {}
            automaton Example: Example {
                fun choose(count: int32): int32 { result = action VALUE(count); }
            }
            """
                .trimIndent(),
        )
        val adapter =
            object : VerificationAdapter {
                override val subject =
                    VerificationSubject(
                        id = "fixture",
                        owner = "Example",
                        function = "choose",
                        columns = mapOf("limit" to "int", "derived" to "int"),
                        inputs = setOf("limit", "derived"),
                        bindings = mapOf("limit" to "count"),
                    )

                override fun replayInputs(rows: List<Observation>): List<InputCase> =
                    error("Not needed during candidate generation")

                override fun prepare(specification: Path): VerificationProgram =
                    error("Generation must not execute a candidate")
            }
        val rows =
            listOf(-2, -1, 0).map { value ->
                Observation(
                    matches = value == 0,
                    values =
                        mapOf(
                            "limit" to value,
                            "derived" to value,
                            "source_result" to 0,
                            "source_exception" to "",
                        ),
                )
            }
        val predicates =
            listOf("derived", "limit").map { name ->
                Predicate(
                    programPoint = "fixture.mismatches:::POINT",
                    condition = Condition(variable = name, operator = "<=", constant = -1),
                )
            }
        val execution =
            VerificationExecution(
                adapter = adapter,
                options =
                    VerificationOptions(
                        sourceSpecification = source.toString(),
                        outputDirectory = directory.resolve("result").toString(),
                    ),
            )
        val proposal =
            requireNotNull(
                SpecificationRefinement(execution = execution)
                    .generate(before = rows, predicates = predicates)
            )
        assertEquals(
            expected = "limit",
            actual = proposal.candidates.first().conditions.single().variable,
        )
        assertTrue(proposal.candidates.isNotEmpty())
        assertTrue(
            proposal.candidates.all { it.guard.contains("count") && !it.guard.contains("derived") }
        )
    }

    private val guard = listOf(Condition("limit", "<=", -1))

    private fun row(input: Any, result: Any) =
        Observation(
            false,
            mapOf(
                "data" to input,
                "limit" to -2,
                "source_result" to result,
                "source_exception" to "",
            ),
        )

    @Test
    fun `use grammar locations and bindings while preserving the rest of the complete specification`() {
        val source =
            """
            libsl "1.0.0";
            library Example version "1";
            // Preserve Unicode offsets: 🧪 and braces {}.
            define action CUT(data: string, n: int32): string;
            type Example {}
            automaton Example: Example {
                fun choose(renamed: string, count: int32): string {
                    result = action CUT(renamed, count);
                }
                // Keep this method and its braces inside a string untouched.
                fun other(): string { result = "{}"; }
            }
            """
                .trimIndent()
        val repairs =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "renamed"),
                guard,
                listOf(row("abc", ""), row("xyz", "")),
            )
        val repair = repairs.first()
        assertEquals(listOf("CUT"), repair.actions)
        assertEquals("\"\"", repair.expression)
        assertTrue(repair.guard.contains("count"))
        assertTrue(repair.text.contains("result = action CUT(renamed, count);"))
        assertTrue(repair.text.contains("fun other(): string { result = \"{}\"; }"))
        assertTrue(repair.text.startsWith("libsl \"1.0.0\";"))
    }

    @Test
    fun `consider array literals and input expressions for non-scalar outputs`() {
        val source =
            """
            libsl "1.0.0"; library Example version "1";
            define action COPY(data: array<int8>): array<int8>;
            type Example {}
            automaton Example: Example {
                fun choose(items: array<int8>, count: int32): array<int8> {
                    result = action COPY(items);
                }
            }
            """
                .trimIndent()
        val repairs =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "items"),
                guard,
                listOf(row(intArrayOf(1, 2), intArrayOf(1, 2))),
            )
        assertTrue(repairs.any { it.expression == "[1, 2]" })
        assertTrue(repairs.any { it.expression == "items" })
        val varying =
            generateSpecificationRepairs(
                source,
                "Example",
                "choose",
                mapOf("limit" to "count", "data" to "items"),
                guard,
                listOf(row(intArrayOf(1, 2), intArrayOf(1, 2)), row(intArrayOf(3), intArrayOf(3)))
                    .map { row ->
                        row.copy(
                            values =
                                row.values - "source_result" +
                                    ("source_result[..]" to row.values.getValue("source_result"))
                        )
                    },
                resultField = "source_result[..]",
            )
        assertTrue(varying.any { it.expression == "items" })
        assertTrue(varying.none { it.expression.startsWith("[") })
    }
}
