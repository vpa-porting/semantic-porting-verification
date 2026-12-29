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
                import java.util.List;
                import java.util.LinkedHashMap;
                import ru.vpa.porting.verification.jvm.*;
                public class ExampleBackend implements JvmMigrationBackend {
                    public List<JvmFunction> describe(java.nio.file.Path specification) {
                        var parameters = new LinkedHashMap<String, String>();
                        parameters.put("data", "byte[]");
                        parameters.put("size", "int");
                        return List.of(new JvmFunction("java.util.Arrays", "copyOf", parameters, false));
                    }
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
        val proxy =
            report.parentFile.resolve("programs").walkTopDown().first {
                it.name == "Api.java" && it.path.contains("/source/")
            }
        assertTrue(proxy.readText().contains("java.util.Arrays.copyOf(data, size)"))
        assertTrue(report.resolveSibling("method.json").readText().contains("data[..]"))
    }
}
