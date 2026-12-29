package ru.vpa.porting.verification.jvm

import com.google.gson.JsonElement
import java.lang.reflect.Array as JavaArray
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import org.objectweb.asm.Type
import ru.vpa.porting.verification.*

data class JvmCall(val owner: String, val method: String, val argumentFields: List<String>,
                   val parameterTypes: List<Class<*>>, val returnType: Class<*>)
enum class InputFeature { VALUE, IS_NULL, LENGTH, RAW }
data class JvmField(val name: String, val argument: Int, val feature: InputFeature = InputFeature.VALUE)
data class JvmMethods(val source: Class<*>, val target: Class<*>, val evidence: Map<String, String> = emptyMap())

/** The consumer supplies the migration hook and data; execution and analysis are shared. */
abstract class JvmVerificationAdapter(
    protected val options: VerificationOptions,
    final override val subject: VerificationSubject,
    private val call: JvmCall,
    private val fields: List<JvmField>,
    private val learning: List<InputCase>,
    private val randomInput: (Random) -> InputCase,
) : VerificationAdapter {
    private val coverage = if (options.coverage) JvmCoverage(call.owner, call.method,
        Type.getMethodDescriptor(Type.getType(call.returnType), *call.parameterTypes.map(Type::getType).toTypedArray())) else null
    protected val sourceClassLoader: ClassLoader get() = coverage?.loader ?: Thread.currentThread().contextClassLoader
    protected abstract fun migrate(specification: Path): JvmMethods
    protected open fun arguments(input: InputCase, types: List<Class<*>>): kotlin.Array<Any?> =
        call.argumentFields.zip(types).map { (name, type) ->
            val value = input.getValue(name)
            if (value.isJsonNull) null
            else if (type == CharSequence::class.java || type == String::class.java) value.asString
            else DaikonTrace.json.fromJson<Any?>(value, type)
        }.toTypedArray()
    override fun learningInputs() = learning
    override fun freshInputs(previous: List<InputCase>, seed: Long, count: Int) = uniqueInputs(previous, seed, count, randomInput)
    override fun replayInputs(rows: List<Observation>): List<InputCase> = rows.map { row ->
        (call.argumentFields + fields.filter { it.feature == InputFeature.RAW }.map { it.name })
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
                    fun value(value: Any?): JsonElement = DaikonTrace.json.toJsonTree(value)
                    val features = fields.associate { field ->
                        val argument = a[field.argument]
                        val observed = when (field.feature) {
                            InputFeature.VALUE -> argument
                            InputFeature.IS_NULL -> argument == null
                            InputFeature.RAW -> input.getValue(field.name)
                            InputFeature.LENGTH -> when (argument) {
                                null -> null
                                is CharSequence -> argument.length
                                is Collection<*> -> argument.size
                                else -> JavaArray.getLength(argument)
                            }
                        }
                        field.name to value(observed)
                    }
                    fun invoke(method: java.lang.reflect.Method, args: kotlin.Array<Any?>): Pair<Any?, String> =
                        try { method.invoke(null, *args) to "" }
                        catch (e: InvocationTargetException) { null to e.cause!!.javaClass.name }
                    val original = invoke(source, a)
                    val generated = invoke(target, b)
                    val values = features + mapOf(subject.resultField to value(original.first),
                        subject.targetResultField to value(generated.first),
                        subject.exceptionField to value(original.second),
                        subject.targetExceptionField to value(generated.second))
                    val sourceAlias = original.first != null && a.isNotEmpty() && original.first === a[0]
                    val targetAlias = generated.first != null && b.isNotEmpty() && generated.first === b[0]
                    val aliases = if ("source_aliases_input" in subject.columns) mapOf(
                        "source_aliases_input" to value(sourceAlias), "target_aliases_input" to value(targetAlias)) else emptyMap()
                    Observation(value(original.first) == value(generated.first) && original.second == generated.second &&
                        (aliases.isEmpty() || sourceAlias == targetAlias), values + aliases)
                }
                coverage?.write(directory)
                return rows
            }
        }
    }
    override fun close() { coverage?.close() }
}
