package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import org.jacoco.core.analysis.Analyzer
import org.jacoco.core.analysis.CoverageBuilder
import org.jacoco.core.data.ExecutionDataStore
import org.jacoco.core.data.ExecutionDataWriter
import org.jacoco.core.data.SessionInfoStore
import org.jacoco.core.instr.Instrumenter
import org.jacoco.core.runtime.LoggerRuntime
import org.jacoco.core.runtime.RuntimeData
import ru.vpa.porting.verification.DaikonTrace

/**
 * JVM adapter only. Uses the JaCoCo through an isolated loader; no agent is attached to the
 * application.
 */
class JvmCoverage(
    private val owner: String,
    private val method: String,
    private val descriptor: String,
) : AutoCloseable {
    private val parent = Thread.currentThread().contextClassLoader
    private val packagePrefix =
        owner.substringBeforeLast('.', "").let { if (it.isEmpty()) "" else "$it." }
    private val bytes =
        requireNotNull(parent.getResourceAsStream(owner.replace('.', '/') + ".class")).use {
            it.readAllBytes()
        }
    private val runtime = LoggerRuntime()
    private val data = RuntimeData()

    init {
        runtime.startup(data)
    }

    val loader =
        object : ClassLoader(parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (
                    if (packagePrefix.isEmpty()) name.contains('.')
                    else !name.startsWith(packagePrefix)
                )
                    return super.loadClass(name, resolve)
                synchronized(getClassLoadingLock(name)) {
                    val result =
                        findLoadedClass(name)
                            ?: run {
                                val raw =
                                    parent
                                        .getResourceAsStream(name.replace('.', '/') + ".class")
                                        ?.use { it.readAllBytes() }
                                        ?: return super.loadClass(name, resolve)
                                val loaded =
                                    if (name == owner) Instrumenter(runtime).instrument(raw, name)
                                    else raw
                                defineClass(name, loaded, 0, loaded.size)
                            }
                    if (resolve) resolveClass(result)
                    return result
                }
            }
        }

    fun reset() = data.reset()

    fun write(directory: Path) {
        val store = ExecutionDataStore()
        data.collect(store, SessionInfoStore(), false)
        val builder = CoverageBuilder()
        Analyzer(store, builder).analyzeClass(bytes, owner)
        val coverage =
            builder.classes.single().methods.single { it.name == method && it.desc == descriptor }
        val report =
            mapOf(
                "scope" to "original method",
                "class" to owner,
                "method" to method,
                "descriptor" to descriptor,
                "instrumentation" to "JaCoCo",
                "classSha256" to
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                "coveredBranches" to coverage.branchCounter.coveredCount,
                "totalBranches" to coverage.branchCounter.totalCount,
                "coveredLines" to coverage.lineCounter.coveredCount,
                "totalLines" to coverage.lineCounter.totalCount,
            )
        Files.writeString(directory.resolve("coverage.json"), DaikonTrace.jsonText(report))
        Files.writeString(
            directory.resolve("coverage.txt"),
            report.entries.joinToString("\n", postfix = "\n") { "${it.key}: ${it.value}" },
        )
        Files.newOutputStream(directory.resolve("coverage.exec")).use { out ->
            val writer = ExecutionDataWriter(out)
            data.collect(writer, writer, false)
        }
    }

    override fun close() = runtime.shutdown()
}
