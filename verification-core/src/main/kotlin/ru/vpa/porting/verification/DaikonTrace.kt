package ru.vpa.porting.verification

import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import javax.tools.ToolProvider

/** JSON is only a file format. Callers supply and inspect ordinary variable values. */
data class Observation(val matches: Boolean, val values: Map<String, Any?>) {
    override fun equals(other: Any?) =
        other is Observation && matches == other.matches && valuesEqual(values, other.values)

    override fun hashCode() = 31 * matches.hashCode() + inputKey(values).hashCode()
}

class DaikonTrace(
    val method: String,
    val columns: Map<String, String>,
    val observations: List<Observation>,
    val inputs: Set<String> = emptySet(),
    val bindings: Map<String, String> = emptyMap(),
) {
    companion object {
        // Keep the codec private: neither callers nor predicate checks depend on Gson types.
        private val json =
            GsonBuilder()
                .serializeNulls()
                .disableHtmlEscaping()
                .setObjectToNumberStrategy(ToNumberPolicy.LAZILY_PARSED_NUMBER)
                .create()
        private val types = setOf("int", "long", "boolean", "double", "java.lang.String")

        // Java substrings may contain an unpaired UTF-16 surrogate; preserve it in UTF-8 files.
        fun jsonText(value: Any?): String = buildString {
            for (char in json.toJson(value)) {
                if (char.isSurrogate()) append("\\u%04x".format(char.code)) else append(char)
            }
        }

        fun read(directory: Path): List<Observation> =
            Files.readAllLines(directory.resolve("observations.jsonl"))
                .filter { it.isNotBlank() }
                .map { json.fromJson(it, Observation::class.java) }

        fun <T> readJson(text: String, type: Class<T>): T = json.fromJson(text, type)

        @Suppress("UNCHECKED_CAST")
        fun readObject(file: Path): Map<String, Any?> =
            readJson(Files.readString(file), Map::class.java) as Map<String, Any?>

        fun readPredicates(directory: Path): List<Predicate> =
            readJson(
                    Files.readString(directory.resolve("predicates.json")),
                    Array<Predicate>::class.java,
                )
                .toList()
    }

    init {
        require(method.matches(Regex("[A-Za-z][A-Za-z0-9_.-]*")))
        require(columns.isNotEmpty())
        for ((name, type) in columns) {
            require(name.isNotEmpty() && name.none { it.isWhitespace() || it == '\\' })
            require(type.removeSuffix("[]") in types) { "Unsupported type: $type" }
            require(!type.endsWith("[]") || name.endsWith("[..]"))
            require(!type.endsWith("[]") || name.removeSuffix("[..]") !in columns)
        }
        require(observations.all { it.values.keys == columns.keys }) {
            "Observation/schema fields differ"
        }
        require(inputs.all { it in columns }) { "Unknown input columns" }
        require(bindings.keys.all { it in inputs }) { "Bindings must describe input columns" }
    }

    fun write(directory: Path, metadata: Map<String, String> = emptyMap()): List<Path> {
        Files.createDirectories(directory)
        Files.writeString(
            directory.resolve("schema.json"),
            jsonText(
                mapOf(
                    "schemaVersion" to 1,
                    "method" to method,
                    "columns" to columns,
                    "inputs" to inputs,
                    "bindings" to bindings,
                    "metadata" to metadata,
                )
            ),
        )
        for ((name, rows) in
            listOf(
                "observations.jsonl" to observations,
                "differences.jsonl" to observations.filterNot { it.matches },
            )) {
            Files.newBufferedWriter(directory.resolve(name)).use { out ->
                rows.forEach { out.appendLine(jsonText(it)) }
            }
        }
        return listOf(true, false).map { matches ->
            val group = if (matches) "matches" else "mismatches"
            val rows = observations.filter { it.matches == matches }
            val point = "$method.$group:::POINT"
            val file = directory.resolve("$group.dtrace")
            Files.newBufferedWriter(file).use { out ->
                out.appendLine("decl-version 2.0\nvar-comparability none\n")
                out.appendLine("ppt $point\nppt-type point")
                for ((name, type) in columns) {
                    if (type.endsWith("[]")) {
                        val parent = name.removeSuffix("[..]")
                        out.appendLine(
                            "variable $parent\n  var-kind variable\n  dec-type $type\n  rep-type hashcode"
                        )
                        out.appendLine(
                            "variable $name\n  var-kind array\n  enclosing-var $parent\n  array 1"
                        )
                    } else out.appendLine("variable $name\n  var-kind variable")
                    out.appendLine("  dec-type $type\n  rep-type ${type.replace("long", "int")}")
                }
                out.appendLine()
                for (row in rows) {
                    out.appendLine(point)
                    for ((name, type) in columns) {
                        val value = row.values.getValue(name)
                        // Daikon requires an array parent. Its identity is unobserved, never
                        // fabricated.
                        if (type.endsWith("[]"))
                            out.appendLine("${name.removeSuffix("[..]")}\nnonsensical\n2")
                        out.appendLine(name)
                        out.appendLine(if (value == null) "nonsensical" else encode(type, value))
                        out.appendLine(if (value == null) "2" else "1")
                    }
                    out.appendLine()
                }
            }
            println("$point: ${rows.size} observations -> $file")
            file
        }
    }

    private fun encode(type: String, value: Any): String =
        when {
            type.endsWith("[]") ->
                (snapshotValue(value) as List<*>).joinToString(" ", "[", "]") {
                    requireNotNull(it) { "Null array elements are not supported" }
                    encode(type.removeSuffix("[]"), it)
                }
            type == "boolean" -> {
                require(value is Boolean)
                if (value) "1" else "0"
            }
            type == "int" || type == "long" -> {
                require(value is Number)
                if (type == "int") value.toString().toBigDecimal().intValueExact().toString()
                else value.toString().toBigDecimal().longValueExact().toString()
            }
            type == "double" -> {
                require(value is Number)
                value.toDouble().also { require(it.isFinite()) }.toString()
            }
            else -> {
                require(value is String)
                jsonText(value)
            }
        }
}

/** Daikon runs in isolation. Compile our bundled API reader against the user-selected jar. */
fun runDaikon(jar: Path, traces: List<Path>, directory: Path): Path {
    require(Files.isRegularFile(jar)) { "Missing Daikon jar: $jar" }
    Files.createDirectories(directory)
    val invariants = directory.resolve("result.inv.gz")
    Files.deleteIfExists(invariants)
    val predicates = directory.resolve("predicates.json")
    Files.deleteIfExists(predicates)
    val output = directory.resolve("daikon.txt")
    val command =
        listOf(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            jar.toAbsolutePath().toString(),
            "daikon.Daikon",
            "--nohierarchy",
            "-o",
            invariants.toString(),
        ) + traces.map { it.toString() }
    Files.writeString(directory.resolve("command.json"), DaikonTrace.jsonText(command))
    fun hash(file: Path) =
        HexFormat.of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
    Files.writeString(
        directory.resolve("run.json"),
        DaikonTrace.jsonText(
            mapOf(
                "jarSha256" to hash(jar),
                "tracesSha256" to traces.associate { it.toString() to hash(it) },
            )
        ),
    )
    fun run(args: List<String>, log: Path) {
        val process =
            ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor()
            error("Daikon timed out; see $log")
        }
        check(process.exitValue() == 0) { "Daikon failed; see $log:\n${Files.readString(log)}" }
    }
    run(command, output)
    check(Files.isRegularFile(invariants)) { "Daikon produced no serialized invariants" }
    val classes = directory.resolve("daikon-api")
    Files.createDirectories(classes)
    val sources =
        listOf("DaikonPredicates.java", "DaikonPredicateCatalog.java").map { name ->
            val source = classes.resolve(name)
            val resource =
                requireNotNull(
                    DaikonTrace::class
                        .java
                        .getResourceAsStream("/ru/vpa/porting/verification/$name")
                )
            resource.use { Files.write(source, it.readAllBytes()) }
            source.toString()
        }
    val gson = Path.of(GsonBuilder::class.java.protectionDomain.codeSource.location.toURI())
    val dependencies = listOf(jar.toAbsolutePath(), gson).joinToString(File.pathSeparator)
    val compiler =
        requireNotNull(ToolProvider.getSystemJavaCompiler()) {
            "A JDK is required for Daikon's API reader"
        }
    Files.newOutputStream(directory.resolve("daikon-api-compile.txt")).use { log ->
        check(
            compiler.run(
                null,
                log,
                log,
                "-cp",
                dependencies,
                "-d",
                classes.toString(),
                *sources.toTypedArray(),
            ) == 0
        ) {
            "Daikon API reader compilation failed; see daikon-api-compile.txt"
        }
    }
    val apiClasspath = classes.toString() + File.pathSeparator + dependencies
    val apiCommand =
        listOf(
            command.first(),
            "-cp",
            apiClasspath,
            "ru.vpa.porting.verification.DaikonPredicates",
            invariants.toString(),
            predicates.toString(),
            directory.resolve("predicate-support.json").toString(),
        )
    Files.writeString(directory.resolve("api-command.json"), DaikonTrace.jsonText(apiCommand))
    run(apiCommand, directory.resolve("api.txt"))
    check(Files.isRegularFile(predicates)) { "Daikon API produced no predicates file" }
    return output
}
