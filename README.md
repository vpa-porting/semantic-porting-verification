# Semantic porting verification

Differential testing, Daikon predicates, bounded LibSL refinement and standalone reports.

| Module | Owns | Does not depend on |
| --- | --- | --- |
| verification-core | Observations, comparison, predicates, refinement, reports | Tested language, migration frontend, JUnit |
| verification-jvm | Input generation, Java compilation, invocation, coverage | CorpusHarness, existing differential tests |
| verification-gradle-plugin | Corpus configuration and independent tasks | testClasses, testRuntimeClasspath, Jazzer |

## Configure a corpus

Add the Maven repository inside `pluginManagement.repositories` in settings.gradle.kts:

```kotlin
maven("https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven")
```

Keep gradlePluginPortal(), mavenCentral() and maven("https://jitpack.io") there as well.
In build.gradle.kts:

```kotlin
plugins { id("ru.vpa.porting.verification") version "0.2.0-SNAPSHOT" }

verification {
    backendClass.set("example.JavaMigrationBackend")
    daikonJar.set(layout.projectDirectory.file("tools/daikon.jar"))
    corpus("left", "SpecCorpus/commons-lang-to-jdk") {
        sourceSpec.set("commons-lang-weak-left.lsl")
        targetSpec.set("jdk.lsl")
        sourceDirectory.set("source-left")
        library.set("org.apache.commons:commons-lang3:3.19.0")
        owner.set("org.apache.commons.lang3.StringUtils")
        method.set("left")
        parameter("str", "java.lang.String", listOf(null, "", "abc"))
        parameter("len", "int", listOf(-2, -1, 0, 1, 4))
        bindings.put("str_length", "action LENGTH(str)")
    }
}
```

The only project integration is a `JvmMigrationBackend` in `src/verification/kotlin` (or Java in `src/verification/java`). It receives source/generated directories, both specification paths and resolved library jars; it calls the actual migrator and returns migrated/skipped counts and evidence. The framework compiles and executes both programs itself. A real backend is in [java-migration-tool PR 4](https://github.com/vpa-porting/java-migration-tool/pull/4).

Array parameters use their plain names, for example `parameter("data", "byte[]", listOf(byteArrayOf(1, 2)))`; Daikon array notation is added internally.

Input domains form a bounded Cartesian product. New inputs are generated independently with a recorded seed. The built-in random generator supports strings, byte arrays, booleans and integers in -64..64. `maxSize` and `alphabet` configure arrays/strings. Other domains implement the existing adapter contract instead of falling back to guessed conversions. `staticField("package.Type.FIELD")` includes a shared library instance in a domain and preserves its reference during replay. Mutable shared state requires a custom reset/isolation policy.

The library derives observations, null/length features, result/exception fields and array alias checks from the configured parameters. Bindings for library semantic actions stay explicit. Values are ordinary Kotlin/Java values; Gson is a private file codec. No library-specific generators or migration rules are embedded in the framework.

## Execute independently

```sh
./gradlew verifyLeft -PdaikonJar=/path/to/daikon.jar
./gradlew verifySpecifications                         # all configured corpora
./gradlew verifyLeft -Pverification.repair=false        # observe and infer only
./gradlew verifyLeft -Pverification.replay=/path/to/validation
./gradlew verifyLeft -Pverification.sourceSpec=/path/to/validated.lsl
```

`verification.seed`, `verification.cases`, `verification.output`, `verification.coverage` and `verification.mode` override settings. Use a fresh output directory per run. The JVM defaults to Java 21, configurable with `javaVersion`. The verifier compiles `main` and its own `verification` source set. It neither compiles nor executes existing tests; ordinary test/fuzz tasks do not run the verifier.

For another language/platform, implement `VerificationAdapter` / `VerificationProgram` in the core and call `VerificationSession.run()`. The corpus DSL above is the ready-made JVM integration. The `framework` field records the adapter's execution framework; the built-in `testMethod` is differential comparison.

## Read the implementation

1. `Verification.kt`: values, options and the language-neutral adapter contract.
2. `VerificationSession.kt`: execution, replay, candidate selection and independent validation.
3. `PredicateChecks.kt` / `SpecificationRepair.kt`: conditions and placement before semantic actions.
4. `DaikonTrace.kt` / `DaikonPredicates.java` / `VerificationReport.kt`: native input/output and reports.
5. `JvmCorpusAdapter.kt`: corpus data and migration boundary; `JvmCompiler.kt`: compilation/resource ownership; `JvmVerificationAdapter.kt` / `JvmCoverage.kt`: execution/observations.
6. `VerificationPlugin.kt`: Gradle wiring only.

`report.md` links all differing inputs and both outcomes, coverage, exact Daikon inputs/commands, native predicates and full original/candidate/validated .lsl files. No patch is generated. Reports are finalized on failure as well.

All native invariant instances are exported. `predicate-support.json` inventories every concrete invariant class in the configured jar: Daikon 5.9.2 has 274 classes, 13 structured conversions and 261 explicit TODOs. Unsupported instances retain a reason. Floating-point tolerance, quantified sequences, arithmetic/composed predicates and unsupported representations are not silently accepted. LibSL loops are never invented.

Current repair tries input atoms/pairs and at most 16 guarded edits before semantic-action statement tails. It reuses literals, matching inputs or existing expressions. Selection uses saved cases; a disjoint dataset is evaluated once after selection. Finite agreement and an accepted SMT migration plan are evidence relative to observations/models, not a proof against a black box. Coverage is measured, but does not yet guide generation.

## Required next-release work

Separate SMT predicate queries are the next development stage before a non-snapshot release:

- Check reachability and redundancy of a predicate in the selected specification context.
- Check its relationship to modeled semantic-action preconditions.
- Generate admissible inputs on which competing predicates disagree, then execute both real programs.

Record SAT/UNSAT/UNKNOWN, formulas and witnesses. A solver result alone must not be presented as truth about the original black-box function. Missing action models must remain unsupported. These queries are not implemented by the current migration-plan check.

## Build

```sh
./gradlew build
./gradlew :verification-core:test -PdaikonJar=/path/to/daikon.jar
./gradlew publishAllPublicationsToValidationRepository  # build/maven-repository
```

For local integration, pass `-PverificationRepository=file:///absolute/path/to/build/maven-repository` to the consumer. Public distribution uses the separate Maven artifact branch. The testing library contains no Git publisher or CI workflow.
