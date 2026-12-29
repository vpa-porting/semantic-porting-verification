package ru.vpa.porting.verification.gradle

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.gradle.testkit.runner.GradleRunner

class VerificationPluginTest {
    @Test
    fun `run a configured corpus without compiling existing differential tests`() {
        val directory = Files.createTempDirectory("verification-consumer").toFile()
        val repository = System.getProperty("verification.testRepository")
        val version = System.getProperty("verification.testVersion")
        directory
            .resolve("settings.gradle.kts")
            .writeText(
                """
            pluginManagement {
                repositories {
                    maven { url = uri("$repository") }
                    gradlePluginPortal()
                    mavenCentral()
                    maven("https://jitpack.io")
                }
            }
            rootProject.name = "consumer"
        """
                    .trimIndent()
            )
        val sources = directory.resolve("corpus/source-demo/src/main/java").also { it.mkdirs() }
        sources
            .resolve("Api.java")
            .writeText(
                "public class Api { public static byte[] copyOf(byte[] data, int size) { return java.util.Arrays.copyOf(data, size); } }"
            )
        directory.resolve("corpus/specs").mkdirs()
        directory.resolve("corpus/specs/source.lsl").writeText("fixture")
        directory.resolve("src/test/java").mkdirs()
        directory
            .resolve("src/test/java/Broken.java")
            .writeText("Existing tests must not be compiled by verification.")
        val backend = directory.resolve("src/verification/java").also { it.mkdirs() }
        backend
            .resolve("ExampleBackend.java")
            .writeText(
                """
                import java.nio.file.Files;
                import java.util.Map;
                import ru.vpa.porting.verification.jvm.*;
                public class ExampleBackend implements JvmMigrationBackend {
                    public JvmMigrationResult migrate(JvmMigrationRequest request) {
                        try {
                            var output = request.getGeneratedDirectory().resolve("src/main/java");
                            Files.createDirectories(output);
                            Files.copy(request.getSourceDirectory().resolve("src/main/java/Api.java"), output.resolve("Api.java"));
                            return new JvmMigrationResult(1, 0, Map.of("backend", "fixture"));
                        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
                    }
                }
                """
                    .trimIndent()
            )
        directory
            .resolve("build.gradle.kts")
            .writeText(
                """
            plugins { id("ru.vpa.porting.verification") version "$version" }
            check(configurations.getByName("verificationImplementation").dependencies.any {
                it.name == "verification-jvm" && it.version == "$version"
            })
            verification {
                backendClass.set("ExampleBackend")
                javaVersion.set(JavaVersion.current().majorVersion.toInt())
                cases.set(2)
                coverage.set(false)
                corpus("sample", "corpus") {
                    sourceSpec.set("source.lsl")
                    targetSpec.set("target.lsl")
                    library.set("org.jetbrains.kotlin:kotlin-stdlib:2.1.10")
                    owner.set("java.util.Arrays")
                    method.set("copyOf")
                    parameter("data", "byte[]", listOf(null, byteArrayOf(1, 2)))
                    parameter("size", "int", listOf(0, 1, 2))
                    mode.set("differential")
                }
            }
        """
                    .trimIndent()
            )
        val result =
            GradleRunner.create()
                .withProjectDir(directory)
                .withArguments(
                    "verifySpecifications",
                    "--offline",
                    "--stacktrace",
                    "--gradle-user-home",
                    System.getProperty("verification.testGradleHome"),
                    "-PverificationRepository=$repository",
                )
                .build()
        assertTrue(result.output.contains(":verifySample"), result.output)
        assertFalse(result.output.contains(":compileTestJava"), result.output)
        assertFalse(result.output.contains(":testClasses"), result.output)
        val report =
            directory.resolve("build/spec-verification").walkTopDown().first {
                it.name == "report.md"
            }
        assertTrue(report.resolveSibling("differential/differences.jsonl").readText().isEmpty())
    }
}
