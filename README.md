# Semantic porting verification

Reusable differential testing, Daikon analysis, bounded LibSL refinement, and reports for library migration.

The repository contains three independently usable modules:

- `verification-core`: JSON observations, trace export, native Daikon API access, predicate evaluation, specification refinement, and reporting. It has no dependency on a migration frontend, JUnit, or a tested language.
- `verification-jvm`: reflective JVM execution, isolated JaCoCo coverage, and the command-line host. Other languages can implement the same core adapter contract and call their own compiler, process, device, or test framework.
- `verification-gradle-plugin`: configured checks and opt-in Gradle tasks. It does not change `test` or add CI workflows.

## Connect the Gradle plugin

Add the public Maven repository to `settings.gradle.kts`:

```kotlin
pluginManagement {
    repositories {
        maven("https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven")
        gradlePluginPortal()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

In `build.gradle.kts`:

```kotlin
plugins {
    id("ru.vpa.porting.verification") version "0.1.0-SNAPSHOT"
}

verification {
    daikonJar.set(layout.projectDirectory.file("tools/daikon.jar"))
    seed.set(1927)
    cases.set(200)
    checks.register("example") {
        adapterClass.set("example.ExampleAdapter")
        sourceSpecification.set(layout.projectDirectory.file("specs/source.lsl"))
        framework.set("direct")
        testMethod.set("differential")
    }
}
```

The plugin adds `verification-jvm` to `testImplementation`. Put the adapter in the consuming project's test sources. It needs a public constructor accepting `VerificationOptions`.

Run a check or all configured checks:

```sh
./gradlew verifyExample
./gradlew verifySpecifications
```

The host uses JDK 21 by default; `verification.javaVersion` changes it. Daikon runs in a separate JVM. Its API reader is bundled as source and compiled against the selected Daikon jar at runtime, so consumers do not need an extra source set or API classpath.

## Adapter boundary

An adapter supplies the behavior specific to a compiler or execution environment:

```kotlin
interface VerificationAdapter : AutoCloseable {
    val subject: VerificationSubject
    fun learningInputs(): List<InputCase>
    fun freshInputs(previous: List<InputCase>, seed: Long, count: Int): List<InputCase>
    fun replayInputs(rows: List<Observation>): List<InputCase>
    fun prepare(specification: Path): VerificationProgram
}

interface VerificationProgram : AutoCloseable {
    fun observe(inputs: List<InputCase>, directory: Path): List<Observation>
    val planningEvidence: Map<String, String>
}
```

`InputCase` is a map of JSON values. `VerificationSubject` declares observation types, input roles, bindings from observed features to LibSL expressions, and the source function to refine. `planningEvidence` records the actual backend's checks; the core does not claim an SMT proof on behalf of an arbitrary adapter.

For Java methods, extend `JvmVerificationAdapter` and implement its migration hook. The hook returns original and generated classes and evidence from the migration backend. The JVM module then handles argument decoding, method execution, values, exception classes, optional alias observations, and source-method coverage. Domain-specific input generation remains in the consumer.

The `framework` setting records the execution framework; the selected adapter implements its invocation. The built-in testing method is differential comparison. A non-JVM adapter can execute another language through JSON without using the JVM method adapter.

A real consumer with adapters for Commons Lang, MiGBase64, and hexutils is [java-migration-tool](https://github.com/vpa-porting/java-migration-tool/pull/4).

## Run modes

Properties override the extension for the selected check:

```sh
# Initial execution, native Daikon inference, and optional automatic refinement.
./gradlew verifyExample -PdaikonJar=/path/to/daikon.jar

# Execute a previously exported complete specification; no Daikon or repair search.
./gradlew verifyExample -Pverification.sourceSpec=/path/to/validated.lsl

# Reexecute saved inputs with frozen predicates; no Daikon inference.
./gradlew verifyExample -Pverification.replay=/path/to/validation

# Export observations and predicates without trying to refine the specification.
./gradlew verifyExample -Pverification.repair=false
```

`verification.output`, `verification.seed`, `verification.cases`, `verification.coverage`, and `verification.mode` also override settings. Use a specific check task when supplying a specification or replay directory in a project with multiple checks. Each run requires a fresh output directory; omitting it creates a timestamped directory under `build/spec-verification`.

For programmatic use, add `ru.vpa.porting:verification-core:0.1.0-SNAPSHOT` or `ru.vpa.porting:verification-jvm:0.1.0-SNAPSHOT` from the same Maven repository and call `VerificationSession(adapter, options).run()`.

## Reports and refinement

`report.md` links the complete differing inputs and both outcomes, the exact Daikon input/command, its raw and native API output, coverage when provided by the adapter, and complete source/candidate/validated `.lsl` files. No patch is generated. `failure.json` records execution failures; reports are finalized on failure as well.

The inference pipeline evaluates input predicates and bounded pairwise conjunctions. Refinement considers up to 16 guarded branches before existing semantic-action statement tails. Result expressions come from observed literals, input expressions, or existing specification expressions. Candidates are selected on saved cases; a new held-out set is evaluated once after selection. `validated.lsl` is exported only after the configured checks pass. If no differences are observed, the original specification can be copied unchanged. Unsupported repairs produce diagnostics and no validated copy.

The complete generated file preserves the original header, imports, other methods, names, and original statement tail. The backend adapter resolves imports in the source specification's environment. The JVM adapter handles this by temporarily placing the candidate beside the original specification, then removing it after preparation.

Coverage measures the original configured method. JaCoCo branch counts exclude exception edges. Input generation is seeded; coverage does not yet guide mutation. Finite test agreement and an accepted migration plan are evidence relative to the recorded observations and formal models, not a universal equivalence proof against a black box.

## Build and publish

```sh
./gradlew build
./gradlew publishAllPublicationsToValidationRepository  # build/maven-repository
./gradlew publishMavenRepository                       # tested artifacts -> maven branch
```

The public `maven` branch contains distribution artifacts separately from source changes and needs no GitHub Packages token for consumption. Publication uses ordinary Git push credentials. The optional GitHub Packages publication targets are also available for maintainers with the corresponding package permissions.

For local integration, pass `-PverificationRepository=file:///absolute/path/to/build/maven-repository` to the consumer. A checkout can also be used in `pluginManagement { includeBuild("../semantic-porting-verification") }` for plugin development.
