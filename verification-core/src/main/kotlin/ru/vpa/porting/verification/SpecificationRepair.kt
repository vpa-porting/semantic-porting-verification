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
)

/**
 * Grammar-bounded repair: reuse result expressions and observable literals, never invent library
 * calls.
 */
// TODO: multiple new branches, exception/state repairs, and richer result-expression synthesis.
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
): List<SpecificationRepair> {
    fun nodes(tree: ParseTree): List<ParseTree> =
        listOf(tree) + (0 until tree.childCount).flatMap { nodes(tree.getChild(it)) }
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
    val parser = LibSLParser(CommonTokenStream(LibSLLexer(CharStreams.fromString(source))))
    val file = parser.file()
    require(parser.numberOfSyntaxErrors == 0) { "Invalid source LibSL" }
    val automaton =
        nodes(file).filterIsInstance<LibSLParser.AutomatonDeclContext>().single {
            it.name.text == owner
        }
    val declaration =
        nodes(automaton).filterIsInstance<LibSLParser.FunctionDeclContext>().singleOrNull {
            val header = it.functionHeader()
            header.functionName.text == function &&
                (parameterNames.isEmpty() ||
                    header.functionDeclArgList()?.parameter()?.map { it.name.text } ==
                        parameterNames)
        } ?: return emptyList()
    val statements = nodes(declaration).filterIsInstance<LibSLParser.FunctionBodyStatementContext>()
    val affected = rows.filter { row -> conditions.all { it.test(row.values) == true } }
    require(affected.isNotEmpty())
    val values =
        affected
            .map { it.values.getValue(resultField) }
            .distinctBy { inputKey(mapOf("result" to it)) }
    val expressions = buildList {
        if (affected.all { it.values[exceptionField] == "" } && values.size == 1)
            literal(values.single())?.let { add(it) }
        for ((field, expression) in bindings) {
            if (
                affected.all {
                    field in it.values && valuesEqual(it.values[field], it.values[resultField])
                }
            )
                add(expression)
        }
        for (statement in statements) {
            val assignment = statement.variableAssignment() ?: continue
            if (assignment.qualifiedAccess().text == "result") {
                val expression = assignment.assignmentRight().expression()
                add(
                    source.substring(
                        offset(expression.start.startIndex),
                        offset(expression.stop.stopIndex + 1),
                    )
                )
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
            .filter { it.ifStatement() == null }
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
            expressions.asSequence().map { expression ->
                val start = offset(site.statement.start.startIndex)
                val indent = " ".repeat(site.statement.start.charPositionInLine)
                val tail = source.substring(start, site.end).replace("\n", "\n    ")
                val replacement =
                    "if ($guard) {\n$indent    result = $expression;\n$indent} else {\n$indent    $tail\n$indent}"
                SpecificationRepair(
                    source.replaceRange(start, site.end, replacement),
                    guard,
                    expression,
                    site.statement.start.line,
                    site.actions,
                )
            }
        }
        .take(limit)
        .toList()
}
