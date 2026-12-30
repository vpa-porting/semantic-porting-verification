package ru.vpa.porting.verification.gradle

import javax.inject.Inject
import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ProjectLayout
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import ru.vpa.porting.verification.DaikonTrace
import ru.vpa.porting.verification.VerificationOptions
import ru.vpa.porting.verification.jvm.JvmCorpusAdapter
import ru.vpa.porting.verification.jvm.JvmCorpusConfiguration

abstract class VerificationCheck @Inject constructor(private val checkName: String) : Named {
    override fun getName() = checkName

    abstract val corpus: DirectoryProperty
    abstract val sourceSpec: Property<String>
    abstract val targetSpec: Property<String>
    abstract val sourceDirectory: Property<String>
    abstract val library: Property<String>
    abstract val owner: Property<String>
    abstract val method: Property<String>
    abstract val parameters: MapProperty<String, String>
    abstract val bindings: MapProperty<String, String>
    abstract val expectedCalls: Property<Int>
    abstract val framework: Property<String>
    abstract val testMethod: Property<String>
    abstract val mode: Property<String>
    abstract val repair: Property<Boolean>

    init {
        sourceDirectory.convention("")
        parameters.convention(emptyMap())
        owner.convention("")
        method.convention("")
        bindings.convention(emptyMap())
        expectedCalls.convention(0)
        framework.convention("jazzer")
        testMethod.convention("differential")
        mode.convention("infer")
        repair.convention(true)
    }

    fun parameter(name: String, type: String) {
        val field = if (type.endsWith("[]") && !name.endsWith("[..]")) "$name[..]" else name
        parameters.put(field, type)
    }

    fun function(signature: String) {
        val qualifiedName = signature.substringBefore('(')
        owner.set(qualifiedName.substringBeforeLast('.', ""))
        method.set(qualifiedName.substringAfterLast('.') + signature.removePrefix(qualifiedName))
    }
}

abstract class VerificationExtension
@Inject
constructor(objects: ObjectFactory, private val layout: ProjectLayout) {
    val checks: NamedDomainObjectContainer<VerificationCheck> =
        objects.domainObjectContainer(VerificationCheck::class.java) {
            objects.newInstance(VerificationCheck::class.java, it)
        }
    abstract val backendClass: Property<String>
    abstract val daikonJar: RegularFileProperty
    abstract val outputDirectory: DirectoryProperty
    abstract val seed: Property<Long>
    abstract val cases: Property<Int>
    abstract val javaVersion: Property<Int>
    abstract val coverage: Property<Boolean>

    init {
        seed.convention(1927)
        cases.convention(10_000)
        javaVersion.convention(21)
        coverage.convention(true)
    }

    fun corpus(name: String, directory: String, configure: Action<VerificationCheck>) {
        checks.register(name) {
            it.corpus.set(layout.projectDirectory.dir(directory))
            configure.execute(it)
        }
    }
}

class VerificationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply("java")
        val extension = project.extensions.create("verification", VerificationExtension::class.java)
        extension.daikonJar.convention(defaultDaikonJar(project = project))
        extension.outputDirectory.convention(
            project.layout.buildDirectory.dir("spec-verification/run-${System.currentTimeMillis()}")
        )
        val version =
            requireNotNull(javaClass.`package`.implementationVersion) {
                "Missing plugin jar version"
            }
        project.repositories.mavenCentral()
        project.repositories.maven { it.setUrl("https://jitpack.io") }
        project.repositories.maven {
            it.setUrl(
                project.providers
                    .gradleProperty("verificationRepository")
                    .getOrElse(
                        "https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven"
                    )
            )
            it.content { content ->
                content.includeModule("ru.vpa.porting", "verification-core")
                content.includeModule("ru.vpa.porting", "verification-jvm")
            }
        }
        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val main = sourceSets.getByName("main")
        val verification = sourceSets.create("verification")
        verification.compileClasspath += main.output + main.compileClasspath
        verification.runtimeClasspath += main.output + main.runtimeClasspath
        project.dependencies.add(
            verification.implementationConfigurationName,
            "ru.vpa.porting:verification-jvm:$version",
        )
        val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
        val aggregate =
            project.tasks.register("verifySpecifications") {
                it.group = "verification"
                it.description = "Runs independent specification verification and writes reports."
            }
        extension.checks.all { check ->
            require(check.name.matches(Regex("[A-Za-z][A-Za-z0-9_-]*"))) {
                "Invalid verification check name"
            }
            val suffix =
                check.name.split('-', '_').joinToString("") {
                    it.replaceFirstChar(Char::uppercaseChar)
                }
            val libraries = project.configurations.create("verification${suffix}Libraries")
            project.dependencies.addProvider(libraries.name, check.library)
            val task =
                project.tasks.register("verify$suffix", JavaExec::class.java) { execution ->
                    execution.group = "verification"
                    execution.description =
                        "Verifies the ${check.name} corpus independently of test and fuzzTest."
                    execution.dependsOn(project.tasks.named(verification.classesTaskName))
                    execution.classpath = verification.runtimeClasspath + libraries
                    execution.mainClass.set("ru.vpa.porting.verification.jvm.JvmCorpusRunner")
                    execution.javaLauncher.set(
                        toolchains.launcherFor {
                            it.languageVersion.set(
                                JavaLanguageVersion.of(extension.javaVersion.get())
                            )
                        }
                    )
                    execution.doFirst {
                        fun value(name: String) =
                            project.providers.gradleProperty("verification.$name").orNull
                        fun path(name: String) = value(name)?.let { project.file(it).absolutePath }
                        val output =
                            (value("output")?.let(project::file)
                                    ?: extension.outputDirectory.get().asFile)
                                .resolve(check.name)
                        val configuration =
                            JvmCorpusConfiguration(
                                id = check.name.replace('-', '_'),
                                directory = check.corpus.get().asFile.absolutePath,
                                sourceDirectory = check.sourceDirectory.get(),
                                targetSpecification = check.targetSpec.get(),
                                backendClass = extension.backendClass.get(),
                                owner = check.owner.get(),
                                method = value("function") ?: check.method.get(),
                                parameters = check.parameters.get(),
                                bindings = check.bindings.get(),
                                libraries = libraries.files.map { it.absolutePath },
                                classpath = execution.classpath.files.map { it.absolutePath },
                                expectedCalls = check.expectedCalls.get(),
                            )
                        val configs =
                            project.layout.buildDirectory.dir("verification-config").get().asFile
                        configs.mkdirs()
                        val corpusConfig = configs.resolve("${check.name}-corpus.json")
                        corpusConfig.writeText(DaikonTrace.jsonText(configuration))
                        val supplied = path("sourceSpec")
                        val mode =
                            if (supplied != null) "differential"
                            else value("mode") ?: check.mode.get()
                        val replay = path("replay")
                        val options =
                            VerificationOptions(
                                sourceSpecification =
                                    check.corpus
                                        .file("specs/${check.sourceSpec.get()}")
                                        .get()
                                        .asFile
                                        .absolutePath,
                                outputDirectory = output.absolutePath,
                                adapterClass = JvmCorpusAdapter::class.java.name,
                                adapterConfiguration = corpusConfig.absolutePath,
                                mode = mode,
                                daikonJar =
                                    if (mode == "infer" && replay == null)
                                        path("daikonJar")
                                            ?: project.providers
                                                .gradleProperty("daikonJar")
                                                .orNull
                                                ?.let { project.file(it).absolutePath }
                                            ?: extension.daikonJar.get().asFile.absolutePath
                                    else null,
                                replayDirectory = replay,
                                suppliedSpecification = supplied,
                                candidateSpecification = path("candidateSpec"),
                                seed = value("seed")?.toLong() ?: extension.seed.get(),
                                cases = value("cases")?.toInt() ?: extension.cases.get(),
                                repair = value("repair")?.toBooleanStrict() ?: check.repair.get(),
                                coverage =
                                    value("coverage")?.toBooleanStrict()
                                        ?: extension.coverage.get(),
                                framework = check.framework.get(),
                                testMethod = check.testMethod.get(),
                            )
                        val config = configs.resolve("${check.name}.json")
                        config.writeText(DaikonTrace.jsonText(options))
                        execution.setArgs(listOf(config.absolutePath))
                        println("Verification reports: $output")
                    }
                }
            aggregate.configure { it.dependsOn(task) }
        }
    }
}

private fun defaultDaikonJar(project: Project): Provider<RegularFile> {
    project.repositories.ivy { repository ->
        repository.name = "DaikonDistribution"
        repository.setUrl("https://plse.cs.washington.edu/daikon/download/")
        repository.patternLayout { it.artifact("daikon-[revision].[ext]") }
        repository.metadataSources { it.artifact() }
        repository.content { it.includeModule("daikon.distribution", "daikon") }
    }
    val distribution =
        project.configurations.create("verificationDaikon") {
            it.isCanBeConsumed = false
            it.isTransitive = false
        }
    project.dependencies.add(distribution.name, "daikon.distribution:daikon:5.9.2@zip")
    return project.layout.file(
        project.provider {
            project
                .zipTree(distribution.singleFile)
                .matching { it.include("*/daikon.jar") }
                .singleFile
        }
    )
}
