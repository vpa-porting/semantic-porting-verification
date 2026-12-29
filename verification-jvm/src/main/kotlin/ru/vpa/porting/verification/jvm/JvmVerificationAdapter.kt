package ru.vpa.porting.verification.jvm

import java.lang.reflect.Array as JavaArray
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import org.objectweb.asm.Type
import ru.vpa.porting.verification.*

data class JvmCall(val owner: String, val method: String, val argumentFields: List<String>,
                   val parameterTypes: List<Class<*>>, val returnType: Class<*> =
                       Class.forName(owner, false, Thread.currentThread().contextClassLoader)
                           .getMethod(method, *parameterTypes.toTypedArray()).returnType) {
    init {
        require(argumentFields.size == parameterTypes.size && argumentFields.distinct().size == argumentFields.size)
        require(argumentFields.zip(parameterTypes).all { (name, type) -> !type.isArray || name.endsWith("[..]") })
    }
}
data class JvmMethods(val source: Class<*>, val target: Class<*>, val evidence: Map<String, String> = emptyMap())

/** The consumer supplies the migration hook and data; execution and analysis are shared. */
abstract class JvmVerificationAdapter(
    protected val options: VerificationOptions,
    id: String,
    private val call: JvmCall,
    private val learning: List<InputCase>,
    private val randomInput: (Random) -> InputCase,
    bindings: Map<String, String> = emptyMap(),
    metadata: Map<String, String> = emptyMap(),
    private val extraInputs: Map<String, String> = emptyMap(),
) : VerificationAdapter {
    // TODO: built-in projections for arbitrary objects/nested arrays, instance receivers,
    // post-call state, aliases between all arguments, async calls and void side effects.
    // These require an explicit VerificationProgram today, rather than guessed observations.
    private fun declared(type: Class<*>): String = if (type.isArray)
        declared(type.componentType).also { require(!it.endsWith("[]")) { "Project nested arrays explicitly" } } + "[]"
    else when (type.name) {
        "java.lang.String", "java.lang.CharSequence", "char", "java.lang.Character" -> "java.lang.String"
        "boolean", "java.lang.Boolean" -> "boolean"
        "long", "java.lang.Long" -> "long"
        "double", "float", "java.lang.Double", "java.lang.Float" -> "double"
        "int", "short", "byte", "java.lang.Integer", "java.lang.Short", "java.lang.Byte" -> "int"
        else -> error("Provide an explicit observation projection for ${type.name}")
    }
    private val arguments = call.argumentFields.zip(call.parameterTypes)
    private val columns = buildMap {
        for ((name, type) in arguments) {
            put(name, declared(type))
            if (!type.isPrimitive) put("${name.removeSuffix("[..]")}_is_null", "boolean")
            if (type.isArray || CharSequence::class.java.isAssignableFrom(type))
                put("${name.removeSuffix("[..]")}_length", "int")
        }
        putAll(extraInputs)
    }
    private val arrayResult = call.returnType.isArray
    private val resultSuffix = if (arrayResult) "[..]" else ""
    final override val subject = VerificationSubject(id, call.owner, call.method, columns + linkedMapOf(
        "source_result$resultSuffix" to declared(call.returnType), "target_result$resultSuffix" to declared(call.returnType),
        "source_exception" to "java.lang.String", "target_exception" to "java.lang.String") +
        if (arrayResult) mapOf("source_aliases_input" to "boolean", "target_aliases_input" to "boolean") else emptyMap(),
        columns.keys, buildMap {
            for ((name, type) in arguments) {
                val expression = bindings[name] ?: name.removeSuffix("[..]")
                put(name, expression)
                if (!type.isPrimitive) put("${name.removeSuffix("[..]")}_is_null", "$expression == null")
            }
            putAll(bindings)
        }, metadata, resultField = "source_result$resultSuffix", targetResultField = "target_result$resultSuffix")
    private val coverage = if (options.coverage) JvmCoverage(call.owner, call.method,
        Type.getMethodDescriptor(Type.getType(call.returnType), *call.parameterTypes.map(Type::getType).toTypedArray())) else null
    protected val sourceClassLoader: ClassLoader get() = coverage?.loader ?: Thread.currentThread().contextClassLoader
    protected abstract fun migrate(specification: Path): JvmMethods
    protected open fun arguments(input: InputCase, types: List<Class<*>>): kotlin.Array<Any?> =
        call.argumentFields.zip(types).map { (name, type) -> argument(input.getValue(name), type) }.toTypedArray()

    /** Recreate independent arguments, including replayed arrays, without a JSON object mapper. */
    private fun argument(value: Any?, type: Class<*>): Any? {
        if (value == null) { require(!type.isPrimitive); return null }
        if (type.isArray) {
            val items = snapshot(value) as List<*>
            return JavaArray.newInstance(type.componentType, items.size).also { array ->
                items.forEachIndexed { i, item -> JavaArray.set(array, i, argument(item, type.componentType)) }
            }
        }
        return when (type.name) {
            "boolean", "java.lang.Boolean" -> value as Boolean
            "byte", "java.lang.Byte" -> (value as Number).toString().toBigDecimal().byteValueExact()
            "short", "java.lang.Short" -> (value as Number).toString().toBigDecimal().shortValueExact()
            "int", "java.lang.Integer" -> (value as Number).toString().toBigDecimal().intValueExact()
            "long", "java.lang.Long" -> (value as Number).toString().toBigDecimal().longValueExact()
            "float", "java.lang.Float" -> (value as Number).toFloat()
            "double", "java.lang.Double" -> (value as Number).toDouble()
            "char", "java.lang.Character" -> value.toString().single()
            else -> value.also { require(type.isInstance(it)) { "Cannot use ${it.javaClass.name} as ${type.name}" } }
        }
    }
    override fun learningInputs() = learning
    override fun freshInputs(previous: List<InputCase>, seed: Long, count: Int) = uniqueInputs(previous, seed, count, randomInput)
    override fun replayInputs(rows: List<Observation>): List<InputCase> = rows.map { row ->
        (call.argumentFields + extraInputs.keys)
            .associateWith { row.values.getValue(it) }
    }

    override fun prepare(specification: Path): VerificationProgram {
        val original = Path.of(options.sourceSpecification).toAbsolutePath()
        val temporary = Files.createTempFile(original.parent, ".refinement-", ".lsl")
        val methods = try {
            Files.writeString(temporary, Files.readString(specification))
            migrate(temporary)
        } finally { Files.deleteIfExists(temporary) }
        fun method(type: Class<*>) = type.methods.single { method ->
            method.name == call.method && method.parameterTypes.map { it.name } == call.parameterTypes.map { it.name }
        }
        val source = method(methods.source)
        val target = method(methods.target)
        require(source != target) { "Source and target refer to the same method" }
        return object : VerificationProgram {
            override val planningEvidence = methods.evidence
            override fun observe(inputs: List<InputCase>, directory: Path): List<Observation> {
                coverage?.reset()
                val rows = inputs.map { input ->
                    val a = arguments(input, source.parameterTypes.toList())
                    val b = arguments(input, target.parameterTypes.toList())
                    val features = buildMap {
                        for ((i, entry) in arguments.withIndex()) {
                            val (name, type) = entry
                            val argument = a[i]
                            put(name, snapshot(argument))
                            val base = name.removeSuffix("[..]")
                            if (!type.isPrimitive) put("${base}_is_null", argument == null)
                            if (type.isArray || CharSequence::class.java.isAssignableFrom(type)) put("${base}_length", when (argument) {
                                null -> null; is CharSequence -> argument.length; else -> JavaArray.getLength(argument)
                            })
                        }
                        for (name in extraInputs.keys) put(name, snapshot(input.getValue(name)))
                    }
                    fun invoke(method: java.lang.reflect.Method, args: kotlin.Array<Any?>): Pair<Any?, String> =
                        try { method.invoke(null, *args) to "" }
                        catch (e: InvocationTargetException) { null to e.cause!!.javaClass.name }
                    val original = invoke(source, a)
                    val generated = invoke(target, b)
                    val values = features + mapOf(subject.resultField to snapshot(original.first),
                        subject.targetResultField to snapshot(generated.first),
                        subject.exceptionField to original.second, subject.targetExceptionField to generated.second)
                    val sourceAlias = original.first != null && a.isNotEmpty() && original.first === a[0]
                    val targetAlias = generated.first != null && b.isNotEmpty() && generated.first === b[0]
                    val aliases = if ("source_aliases_input" in subject.columns) mapOf(
                        "source_aliases_input" to sourceAlias, "target_aliases_input" to targetAlias) else emptyMap()
                    Observation(valuesEqual(original.first, generated.first) && original.second == generated.second &&
                        (aliases.isEmpty() || sourceAlias == targetAlias), values + aliases)
                }
                coverage?.write(directory)
                return rows
            }
        }
    }
    override fun close() { coverage?.close() }
}
