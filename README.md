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
plugins { id("ru.vpa.porting.verification") version "0.4.0-SNAPSHOT" }

verification {
    backendClass.set("example.JavaMigrationBackend")
    daikonJar.set(layout.projectDirectory.file("tools/daikon.jar"))
    corpus("left", "SpecCorpus/commons-lang-to-jdk") {
        sourceSpec.set("commons-lang-weak-left.lsl")
        targetSpec.set("jdk.lsl")
        library.set("org.apache.commons:commons-lang3:3.19.0")
    }
}
```

The framework obtains method metadata from the source specification through the backend's `describe(Path)` method. The Java consumer reuses its existing LibSL parser and `toJavaType` mapper. It validates the native method in the real library JAR, creates a one-call Java proxy, migrates it, compiles both versions, and compares their results. There is no hand-written Api.java or required parameter list for this path.

If the source specification contains one function, selection is automatic. Otherwise select the modeled function:

```kotlin
function("subarray")
function("encodeToByte(byte[], boolean)")  // choose an overload
```

A fully qualified owner is accepted when several modeled classes have the same method name. Ambiguous selection fails with the modeled signatures; no overload is guessed.

The project supplies a `JvmMigrationBackend` in `src/verification/kotlin` (or Java in `src/verification/java`). `describe` returns the source model's owner, function name and ordered parameter names/types. `migrate` calls the actual migrator and returns migrated/skipped counts and evidence. The default interface implementation still supports explicit manual configuration. A real backend is in [java-migration-tool PR 4](https://github.com/vpa-porting/java-migration-tool/pull/4).

Generated proxies contain one source-library call, so the framework requires exactly one migrated call and zero skips. Their original and generated sources are retained under `<report>/programs/`; `method.json` records the resolved signature and input domains and is linked from the report.

Automatic domains currently support strings/CharSequence, byte arrays, booleans and integers. They cover null/empty values, UTF-16 examples, bounded integer boundaries and varied byte contents. Empty public static final byte-array fields are included as shared-reference inputs. The generator uses types rather than inferring domain semantics or proving specification preconditions. Complex objects, instance receivers and void/state-only operations require a custom adapter; unsupported cases fail explicitly.

Domains form a bounded Cartesian product. New inputs are generated independently with a recorded seed. The generator mixes short lengths, powers of two and random lengths up to an internal limit of 2048 bytes/code points. Strings mix characters from seed examples, ASCII and Unicode scalar values; no per-library alphabet or size configuration is required. Integers range over -1024..1024. These are generation budgets, not inferred function preconditions. Override a discovered seed domain with `inputs.put("len", listOf(-100, -1, 0, 1, 100))` when needed. For manually authored callers, set `sourceDirectory` and provide the complete `parameter(...)` list. Array notation is added internally. `staticField("package.Type.FIELD")` preserves a shared reference through replay. Mutable shared state requires a custom reset/isolation policy.

The library derives observations, null/length features, result/exception fields and array alias checks from the signature. Bindings for library semantic actions stay explicit if a repair needs derived features. Values are ordinary Kotlin/Java values; Gson is a private file codec. No library-specific generators or migration rules are embedded in the framework.

## Execute independently

```sh
./gradlew --refresh-dependencies verifyLeft -PdaikonJar=/path/to/daikon.jar
./gradlew verifySpecifications                         # all configured corpora
./gradlew verifyLeft -Pverification.mode=differential   # compare only; no Daikon jar required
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
5. `JvmCorpusAdapter.kt`: method discovery, proxy generation and migration boundary; `JvmCompiler.kt`: compilation/resource ownership; `JvmVerificationAdapter.kt` / `JvmCoverage.kt`: execution/observations.
6. `VerificationPlugin.kt`: Gradle wiring only.

The call path is `VerificationPlugin.apply` → `VerificationSession.main` → `JvmCorpusAdapter.resolveConfiguration` → backend `describe` → `VerificationSession.run` → `JvmVerificationAdapter.prepare` → `JvmCorpusAdapter.migrate/generateProxy` → backend `migrate` → `JvmCompiler.compileAndLoad` → `VerificationProgram.observe`.

The Java backend reuses `LSLParser.parse`, `LibModel.mkModel`, `toJavaType` and the top-level `porting.tool.migrate` function. The migrator resolves the source call with JavaParser, calls the existing core's `Solver.solve` and `buildMigrationPlan`, then `Generator.generate` emits the target Java code. It currently chooses the first returned plan. Neither `MainKt` nor the old `CorpusHarness`/JUnit/Jazzer pipeline is invoked by verification.

Both proxies are executed by reflection with independently reconstructed arguments. Comparison covers structural return values, exact exception classes, and whether an array result is the first argument by reference. Exception messages, arbitrary object state, post-call argument mutations and the complete alias graph are not compared. JaCoCo measures source-library coverage; it does not steer generation yet.

In infer mode, `DaikonTrace.write` exports labeled matches/mismatches and `runDaikon` invokes Daikon and its native invariant API. Daikon receives observations rather than program code. `generateCandidateConditions`/`evaluateConditions` assess predicates; `generateSpecificationRepairs` proposes bounded edits before semantic-action statement tails. Each candidate re-enters the real migration/compiler/execution path. Separate SMT predicate queries and causal localization are not implemented; placement is a heuristic validated against saved and disjoint test data.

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
