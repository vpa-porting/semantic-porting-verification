import java.nio.file.Files
import java.util.concurrent.TimeUnit

plugins {
    kotlin("jvm") version "2.1.10" apply false
    `maven-publish`
}

// Public Maven distribution through the repository's separate artifact branch; no CI or package token.
tasks.register("publishMavenRepository") {
    group = "publishing"
    description = "Publishes the built Maven artifacts to the maven branch without changing source branches."
    dependsOn(subprojects.map { "${it.path}:publishAllPublicationsToValidationRepository" })
    dependsOn(subprojects.map { "${it.path}:check" })
    doLast {
        val remote = "https://github.com/vpa-porting/semantic-porting-verification.git"
        val work = Files.createTempDirectory(layout.buildDirectory.get().asFile.toPath(), "maven-publish-").toFile()
        fun git(vararg args: String, directory: File = work): String {
            val log = Files.createTempFile(layout.buildDirectory.get().asFile.toPath(), "git-", ".log").toFile()
            val process = ProcessBuilder(listOf("git") + args).directory(directory)
                .redirectErrorStream(true).redirectOutput(log).start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor()
                error("Git publication timed out; see $log")
            }
            val text = log.readText()
            check(process.exitValue() == 0) { "Git publication failed: $text" }
            return text.trim()
        }
        if (git("ls-remote", "--heads", remote, "maven").isNotEmpty())
            git("clone", "--quiet", "--branch", "maven", "--single-branch", remote, work.absolutePath, directory = projectDir)
        else {
            git("init", "-b", "maven")
            git("remote", "add", "origin", remote)
        }
        copy { from(layout.buildDirectory.dir("maven-repository")); into(work) }
        work.resolve("README.md").writeText("Maven artifacts for semantic-porting-verification. Source and reviews are in the main repository.\n")
        if (git("status", "--porcelain").isNotBlank()) {
            git("add", "--all")
            git("commit", "-m", "Publish verification ${project.version}")
            git("push", "origin", "HEAD:refs/heads/maven")
        }
        logger.lifecycle("Maven repository: https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven")
    }
}

allprojects {
    group = "ru.vpa.porting"
    version = rootProject.version
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}

subprojects {
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        repositories {
            maven {
                name = "Validation"
                url = rootProject.layout.buildDirectory.dir("maven-repository").get().asFile.toURI()
            }
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/vpa-porting/semantic-porting-verification")
                credentials {
                    username = providers.gradleProperty("gpr.user").orElse(providers.environmentVariable("GITHUB_ACTOR")).orNull
                    password = providers.gradleProperty("gpr.key").orElse(providers.environmentVariable("GITHUB_TOKEN")).orNull
                }
            }
        }
    }
}
