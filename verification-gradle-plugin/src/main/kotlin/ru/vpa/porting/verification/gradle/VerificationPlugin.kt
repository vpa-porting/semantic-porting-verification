package ru.vpa.porting.verification.gradle

import java.util.Properties
import javax.inject.Inject
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions

abstract class VerificationCheck @Inject constructor(private val checkName: String) : Named {
    override fun getName() = checkName
    abstract val adapterClass: Property<String>
    abstract val sourceSpecification: RegularFileProperty
    abstract val framework: Property<String>
    abstract val testMethod: Property<String>
    abstract val mode: Property<String>
    abstract val repair: Property<Boolean>
    init {
        framework.convention("direct")
        testMethod.convention("differential")
        mode.convention("infer")
        repair.convention(true)
    }
}

abstract class VerificationExtension @Inject constructor(objects: ObjectFactory) {
    val checks: NamedDomainObjectContainer<VerificationCheck> = objects.domainObjectContainer(VerificationCheck::class.java) {
        objects.newInstance(VerificationCheck::class.java, it)
    }
    abstract val daikonJar: RegularFileProperty
    abstract val outputDirectory: DirectoryProperty
    abstract val seed: Property<Long>
    abstract val cases: Property<Int>
    abstract val javaVersion: Property<Int>
    abstract val coverage: Property<Boolean>
    init { seed.convention(1927); cases.convention(200); javaVersion.convention(21); coverage.convention(true) }
}

class VerificationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply("java")
        val extension = project.extensions.create("verification", VerificationExtension::class.java)
        extension.outputDirectory.convention(project.layout.buildDirectory.dir("spec-verification/run-${System.currentTimeMillis()}"))
        val version = Properties().also { properties ->
            requireNotNull(javaClass.getResourceAsStream("/verification-version.properties")).use { properties.load(it) }
        }.getProperty("version")
        project.repositories.mavenCentral()
        project.repositories.maven { repository -> repository.setUrl("https://jitpack.io") }
        project.repositories.maven { repository ->
            repository.name = "SemanticPortingVerification"
            repository.setUrl(project.providers.gradleProperty("verificationRepository")
                .getOrElse("https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven"))
            repository.content { it.includeModule("ru.vpa.porting", "verification-core"); it.includeModule("ru.vpa.porting", "verification-jvm") }
            if (repository.url.host == "maven.pkg.github.com") repository.credentials { credentials ->
                credentials.username = project.providers.gradleProperty("gpr.user").orElse(project.providers.environmentVariable("GITHUB_ACTOR")).orNull
                credentials.password = project.providers.gradleProperty("gpr.key").orElse(project.providers.environmentVariable("GITHUB_TOKEN")).orNull
            }
        }
        project.dependencies.add("testImplementation", "ru.vpa.porting:verification-jvm:$version")
        val aggregate = project.tasks.register("verifySpecifications") { task ->
            task.group = "verification"
            task.description = "Runs the configured verification adapters and writes standalone reports."
        }
        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
        extension.checks.all { check ->
            require(check.name.matches(Regex("[A-Za-z][A-Za-z0-9_-]*"))) { "Invalid verification check name" }
            val suffix = check.name.split('-', '_').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
            val task = project.tasks.register("verify$suffix", JavaExec::class.java) { execution ->
                execution.group = "verification"
                execution.description = "Runs ${check.name} with its configured adapter."
                execution.dependsOn(project.tasks.named(sourceSets.getByName("test").classesTaskName))
                execution.classpath = sourceSets.getByName("test").runtimeClasspath
                execution.mainClass.set("ru.vpa.porting.verification.jvm.VerificationMain")
                execution.javaLauncher.set(toolchains.launcherFor { it.languageVersion.set(JavaLanguageVersion.of(extension.javaVersion.get())) })
                execution.doFirst {
                    fun value(name: String) = project.providers.gradleProperty("verification.$name").orNull
                    fun path(name: String) = value(name)?.let { project.file(it).absolutePath }
                    val supplied = path("sourceSpec")
                    val replay = path("replay")
                    val output = (value("output")?.let(project::file) ?: extension.outputDirectory.get().asFile).resolve(check.name)
                    val options = VerificationOptions(
                        sourceSpecification = check.sourceSpecification.get().asFile.absolutePath,
                        outputDirectory = output.absolutePath,
                        adapterClass = check.adapterClass.get(),
                        mode = if (supplied != null) "differential" else value("mode") ?: check.mode.get(),
                        daikonJar = path("daikonJar") ?: project.providers.gradleProperty("daikonJar").orNull?.let { project.file(it).absolutePath }
                            ?: extension.daikonJar.orNull?.asFile?.absolutePath,
                        replayDirectory = replay, suppliedSpecification = supplied, candidateSpecification = path("candidateSpec"),
                        seed = value("seed")?.toLong() ?: extension.seed.get(), cases = value("cases")?.toInt() ?: extension.cases.get(),
                        repair = value("repair")?.toBooleanStrict() ?: check.repair.get(),
                        coverage = value("coverage")?.toBooleanStrict() ?: extension.coverage.get(),
                        framework = check.framework.get(), testMethod = check.testMethod.get())
                    val config = project.layout.buildDirectory.file("verification-config/${check.name}.json").get().asFile
                    config.parentFile.mkdirs()
                    config.writeText(DaikonTrace.jsonText(options))
                    execution.setArgs(listOf(config.absolutePath))
                    println("Verification reports: $output")
                }
            }
            aggregate.configure { it.dependsOn(task) }
        }
    }
}
