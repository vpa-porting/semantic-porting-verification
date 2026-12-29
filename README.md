# Semantic porting verification

Reusable differential testing, Daikon analysis, bounded LibSL refinement, and reports for library migration.

The repository contains three independently usable modules:

- `verification-core`: observations, trace export, native Daikon API access, predicate evaluation, specification refinement, and reporting. It has no dependency on a migration frontend, JUnit, or a tested language.
- `verification-jvm`: reflective JVM execution and isolated JaCoCo coverage. Other languages can implement the same core adapter contract and call their own compiler, process, device, or test framework.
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
    id("ru.vpa.porting.verification") version "0.1.1-SNAPSHOT"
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

`InputCase` is `Map<String, Any?>`: use ordinary values, without `JsonElement` or Gson conversions:

```kotlin
val input: InputCase = mapOf("input" to "abc", "len" to -1)
val predicate = Condition("len", "<=", -1)
check(predicate.test(input) == true)
```

Values can be null, numbers, booleans, strings, arrays, lists, and string-keyed maps. Mutable values are copied before execution. Arbitrary objects require an explicit projection. Gson is a private file codec, used only for reports, replay and configuration; it does not implement comparisons or decode live method arguments.

`VerificationSubject` declares observation types, input roles, bindings from observed features to LibSL expressions, and the source function to refine. `planningEvidence` records the actual backend's checks; the core does not claim an SMT proof on behalf of an arbitrary adapter.

For Java methods, extend `JvmVerificationAdapter` and implement its migration hook. The hook returns original and generated classes and evidence from the migration backend. Given a `JvmCall`, the library generates the observation schema, input roles, null/length features, result/exception fields and array alias checks. There are no manual `JvmField` declarations. The consumer supplies the migration hook, test data and LibSL bindings for library actions: these cannot be recovered reliably from a method signature.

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

For programmatic use, add `ru.vpa.porting:verification-core:0.1.1-SNAPSHOT` or `ru.vpa.porting:verification-jvm:0.1.1-SNAPSHOT` from the same Maven repository and call `VerificationSession(adapter, options).run()`.

## Reports and refinement

`report.md` links the complete differing inputs and both outcomes, the exact Daikon input/command, its raw and native API output, coverage when provided by the adapter, and complete source/candidate/validated `.lsl` files. No patch is generated. `failure.json` records execution failures; reports are finalized on failure as well.

`predicates.json` retains every invariant instance returned by the native API, including those Daikon would omit from printed output. Confidence/printing flags control which conditions enter repair search. Each unconverted instance has an explicit `todo` reason. `predicate-support.json` enumerates **every concrete invariant class in the selected jar**, including unregistered/disabled types. This runtime inventory also covers types introduced by another Daikon version, without maintaining a stale handwritten list.

Structured evaluation and LibSL guards currently support integer bounds/nonzero, integer relations, string equality/inequality, and scalar/string finite sets. Remaining native families are explicit TODOs: floating-point tolerance and special values, sequence/quantified properties, arithmetic relations, string operations and logical compositions. Class-level support does not imply support for every representation: pointer/hashcode observations have their own instance-level TODO. Sequence predicates are never replaced with invented LibSL loops.

The inference pipeline evaluates input predicates and bounded pairwise conjunctions. Refinement considers up to 16 guarded branches before existing semantic-action statement tails. Result expressions come from observed literals, input expressions, or existing specification expressions. Candidates are selected on saved cases; a new held-out set is evaluated once after selection. `validated.lsl` is exported only after the configured checks pass. If no differences are observed, the original specification can be copied unchanged. Unsupported repairs produce diagnostics and no validated copy.

The complete generated file preserves the original header, imports, other methods, names, and original statement tail. The backend adapter resolves imports in the source specification's environment. The JVM adapter handles this by temporarily placing the candidate beside the original specification, then removing it after preparation.

Coverage measures the original configured method. JaCoCo branch counts exclude exception edges. Input generation is seeded; coverage does not yet guide mutation. Finite test agreement and an accepted migration plan are evidence relative to the recorded observations and formal models, not a universal equivalence proof against a black box.

## Source map and checks

| File | Responsibility |
| --- | --- |
| `Verification.kt` | Public values and adapter contract |
| `VerificationSession.kt` | Execution stages, replay, validation and CLI |
| `DaikonTrace.kt` + `DaikonPredicates.java` | Native input/output and full predicate inventory |
| `PredicateChecks.kt` | Structured conditions and aggregation |
| `SpecificationRepair.kt` | Placement before semantic actions and complete LibSL generation |
| `VerificationReport.kt` | Report linking actual run artifacts |
| `JvmVerificationAdapter.kt` + `JvmCoverage.kt` | Java invocation, automatic observations and coverage |
| `VerificationPlugin.kt` | Gradle configuration and task registration |

The remaining files are focused tests and standard Gradle build/wrapper files. Publication-specific Git automation and a separate CLI file have been removed.

```sh
./gradlew build
./gradlew :verification-core:test -PdaikonJar=/path/to/daikon.jar # also checks the real API and registry
./gradlew publishAllPublicationsToValidationRepository  # build/maven-repository
```

The public `maven` branch contains distribution artifacts separately from source changes. Maintainers copy the standard Gradle Maven output to that branch; the testing library contains no Git publication code or CI workflow.

For local integration, pass `-PverificationRepository=file:///absolute/path/to/build/maven-repository` to the consumer. A checkout can also be used in `pluginManagement { includeBuild("../semantic-porting-verification") }` for plugin development.
