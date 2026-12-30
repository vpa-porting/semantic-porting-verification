package ru.vpa.porting.verification.jvm

import java.lang.reflect.Array as JavaArray
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.nio.file.Path
import org.objectweb.asm.Type
import ru.vpa.porting.verification.InputCase
import ru.vpa.porting.verification.Observation
import ru.vpa.porting.verification.VerificationAdapter
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.VerificationProgram
import ru.vpa.porting.verification.VerificationSubject
import ru.vpa.porting.verification.snapshotValue
import ru.vpa.porting.verification.valuesEqual

data class JvmCall(
    val owner: String,
    val method: String,
    val argumentFields: List<String>,
    val parameterTypes: List<Class<*>>,
    val returnType: Class<*> =
        Class.forName(owner, false, Thread.currentThread().contextClassLoader)
            .getMethod(method, *parameterTypes.toTypedArray())
            .returnType,
) {
    init {
        require(
            argumentFields.size == parameterTypes.size &&
                argumentFields.distinct().size == argumentFields.size
        )
        require(
            argumentFields.zip(parameterTypes).all { (name, type) ->
                !type.isArray || name.endsWith("[..]")
            }
        )
    }
}

class JvmMethods(
    val source: Class<*>,
    val target: Class<*>,
    val evidence: Map<String, String> = emptyMap(),
    private val closeResources: () -> Unit = {},
) : AutoCloseable {
    override fun close() = closeResources()
}

/** The consumer supplies the migration hook and data; execution and analysis are shared. */
abstract class JvmVerificationAdapter(
    protected val options: VerificationOptions,
    id: String,
    private val call: JvmCall,
    bindings: Map<String, String> = emptyMap(),
    metadata: Map<String, String> = emptyMap(),
    exceptionActions: Map<String, List<String>> = emptyMap(),
) : VerificationAdapter {
    // TODO: built-in projections for arbitrary objects/nested arrays, instance receivers,
    // aliases between all arguments, async calls and arbitrary void side effects.
    // These require an explicit VerificationProgram today, rather than guessed observations.
    private fun toDaikonType(type: Class<*>): String =
        if (type.isEnum) "java.lang.String"
        else if (type.isArray)
            toDaikonType(type.componentType).also {
                require(!it.endsWith("[]")) { "Project nested arrays explicitly" }
            } + "[]"
        else
            when (type.name) {
                "java.lang.String",
                "java.lang.CharSequence",
                "java.lang.StringBuilder",
                "java.nio.file.Path",
                "java.nio.file.OpenOption",
                "void",
                "char",
                "java.lang.Character" -> "java.lang.String"
                "boolean",
                "java.lang.Boolean" -> "boolean"
                "long",
                "java.lang.Long" -> "long"
                "double",
                "float",
                "java.lang.Double",
                "java.lang.Float" -> "double"
                "int",
                "short",
                "byte",
                "java.lang.Integer",
                "java.lang.Short",
                "java.lang.Byte" -> "int"
                else -> error("Provide an explicit observation projection for ${type.name}")
            }

    private val parameters = call.argumentFields.zip(call.parameterTypes)
    private val mutableParameters = parameters.filter { (_, type) ->
        type.isArray || type == StringBuilder::class.java || type == Path::class.java
    }

    init {
        require(call.returnType != Void.TYPE || mutableParameters.isNotEmpty()) {
            "Void methods need an observable mutable argument or an explicit adapter"
        }
    }

    private val columns = buildMap {
        for ((name, type) in parameters) {
            put(name, toDaikonType(type))
            if (!type.isPrimitive) put("${name.removeSuffix("[..]")}_is_null", "boolean")
            if (!type.isPrimitive) put("${name.removeSuffix("[..]")}_reference", "java.lang.String")
            if (type.isArray || CharSequence::class.java.isAssignableFrom(type))
                put("${name.removeSuffix("[..]")}_length", "int")
            if (type == Path::class.java) {
                put("${name}_exists", "boolean")
                put("${name}_bytes[..]", "int[]")
            }
        }
    }
    private val stateColumns = buildMap {
        for (side in listOf("source", "target")) {
            for ((name, type) in mutableParameters) {
                val base = "${side}_${name.removeSuffix("[..]")}_after"
                if (type == Path::class.java) {
                    put("${base}_exists", "boolean")
                    put("${base}_bytes[..]", "int[]")
                } else {
                    put(base + if (type.isArray) "[..]" else "", toDaikonType(type))
                    put("${base}_is_result", "boolean")
                }
            }
        }
    }
    private val arrayResult = call.returnType.isArray
    private val resultSuffix = if (arrayResult) "[..]" else ""
    final override val subject =
        VerificationSubject(
            id,
            call.owner,
            call.method,
            columns +
                linkedMapOf(
                    "source_result$resultSuffix" to toDaikonType(call.returnType),
                    "target_result$resultSuffix" to toDaikonType(call.returnType),
                    "source_exception" to "java.lang.String",
                    "target_exception" to "java.lang.String",
                ) +
                (if (arrayResult)
                    mapOf("source_aliases_input" to "boolean", "target_aliases_input" to "boolean")
                else emptyMap()) +
                stateColumns,
            columns.keys,
            buildMap {
                for ((name, type) in parameters) {
                    val expression = bindings[name] ?: name.removeSuffix("[..]")
                    put(name, expression)
                    if (!type.isPrimitive)
                        put("${name.removeSuffix("[..]")}_is_null", "$expression == null")
                }
                putAll(bindings)
            },
            metadata,
            resultField = "source_result$resultSuffix",
            targetResultField = "target_result$resultSuffix",
            parameterNames = call.argumentFields.map { it.removeSuffix("[..]") },
            exceptionActions = exceptionActions,
        )
    private val coverage =
        if (options.coverage)
            JvmCoverage(
                call.owner,
                call.method,
                Type.getMethodDescriptor(
                    Type.getType(call.returnType),
                    *call.parameterTypes.map(Type::getType).toTypedArray(),
                ),
            )
        else null
    protected val sourceClassLoader: ClassLoader
        get() = coverage?.loader ?: Thread.currentThread().contextClassLoader

    protected abstract fun migrate(specification: Path): JvmMethods

    protected open fun createArguments(
        input: InputCase,
        types: List<Class<*>>,
        directory: Path,
    ): kotlin.Array<Any?> =
        call.argumentFields
            .zip(types)
            .map { (name, type) ->
                val value = input.getValue(name)
                if (type == Path::class.java)
                    JvmFiles.prepare(directory = directory, name = name, value = value)
                else decodeArgument(value = value, type = type)
            }
            .toTypedArray()

    /** Recreate independent arguments, including replayed arrays, without a JSON object mapper. */
    private fun decodeArgument(value: Any?, type: Class<*>): Any? {
        if (value == null) {
            require(!type.isPrimitive)
            return null
        }
        if (type.isEnum)
            return type.enumConstants.single { (it as Enum<*>).name == value.toString() }
        if (type == java.nio.file.OpenOption::class.java)
            return java.nio.file.StandardOpenOption.valueOf(value.toString())
        if (value is Map<*, *> && value["\$field"] is String) {
            val reference = value["\$field"] as String
            return sourceClassLoader
                .loadClass(reference.substringBeforeLast('.'))
                .getField(reference.substringAfterLast('.'))
                .get(null)
                .also {
                    require(type.isInstance(it)) {
                        "Static field $reference has an incompatible type"
                    }
                }
        }
        if (type.isArray) {
            val items = snapshotValue(value) as List<*>
            return JavaArray.newInstance(type.componentType, items.size).also { array ->
                items.forEachIndexed { i, item ->
                    JavaArray.set(array, i, decodeArgument(item, type.componentType))
                }
            }
        }
        return when (type.name) {
            "boolean",
            "java.lang.Boolean" -> value as Boolean
            "byte",
            "java.lang.Byte" -> (value as Number).toString().toBigDecimal().byteValueExact()
            "short",
            "java.lang.Short" -> (value as Number).toString().toBigDecimal().shortValueExact()
            "int",
            "java.lang.Integer" -> (value as Number).toString().toBigDecimal().intValueExact()
            "long",
            "java.lang.Long" -> (value as Number).toString().toBigDecimal().longValueExact()
            "float",
            "java.lang.Float" -> (value as Number).toFloat()
            "double",
            "java.lang.Double" -> (value as Number).toDouble()
            "char",
            "java.lang.Character" -> value.toString().single()
            "java.lang.StringBuilder" -> StringBuilder(value.toString())
            else ->
                value.also {
                    require(type.isInstance(it)) {
                        "Cannot use ${it.javaClass.name} as ${type.name}"
                    }
                }
        }
    }

    override fun replayInputs(rows: List<Observation>): List<InputCase> = rows.map { row ->
        call.argumentFields.associateWith { name ->
            val reference = row.values["${name.removeSuffix("[..]")}_reference"] as? String
            if (!reference.isNullOrEmpty()) mapOf("\$field" to reference)
            else if (
                call.parameterTypes[call.argumentFields.indexOf(name)] == Path::class.java &&
                    row.values[name] != null
            )
                mapOf(
                    "exists" to row.values["${name}_exists"],
                    "bytes" to (row.values["${name}_bytes[..]"] ?: emptyList<Byte>()),
                )
            else row.values.getValue(name)
        }
    }

    private fun observeArguments(input: InputCase, args: kotlin.Array<Any?>): Map<String, Any?> =
        buildMap {
            for ((i, entry) in parameters.withIndex()) {
                val (name, type) = entry
                val argument = args[i]
                put(
                    name,
                    if (type == Path::class.java) argument?.let { name }
                    else project(value = argument),
                )
                val base = name.removeSuffix("[..]")
                if (!type.isPrimitive) put("${base}_is_null", argument == null)
                if (!type.isPrimitive)
                    put("${base}_reference", (input[name] as? Map<*, *>)?.get("\$field") ?: "")
                if (type.isArray || CharSequence::class.java.isAssignableFrom(type))
                    put(
                        "${base}_length",
                        when (argument) {
                            null -> null
                            is CharSequence -> argument.length
                            else -> JavaArray.getLength(argument)
                        },
                    )
                if (type == Path::class.java) {
                    put("${name}_exists", (argument as? Path)?.let { Files.exists(it) } ?: false)
                    put("${name}_bytes[..]", JvmFiles.bytes(value = argument))
                }
            }
        }

    private fun project(value: Any?): Any? =
        when {
            value is Enum<*> -> value.name
            value is CharSequence -> value.toString()
            value != null && value.javaClass.isArray ->
                (0 until JavaArray.getLength(value)).map {
                    project(value = JavaArray.get(value, it))
                }
            else -> snapshotValue(value)
        }

    private fun observeState(
        side: String,
        args: kotlin.Array<Any?>,
        result: Any?,
    ): Map<String, Any?> = buildMap {
        for ((name, type) in mutableParameters) {
            val argument = args[call.argumentFields.indexOf(name)]
            val base = "${side}_${name.removeSuffix("[..]")}_after"
            if (type == Path::class.java) {
                put("${base}_exists", (argument as? Path)?.let { Files.exists(it) } ?: false)
                put("${base}_bytes[..]", JvmFiles.bytes(value = argument))
            } else {
                put(base + if (type.isArray) "[..]" else "", project(value = argument))
                put("${base}_is_result", argument != null && argument === result)
            }
        }
    }

    private data class InvocationOutcome(val value: Any?, val exceptionClass: String = "")

    private fun invoke(
        method: java.lang.reflect.Method,
        arguments: kotlin.Array<Any?>,
    ): InvocationOutcome =
        try {
            InvocationOutcome(method.invoke(null, *arguments))
        } catch (error: InvocationTargetException) {
            InvocationOutcome(null, error.cause!!.javaClass.name)
        }

    override fun prepare(specification: Path): VerificationProgram {
        val original = Path.of(options.sourceSpecification).toAbsolutePath()
        val temporary = Files.createTempFile(original.parent, ".refinement-", ".lsl")
        val methods =
            try {
                Files.writeString(temporary, Files.readString(specification))
                migrate(specification = temporary)
            } finally {
                Files.deleteIfExists(temporary)
            }
        return attach(methods = methods)
    }

    internal fun attach(methods: JvmMethods): VerificationProgram {
        fun method(type: Class<*>) =
            type.methods.single { method ->
                method.name == call.method &&
                    method.parameterTypes.map { it.name } == call.parameterTypes.map { it.name }
            }
        val source = method(methods.source)
        val target = method(methods.target)
        require(source != target) { "Source and target refer to the same method" }
        return object : VerificationProgram {
            override val planningEvidence = methods.evidence

            override fun close() = methods.close()

            override fun test(previous: List<InputCase>, seed: Long, runs: Int, directory: Path) =
                JazzerInputs.run(
                    options = options,
                    subject = subject,
                    call = call,
                    methods = methods,
                    previous = previous,
                    seed = seed,
                    runs = runs,
                    directory = directory,
                )

            override fun observe(inputs: List<InputCase>, directory: Path): List<Observation> {
                coverage?.reset()
                val rows = inputs.map { input ->
                    val a =
                        createArguments(
                            input = input,
                            types = source.parameterTypes.toList(),
                            directory = directory.resolve("source-files"),
                        )
                    val b =
                        createArguments(
                            input = input,
                            types = target.parameterTypes.toList(),
                            directory = directory.resolve("target-files"),
                        )
                    val features = observeArguments(input = input, args = a)
                    val original = invoke(method = source, arguments = a)
                    val generated = invoke(method = target, arguments = b)
                    val values =
                        features +
                            mapOf(
                                subject.resultField to project(value = original.value),
                                subject.targetResultField to project(value = generated.value),
                                subject.exceptionField to original.exceptionClass,
                                subject.targetExceptionField to generated.exceptionClass,
                            )
                    val sourceAlias =
                        original.value != null && a.isNotEmpty() && original.value === a[0]
                    val targetAlias =
                        generated.value != null && b.isNotEmpty() && generated.value === b[0]
                    val aliases =
                        if ("source_aliases_input" in subject.columns)
                            mapOf(
                                "source_aliases_input" to sourceAlias,
                                "target_aliases_input" to targetAlias,
                            )
                        else emptyMap()
                    val originalState =
                        observeState(side = "source", args = a, result = original.value)
                    val generatedState =
                        observeState(side = "target", args = b, result = generated.value)
                    val sameState =
                        valuesEqual(
                            a = originalState.mapKeys { it.key.removePrefix("source_") },
                            b = generatedState.mapKeys { it.key.removePrefix("target_") },
                        )
                    Observation(
                        matches =
                            valuesEqual(
                                a = project(value = original.value),
                                b = project(value = generated.value),
                            ) &&
                                original.exceptionClass == generated.exceptionClass &&
                                (aliases.isEmpty() || sourceAlias == targetAlias) &&
                                sameState,
                        values = values + aliases + originalState + generatedState,
                    )
                }
                coverage?.write(directory)
                return rows
            }
        }
    }

    override fun close() {
        coverage?.close()
    }
}
