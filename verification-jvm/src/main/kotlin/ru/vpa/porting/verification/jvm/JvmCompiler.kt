package ru.vpa.porting.verification.jvm

import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import ru.vpa.porting.verification.VerificationCompilationException

/** Owns Java compilation and class loaders. Migration backends only produce source files. */
internal object JvmCompiler {
    fun compileAndLoad(
        sourceDirectory: Path,
        generatedDirectory: Path,
        outputDirectory: Path,
        classpath: List<Path>,
        wrapperClass: String,
        sourceParent: ClassLoader,
        evidence: Map<String, String>,
    ): JvmMethods {
        fun compile(directory: Path, output: Path): URLClassLoader {
            val files =
                Files.walk(directory.resolve("src/main/java")).use { paths ->
                    paths.filter { it.toString().endsWith(".java") }.sorted().toList()
                }
            require(files.isNotEmpty()) { "No Java sources in $directory" }
            Files.createDirectories(output)
            val compiler =
                requireNotNull(ToolProvider.getSystemJavaCompiler()) {
                    "Java compilation requires a JDK"
                }
            val diagnostics = DiagnosticCollector<JavaFileObject>()
            compiler.getStandardFileManager(diagnostics, null, null).use { manager ->
                val options =
                    listOf(
                        "-cp",
                        classpath.joinToString(File.pathSeparator),
                        "-d",
                        output.toString(),
                    )
                if (
                    !(compiler
                        .getTask(
                            null,
                            manager,
                            diagnostics,
                            options,
                            null,
                            manager.getJavaFileObjectsFromPaths(files),
                        )
                        .call())
                )
                    throw VerificationCompilationException(
                        message =
                            "Java compilation failed:\n${diagnostics.diagnostics.joinToString("\n")}"
                    )
            }
            val parent =
                if (directory == sourceDirectory) sourceParent
                else Thread.currentThread().contextClassLoader
            return URLClassLoader(arrayOf(output.toUri().toURL()), parent)
        }
        val sourceLoader = compile(sourceDirectory, outputDirectory.resolve("source-classes"))
        var targetLoader: URLClassLoader? = null
        try {
            targetLoader = compile(generatedDirectory, outputDirectory.resolve("target-classes"))
            val target = targetLoader
            return JvmMethods(
                sourceLoader.loadClass(wrapperClass),
                target.loadClass(wrapperClass),
                evidence,
            ) {
                try {
                    target.close()
                } finally {
                    sourceLoader.close()
                }
            }
        } catch (error: Throwable) {
            try {
                targetLoader?.close()
            } finally {
                sourceLoader.close()
            }
            throw error
        }
    }
}
