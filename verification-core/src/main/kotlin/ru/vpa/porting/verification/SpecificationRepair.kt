package ru.vpa.porting.verification

import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.tree.ParseTree
import org.jetbrains.research.libsl.LibSLLexer
import org.jetbrains.research.libsl.LibSLParser

data class SpecificationRepair(
    val text: String,
    val guard: String,
    val expression: String,
    val line: Int,
    val actions: List<String>,
    val conditions: List<Condition> = emptyList(),
)

private fun nodes(tree: ParseTree): List<ParseTree> =
    listOf(tree) + (0 until tree.childCount).flatMap { nodes(tree.getChild(it)) }

private fun specificationFunction(
    source: String,
    owner: String,
    function: String,
    parameterNames: List<String>,
): LibSLParser.FunctionDeclContext? {
    val parser = LibSLParser(CommonTokenStream(LibSLLexer(CharStreams.fromString(source))))
    val file = parser.file()
    require(parser.numberOfSyntaxErrors == 0) { "Invalid source LibSL" }
    val automaton =
        nodes(file).filterIsInstance<LibSLParser.AutomatonDeclContext>().singleOrNull {
            it.name.text == owner
        } ?: return null
    return nodes(automaton).filterIsInstance<LibSLParser.FunctionDeclContext>().singleOrNull {
        val header = it.functionHeader()
        header.functionName.text == function &&
            (parameterNames.isEmpty() ||
                header.functionDeclArgList()?.parameter()?.map { it.name.text } == parameterNames)
    }
}

/** Review copy only: every inserted line is a comment, never an executable contract. */
fun annotateSpecification(
    source: String,
    subject: VerificationSubject,
    notes: List<String>,
): String {
    if (notes.isEmpty()) return source
    val declaration =
        specificationFunction(
            source = source,
            owner = subject.owner,
            function = subject.function,
            parameterNames = subject.parameterNames,
        )
    val start = declaration?.let { source.offsetByCodePoints(0, it.start.startIndex) } ?: 0
    val indent = " ".repeat(declaration?.start?.charPositionInLine ?: 0)
    val lines =
        if (declaration == null)
            listOf("Method location is ambiguous or absent: ${subject.id}.") + notes
        else notes
    val comment =
        lines.joinToString(separator = "\n$indent", postfix = "\n$indent") {
            "// " +
                it.replace(Regex("[\\r\\n\\u2028\\u2029\\uD800-\\uDFFF]")) { match ->
                    "\\u%04x".format(match.value.single().code)
                }
        }
    return source.substring(0, start) + comment + source.substring(start)
}

/**
 * Grammar-bounded repair: reuse result expressions and observable literals, never invent library
 * calls.
 */
// TODO: multiple new branches, state repairs, and richer result-expression synthesis.
// Exception branches are entry guards for now; action-aware placement remains future work.
// Quantified sequence rules need modeled semantic actions; LibSL loops cannot be generated.
fun generateSpecificationRepairs(
    source: String,
    owner: String,
    function: String,
    bindings: Map<String, String>,
    conditions: List<Condition>,
    rows: List<Observation>,
    limit: Int = 16,
    resultField: String = "source_result",
    exceptionField: String = "source_exception",
    parameterNames: List<String> = emptyList(),
    exceptionActions: Map<String, List<String>> = emptyMap(),
): List<SpecificationRepair> {
    // ANTLR uses Unicode code-point offsets; Kotlin String ranges use UTF-16 offsets.
    fun offset(index: Int) = source.offsetByCodePoints(0, index)
    fun literal(value: Any?): String? =
        when (val observed = snapshotValue(value)) {
            null -> "null"
            is String,
            is Number,
            is Boolean -> DaikonTrace.jsonText(observed)
            is List<*> ->
                observed
                    .map { literal(it) }
                    .let { items ->
                        if (items.any { it == null }) null else items.joinToString(", ", "[", "]")
                    }
            else -> null
        }
    require(conditions.isNotEmpty() && limit > 0)
    val guard = conditions.joinToString(" && ") { it.toLibslExpression(bindings) }
    val declaration =
        specificationFunction(
            source = source,
            owner = owner,
            function = function,
            parameterNames = parameterNames,
        ) ?: return emptyList()
    val statements = nodes(declaration).filterIsInstance<LibSLParser.FunctionBodyStatementContext>()
    val parameters =
        declaration.functionHeader().functionDeclArgList()?.parameter().orEmpty().associate {
            it.name.text to (it as ParseTree)
        }
    fun visible(statement: LibSLParser.FunctionBodyStatementContext): Map<String, ParseTree> =
        buildMap {
            putAll(parameters)
            // Walk outer-to-inner blocks. A sibling branch never contributes declarations.
            for (level in
                generateSequence<ParseTree>(statement) { it.parent }
                    .filterIsInstance<LibSLParser.FunctionBodyStatementContext>()
                    .toList()
                    .asReversed()) {
                val siblings =
                    (0 until level.parent.childCount)
                        .map { level.parent.getChild(it) }
                        .filterIsInstance<LibSLParser.FunctionBodyStatementContext>()
                for (previous in siblings.takeWhile { it !== level }) {
                    val variable = previous.variableDecl() ?: continue
                    val name = variable.nameWithType().name.text
                    remove(name) // An uninitialized shadow must not expose the outer value.
                    if (variable.assignmentRight() != null) put(name, variable)
                }
            }
        }
    data class Expression(val text: String, val references: Map<String, ParseTree>)
    val localNames = statements.mapNotNull { it.variableDecl()?.nameWithType()?.name?.text }.toSet()
    fun candidateExpression(text: String, scope: Map<String, ParseTree>): Expression? {
        val parser = LibSLParser(CommonTokenStream(LibSLLexer(CharStreams.fromString(text))))
        val tree = parser.expression()
        if (
            parser.numberOfSyntaxErrors != 0 ||
                parser.currentToken.type != org.antlr.v4.runtime.Token.EOF
        )
            return null
        val references = mutableMapOf<String, ParseTree>()
        for (access in nodes(tree).filterIsInstance<LibSLParser.QualifiedAccessContext>()) {
            val name = access.periodSeparatedFullName()?.text ?: continue
            val root = name.substringBefore('.')
            if (root in scope) references[root] = scope.getValue(root)
            else if ('.' !in name || root in localNames) return null
        }
        return Expression(text = text, references = references)
    }
    val guardReferences =
        candidateExpression(text = guard, scope = parameters)?.references ?: return emptyList()
    val affected = rows.filter { row -> conditions.all { it.test(row.values) == true } }
    require(affected.isNotEmpty())
    if (affected.any { it.values[exceptionField] != "" }) {
        val exception =
            affected.map { it.values[exceptionField] }.distinct().singleOrNull() as? String
                ?: return emptyList()
        val actions = exceptionActions[exception].orEmpty()
        val body = declaration.functionBody()?.functionBodyStatement().orEmpty()
        if (actions.isEmpty() || body.isEmpty()) return emptyList()
        val first = body.first()
        val start = offset(first.start.startIndex)
        val end = offset(body.last().stop.stopIndex + 1)
        val indent = " ".repeat(first.start.charPositionInLine)
        val original = source.substring(start, end).replace("\n", "\n    ")
        return actions.distinct().take(limit).map { action ->
            val statement = "action $action();"
            SpecificationRepair(
                text =
                    source.replaceRange(
                        start,
                        end,
                        "if ($guard) {\n$indent    $statement\n$indent} else {\n$indent    $original\n$indent}",
                    ),
                guard = guard,
                expression = statement,
                line = first.start.line,
                actions =
                    body
                        .flatMap { nodes(it).filterIsInstance<LibSLParser.ActionUsageContext>() }
                        .map { it.Identifier().text },
                conditions = conditions,
            )
        }
    }
    val values =
        affected
            .map { it.values.getValue(resultField) }
            .distinctBy { inputKey(mapOf("result" to it)) }
    val expressions = buildList {
        if (affected.all { it.values[exceptionField] == "" } && values.size == 1)
            literal(values.single())?.let {
                candidateExpression(text = it, scope = parameters)?.let(::add)
            }
        for ((field, expression) in bindings) {
            if (
                affected.all {
                    field in it.values && valuesEqual(it.values[field], it.values[resultField])
                }
            )
                candidateExpression(text = expression, scope = parameters)?.let(::add)
        }
        for (statement in statements) {
            val assignment = statement.variableAssignment() ?: continue
            if (assignment.qualifiedAccess().text == "result") {
                val expression = assignment.assignmentRight().expression()
                val text =
                    source.substring(
                        offset(expression.start.startIndex),
                        offset(expression.stop.stopIndex + 1),
                    )
                candidateExpression(text = text, scope = visible(statement = statement))?.let(::add)
            }
        }
    }
        .distinct()
    data class Site(
        val statement: LibSLParser.FunctionBodyStatementContext,
        val end: Int,
        val actions: List<String>,
    )
    val sites =
        statements
            .mapNotNull { statement ->
                val siblings =
                    (0 until statement.parent.childCount)
                        .map { statement.parent.getChild(it) }
                        .filterIsInstance<LibSLParser.FunctionBodyStatementContext>()
                val tail = siblings.dropWhile { it !== statement }
                val actions =
                    tail
                        .flatMap { nodes(it).filterIsInstance<LibSLParser.ActionUsageContext>() }
                        .map { it.Identifier().text }
                if (actions.isEmpty()) null
                else Site(statement, offset(tail.last().stop.stopIndex + 1), actions)
            }
            .sortedWith(
                compareBy<Site> { it.actions.size }.thenByDescending { it.statement.start.line }
            )
    return sites
        .asSequence()
        .flatMap { site ->
            val available = visible(statement = site.statement)
            expressions
                .asSequence()
                .filter { expression ->
                    (guardReferences.entries + expression.references.entries).all { (name, origin)
                        ->
                        available[name] === origin
                    }
                }
                .map { expression ->
                    val start = offset(site.statement.start.startIndex)
                    val indent = " ".repeat(site.statement.start.charPositionInLine)
                    val tail = source.substring(start, site.end).replace("\n", "\n    ")
                    val replacement =
                        "if ($guard) {\n$indent    result = ${expression.text};\n$indent} else {\n$indent    $tail\n$indent}"
                    SpecificationRepair(
                        text = source.replaceRange(start, site.end, replacement),
                        guard = guard,
                        expression = expression.text,
                        line = site.statement.start.line,
                        actions = site.actions,
                        conditions = conditions,
                    )
                }
        }
        .distinctBy { it.text }
        .take(limit)
        .toList()
}
