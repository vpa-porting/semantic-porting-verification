package ru.vpa.porting.verification.gradle

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.gradle.testkit.runner.GradleRunner
import ru.vpa.porting.verification.DaikonTrace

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
        directory
            .resolve("corpus/specs/source.lsl")
            .writeText("libsl \"1.0.0\"; library Fixture version \"1\";")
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
                    public Map<String, List<String>> exceptionActions(java.nio.file.Path source, java.nio.file.Path target) {
                        return Map.of("example.InputRejected", List.of("REJECT_INPUT"));
                    }
                    public List<JvmFunction> describe(java.nio.file.Path specification) {
                        return List.of("byte[]", "char[]").stream().map(type -> {
                            var parameters = new LinkedHashMap<String, String>();
                            parameters.put("data", type);
                            parameters.put("size", "int");
                            return new JvmFunction("java.util.Arrays", "copyOf", parameters, false);
                        }).toList();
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
                    function("copyOf(byte[], int)")
                    mode.set("differential")
                }
            }
            tasks.named("verifySample") {
                doLast {
                    val daikon = configurations.getByName("verificationDaikon")
                    val automatic = providers.gradleProperty("verification.mode").orNull == "infer" &&
                        !providers.gradleProperty("daikonJar").isPresent
                    check(daikon.state.toString() == if (automatic) "RESOLVED" else "UNRESOLVED")
                    check(!configurations.getByName("verificationRuntimeClasspath").files.any {
                        it.name == "daikon.jar" || it.extension == "zip"
                    })
                }
            }
        """
                    .trimIndent()
            )
        fun verify(arguments: List<String>, fails: Boolean = false) =
            GradleRunner.create()
                .withProjectDir(directory)
                .withArguments(
                    listOf(
                        "verifySpecifications",
                        "--stacktrace",
                        "--gradle-user-home",
                        System.getProperty("verification.testGradleHome"),
                        "-PverificationRepository=$repository",
                    ) + arguments
                )
                .let { if (fails) it.buildAndFail() else it.build() }
        val result = verify(arguments = listOf("--offline"))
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
        assertTrue(report.resolveSibling("session.json").readText().contains("REJECT_INPUT"))

        val inference =
            verify(
                arguments =
                    listOf(
                        "-Pverification.mode=infer",
                        "-Pverification.repair=false",
                        "-Pverification.cases=100",
                        "-Pverification.output=build/inferred",
                    )
            )
        val learned = directory.resolve("build/inferred/sample/learn")
        assertTrue(learned.resolve("predicates.json").isFile, inference.output)
        val jar =
            assertNotNull(
                DaikonTrace.readObject(
                        directory.resolve("build/verification-config/sample.json").toPath()
                    )["daikonJar"]
            )
        verify(
            arguments =
                listOf(
                    "--offline",
                    "-Pverification.mode=infer",
                    "-Pverification.repair=false",
                    "-Pverification.cases=100",
                    "-Pverification.output=build/overridden",
                    "-PdaikonJar=$jar",
                )
        )
        assertTrue(directory.resolve("build/overridden/sample/learn/predicates.json").isFile)
        verify(
            arguments =
                listOf(
                    "--offline",
                    "-Pverification.function=",
                    "-Pverification.cases=100",
                    "-Pverification.output=build/batch",
                )
        )
        val methods =
            DaikonTrace.readJson(
                    text = directory.resolve("build/batch/sample/methods.json").readText(),
                    type = List::class.java,
                )
                .map { it as Map<*, *> }
        assertTrue(methods.size == 2 && methods.all { it["status"] == "PASSED" })
        assertTrue(directory.resolve("build/batch/sample/1-copyOf/report.md").isFile)
        assertTrue(directory.resolve("build/batch/sample/2-copyOf/report.md").isFile)
        verify(
            arguments =
                listOf(
                    "--offline",
                    "-Pverification.function=copyOf(char[], int)",
                    "-Pverification.replay=${directory.resolve("build/batch/sample/2-copyOf/differential")}",
                    "-Pverification.output=build/replayed",
                )
        )
        assertEquals(
            expected = 0,
            actual =
                (DaikonTrace.readObject(
                            directory.resolve("build/replayed/sample/replay/replay.json").toPath()
                        )["changedObservations"]
                        as Number)
                    .toInt(),
        )
        val backendFile = backend.resolve("ExampleBackend.java")
        backendFile.writeText(
            backendFile
                .readText()
                .replace(
                    "return new JvmMigrationResult",
                    """
                    var api = output.resolve("Api.java");
                    Files.writeString(api, Files.readString(api).replace("return java.util.Arrays.copyOf(data, size);", "return null;"));
                    return new JvmMigrationResult
                    """
                        .trimIndent(),
                )
        )
        verify(
            arguments =
                listOf(
                    "--offline",
                    "-Pverification.mode=infer",
                    "-Pverification.repair=false",
                    "-Pverification.cases=100",
                    "-PdaikonJar=$jar",
                    "-Pverification.output=build/differences",
                ),
            fails = true,
        )
        val resultDirectory = directory.resolve("build/differences/sample")
        assertEquals(
            "DIFFERENCES_FOUND",
            DaikonTrace.readObject(resultDirectory.resolve("result.json").toPath())["status"],
        )
        assertTrue(resultDirectory.resolve("learn/predicates.json").isFile)
        assertTrue(resultDirectory.resolve("annotated.lsl").isFile)
        assertFalse(resultDirectory.resolve("failure.json").exists())
    }
}
