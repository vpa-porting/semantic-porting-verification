package ru.vpa.porting.verification.gradle

import java.nio.file.Files
import org.gradle.testkit.runner.GradleRunner
import kotlin.test.Test
import kotlin.test.assertTrue

class VerificationPluginTest {
    @Test fun `resolve the published plugin marker and configure checks in a separate build`() {
        val directory = Files.createTempDirectory("verification-consumer").toFile()
        val repository = System.getProperty("verification.testRepository")
        val version = System.getProperty("verification.testVersion")
        directory.resolve("settings.gradle.kts").writeText("""
            pluginManagement {
                repositories {
                    maven { url = uri("$repository") }
                    gradlePluginPortal()
                    mavenCentral()
                    maven("https://jitpack.io")
                }
            }
            rootProject.name = "consumer"
        """.trimIndent())
        directory.resolve("sample.lsl").writeText("libsl \"1.0.0\"; library Example version \"1\";")
        directory.resolve("build.gradle.kts").writeText("""
            plugins { id("ru.vpa.porting.verification") version "$version" }
            check(configurations.getByName("testImplementation").dependencies.any {
                it.name == "verification-jvm" && it.version == "$version"
            })
            verification {
                checks.register("sample") {
                    adapterClass.set("example.SampleAdapter")
                    sourceSpecification.set(layout.projectDirectory.file("sample.lsl"))
                    mode.set("differential")
                }
            }
        """.trimIndent())
        val result = GradleRunner.create().withProjectDir(directory).withArguments(
            "verifySpecifications", "--dry-run", "--offline", "--stacktrace",
            "--gradle-user-home", System.getProperty("verification.testGradleHome"),
            "-PverificationRepository=$repository").build()
        assertTrue(result.output.contains(":compileTestJava SKIPPED"), result.output)
        assertTrue(result.output.contains(":verifySample SKIPPED"), result.output)
        assertTrue(result.output.contains(":verifySpecifications SKIPPED"), result.output)
    }
}
