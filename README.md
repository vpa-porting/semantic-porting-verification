# Semantic porting verification

Differential testing, Daikon predicates, bounded LibSL refinement and standalone reports.

| Module | Owns | Does not depend on |
| --- | --- | --- |
| verification-core | Observations, comparison, predicates, refinement, reports | Tested language, migration frontend, JUnit |
| verification-jvm | Jazzer, Java compilation, invocation, coverage | CorpusHarness, existing differential tests |
| verification-gradle-plugin | Corpus configuration and independent tasks | testClasses, testRuntimeClasspath, existing fuzz tests |

## Configure a corpus

Add the Maven repository inside `pluginManagement.repositories` in settings.gradle.kts:

```kotlin
maven("https://raw.githubusercontent.com/vpa-porting/semantic-porting-verification/maven")
```

Keep gradlePluginPortal(), mavenCentral() and maven("https://jitpack.io") there as well.
In build.gradle.kts:

```kotlin
plugins { id("ru.vpa.porting.verification") version "0.11.0-SNAPSHOT" }

verification {
    backendClass.set("example.JavaMigrationBackend")
    corpus("left", "SpecCorpus/commons-lang-to-jdk") {
        sourceSpec.set("commons-lang-weak-left.lsl")
        targetSpec.set("jdk.lsl")
        library.set("org.apache.commons:commons-lang3:3.19.0")
    }
}
```

The framework calls the backend's `loadSpecifications(source, target)` at the first pipeline stage; `describe(Path)` supplies modeled method metadata. The Java consumer reuses its existing LibSL parser and `toJavaType` mapper. It validates the native method in the real library JAR, creates a one-call Java proxy, migrates it, compiles both versions, and compares their results. There is no hand-written Api.java or required parameter list for this path.

Without a selector, every modeled function and overload in the source specification is verified. Each gets its own proxy, migration plan, Jazzer process and report. One failure does not stop the remaining methods; the corpus task fails after writing the summary if any method failed. `report.md` and `methods.json` at the corpus root link all method results. Internal LibSL procedures are expanded by the existing parser, not called as library methods.

To verify a single modeled function, optionally select it:

```kotlin
function("subarray")
function("encodeToByte(byte[], boolean)")  // choose an overload
```

A fully qualified owner is accepted when several modeled classes have the same method name. Ambiguous selection fails with the modeled signatures; no overload is guessed.

The project supplies a `JvmMigrationBackend` in `src/verification/kotlin` (or Java in `src/verification/java`). `loadSpecifications` loads source/target models; `describe` returns the source model's owner, function name and ordered parameter names/types. The Java backend caches parsed models for reuse by migration. `migrate` calls the actual migrator and returns migrated/skipped counts and evidence. The default interface implementation still supports explicit manual configuration. A real backend is in [java-migration-tool PR 4](https://github.com/vpa-porting/java-migration-tool/pull/4).

Generated proxies contain one source-library call, so the framework requires exactly one migrated call and zero skips. Their original and generated sources are retained under `<report>/programs/`; `method.json` records the resolved signature and is linked from the report.

Jazzer 0.30.0 is the only built-in JVM input-generation engine. A standalone worker loads the already compiled original and target proxies and calls the same comparator as replay for every fuzz input. Coverage instrumentation is restricted to the source owner (including nested classes), so real source-library branches guide libFuzzer mutations. Mismatches are recorded rather than thrown, letting discovery continue; an explicit state signal distinguishes agreement from divergence. The parent fails differential-only runs after collecting all observations when any differ.

`FuzzedDataProvider` decodes String/CharSequence, byte[], char[], byte, char, int, boolean, enums and StringBuilder arguments. Nullable references and shared empty public static byte-array fields are included. Null/shared-reference choices are decoded before scalars/enums, then variable-size contents. Payload sizes are fuzzed separately so several variable-size arguments can receive data. Internal limits (2048 bytes/characters, bounded integers and raw-input length) constrain resource usage; they are not inferred library contracts. There is no Cartesian product or Java Random generator, nor per-library alphabet/size configuration. Other complex objects and receivers need an explicit platform adapter.

Path arguments use ordinary `exists`/`bytes` descriptors and independent file sandboxes for the original and generated calls. The generator covers null paths and present/missing distinct regular files; OpenOption[] values use StandardOpenOption constants. Reports retain pre/post file existence and bytes, including partial changes before exceptions. File aliasing, directories, permissions and mid-stream I/O failures are outside this built-in input domain. Void calls require at least one observed mutable argument. Missing files have one canonical descriptor so generated inputs remain unique after replay.

`verification.cases` is the libFuzzer execution budget per phase (10,000 by default), not an exact number of unique inputs. `jazzer.json` records actual executions, accepted unique inputs and differences. Duplicate inputs and inputs from previous phases are excluded from the saved dataset, while fuzzing continues with coverage feedback. A held-out phase with no new inputs fails explicitly rather than claiming validation. Each phase retains its raw corpus, configuration, command, log, coverage report and live observations.

For manually authored callers, set `sourceDirectory` and provide parameter names/types. Mutable shared state requires a custom reset/isolation policy.

The library derives observations, null/length features, result/exception fields and array alias checks from the signature. Bindings for library semantic actions stay explicit if a repair needs derived features. Values are ordinary Kotlin/Java values; Gson is a private file codec. No library-specific generators or migration rules are embedded in the framework.

## Execute independently

```sh
./gradlew verifyLeft
./gradlew verifySpecifications                         # all configured corpora
./gradlew verifyLeft -Pverification.mode=differential   # compare only; no Daikon jar required
./gradlew verifyLeft -Pverification.repair=false        # observe and infer only
./gradlew verifyLeft -Pverification.replay=/path/to/validation
./gradlew verifyLeft -Pverification.sourceSpec=/path/to/validated.lsl
./gradlew verifyLeft -Pverification.candidateSpec=/path/to/updated.lsl
./gradlew verifyMigbase64 -Pverification.mode=differential
./gradlew verifyMigbase64 -Pverification.mode=differential '-Pverification.function=decode(char[])'
```

The plugin resolves the official Daikon 5.9.2 distribution through an isolated `verificationDaikon` Gradle configuration and extracts its JAR into Gradle's cache. The first inference run downloads the versioned ZIP (about 100 MB); subsequent runs reuse the cache. Differential-only and replay runs do not resolve this dependency. Daikon runs in a separate process and is not added to the application or verification runtime classpath. To use a local JAR instead, set `verification.daikonJar` or pass `-PdaikonJar=/path/to/daikon.jar`; no automatic download occurs with an override.

`verification.seed`, `verification.cases`, `verification.output`, `verification.coverage`, `verification.mode` and the optional `verification.function` selector override settings. The execution budget applies to each method. To replay a batch method's saved observations, select its full overload signature and pass that method's phase directory; its observation ID stays the same in batch and selected runs. Use a fresh output directory per run. The JVM defaults to Java 21, configurable with `javaVersion`. The verifier compiles `main` and its own `verification` source set. It neither compiles nor executes existing tests; ordinary test/fuzz tasks do not run the verifier.

`result.json` and the report headline distinguish `PASSED`, `DIFFERENCES_FOUND` and `ERROR`. Successful Daikon execution alone does not mean verification passed. With repair disabled, remaining differences still make the CLI/Gradle task fail after saving the analysis. The language-neutral `VerificationSession.run()` returns the typed result; technical errors throw. Corpus summaries use the same result.

The typed refinement status explains where processing stopped: `NO_SEPARATOR` (no fully observed bound guard separates the saved groups or identifies a uniform exceptional outcome), `NO_LEGAL_CANDIDATE` (no legal expression/location or modeled exception action), `CANDIDATE_COMPILE_ERROR`, `CANDIDATE_PREPARATION_ERROR`, `CANDIDATE_REJECTED` (saved tests), or `VALIDATION_FAILED` (held-out/final checks). Successful cases report `UNCHANGED` or `VALIDATED`; disabled and direct supplied-specification checks are separate. Compiler/preparation failures yield an overall `ERROR`, while detected behavioral differences remain recorded. The report includes the reason and a short error summary; `refinement.json` retains every attempt and full diagnostics. A missing after-count means no accepted candidate, not that refinement was silently disabled.

For a generated or supplied candidate, saved observations are replayed first. A held-out baseline dataset then checks the candidate without influencing selection. Finally, the complete `candidate.lsl` is migrated/compiled again and the rebuilt candidate receives its own fresh Jazzer run under `refinement/differential`; all earlier inputs are excluded. Only success in every stage exports `validated.lsl`. A failed final run is retained and never triggers selection of another candidate. `verification.sourceSpec` directly tests an externally updated specification; `verification.candidateSpec` tests it against the baseline through refinement even when automatic repair is disabled.

For another language/platform, implement `VerificationAdapter` / `VerificationProgram` in the core and call `VerificationSession.run()`. The corpus DSL above is the ready-made JVM integration. The JVM corpus adapter requires `framework = "jazzer"` (the default). For other platforms, `VerificationProgram.test` integrates the chosen generation/execution engine and `observe` replays explicit inputs. The built-in `testMethod` is differential comparison.

## Read the implementation

1. `Verification.kt`: values, options and the language-neutral adapter contract.
2. `VerificationSession.kt`: the nine visible pipeline stages; `VerificationExecution.kt`: datasets/resources/artifacts; `SpecificationRefinement.kt`: separate candidate generation and differential validation.
3. `PredicateChecks.kt` / `SpecificationRepair.kt`: conditions and placement before semantic actions.
4. `DaikonTrace.kt` / `DaikonPredicates.java` / `VerificationReport.kt`: native input/output and reports; `DaikonPredicateCatalog.java`: every native class listed explicitly with its converter or TODO.
5. `JvmCorpusRunner.kt`: all-method dispatch and corpus summary; `JvmCorpusAdapter.kt`: method discovery, proxy generation and migration boundary; `JvmCompiler.kt`: compilation/resource ownership; `JvmVerificationAdapter.kt`: shared comparison; `JvmFiles.kt`: file reconstruction; `JazzerInputs.kt`: standalone fuzz worker and input decoding; `JvmCoverage.kt`: coverage for explicit replay.
6. `VerificationPlugin.kt`: Gradle wiring only.

The nine stages in `VerificationSession.run` are: load models → generate/compile test classes → fuzz → partition matches/mismatches → infer Daikon predicates → **TODO: separate SMT predicate queries** → generate candidate specifications → differential validation → report. Differential-only mode stops before inference. Replay reuses saved inputs/predicates.

The Java backend reuses `LSLParser.parse`, `LibModel.mkModel`, `toJavaType` and the top-level `porting.tool.migrate` function. The migrator resolves the source call with JavaParser, calls the existing core's `Solver.solve` and `buildMigrationPlan`, then `Generator.generate` emits the target Java code. It currently chooses the first returned plan. Neither `MainKt` nor the old `CorpusHarness`/JUnit/Jazzer pipeline is invoked by verification.

Both proxies are executed by reflection with independently reconstructed arguments. Comparison covers structural return values, exact exception classes, post-call arrays/StringBuilder contents, file existence/bytes and whether the result aliases each array/builder argument. These states are recorded even when a call throws. Exception messages, arbitrary object state and the complete alias graph are not compared. Jazzer source instrumentation guides generation and supplies fuzz coverage reports; isolated JaCoCo probes measure explicit replay datasets.

In infer mode, `DaikonTrace.write` exports labeled matches/mismatches and `runDaikon` invokes Daikon and its native invariant API. Daikon receives observations rather than program code. `generateCandidateConditions`/`evaluateConditions` assess predicates; native confidence/printing flags remain metadata rather than excluding candidates from explicit validation. Refinement requires LibSL bindings for every variable used in a guard; `generateSpecificationRepairs` proposes bounded edits before semantic-action statement tails. Each candidate re-enters the real migration/compiler/execution path. Separate SMT predicate queries and causal localization are not implemented; placement is a heuristic validated against saved and disjoint test data.

`report.md` links all differing inputs and both outcomes, coverage, exact Daikon inputs/commands, native predicates and full original/candidate/validated .lsl files. No patch is generated. Reports are finalized on failure as well.

All native invariant instances are exported. `DaikonPredicateCatalog.java` explicitly lists every concrete Daikon 5.9.2 invariant class: 21 supported entries and 253 unsupported entries with individual TODOs. The native test compares the catalog with the supplied JAR. Newly covered properties are positive integers, scalar equality/range suppressors (including 0..63), and boolean NonZero. Exact range boundaries and boolean conversions are checked against the real Daikon API. Unsupported floating-point, sequence and arithmetic semantics remain visible; LibSL loops are never invented.

The main report summarizes unconverted properties in one sentence and links the full `predicates.json` and `predicate-support.json`. `evaluation.json` / `evaluation.txt` list structured input conditions associated with differences, assessed on actual observations; self-comparisons and conditions covering all matching observations are removed from this view. The raw export remains unchanged in scope. Conditions are correlations, not demonstrated causes or automatically accepted contracts.

Current repair tries input atoms/pairs and at most 16 guarded edits before semantic-action statement tails, including before an enclosing conditional. It reuses literals, matching inputs or existing expressions. The existing LibSL AST tracks each referenced declaration: a reused local must be initialized, visible in the destination block and resolve to the same declaration. Sibling branches and shadowed variables cannot supply a value. Uninitialized locals are conservatively excluded even if assigned later. Overloads are narrowed by modeled parameter names; ambiguity yields no repair rather than editing an arbitrary declaration. State synthesis and larger rule compositions remain unsupported; exception entry guards use the model bindings described below. Selection uses saved cases, followed by held-out replay and the independent final differential run. Finite agreement and an accepted SMT migration plan are evidence relative to observations/models, not a proof against a black box.

## Required next-release work

Separate SMT predicate queries are the next development stage before a non-snapshot release:

- Check reachability and redundancy of a predicate in the selected specification context.
- Check its relationship to modeled semantic-action preconditions.
- Generate admissible inputs on which competing predicates disagree, then execute both real programs.

Record SAT/UNSAT/UNKNOWN, formulas and witnesses. A solver result alone must not be presented as truth about the original black-box function. Missing action models must remain unsupported. These queries are not implemented by the current migration-plan check.

## Build

```sh
./gradlew build
./gradlew :verification-core:test                        # includes the native Daikon API test
./gradlew publishAllPublicationsToValidationRepository  # build/maven-repository
```

For local integration, pass `-PverificationRepository=file:///absolute/path/to/build/maven-repository` to the consumer. Public distribution uses the separate Maven artifact branch. The testing library contains no Git publisher or CI workflow.

Exceptional outcomes use exact exception types from the source observations and the target model's `@Throws` bindings. The Java backend recognizes unconditional zero-argument wrappers containing exactly one terminal action, checks that the same zero-argument `@Terminal` action is declared in the source vocabulary (including imports), and passes this metadata to the framework. There is no exception-name/action-name table. Unmapped exception types are listed in `refinement.json`; they are never substituted with a superclass or another exception.

For an exceptional outcome, a candidate wraps the complete original function body in `if (guard) { action EXISTING_ACTION(); } else { original body }`. The guard uses only entry-visible parameters and bound pre-state predicates. All observations satisfying it must show the same source exception; old matching exceptional cases may also satisfy it. The search tries at most 16 candidates and accepts only a candidate with zero saved differences and no changes outside its guard, followed by independent checks. Exceptions with constructor arguments, multiple new branches and placement within a composition of actions remain unsupported. A candidate is a tested hypothesis, not a proof of completeness.

Inference runs with differences also export `annotated.lsl`: a full source copy with review comments beside the selected method. This works with automatic repair disabled and when refinement reports NO_SEPARATOR. Comments retain up to five ranked input hypotheses with observed match/mismatch coverage, unknown counts and missing LibSL bindings, plus compact exception-model gaps and up to two unconverted native hypotheses. The existing assessment ranking is reused; the full native export remains available.

An observation name such as `data_length` is not automatically a LibSL variable. The binding filter excludes it only from executable repair guards until an explicit modeled expression is available; predicates.json still retains the invariant. Review comments do not assert that a correlation is a missing contract, change runtime behavior or make verification pass. The report links annotated.lsl separately from validated.lsl. Grammar lookup is shared with repair generation; ambiguous method locations receive a labeled file-header comment instead of an edit to an arbitrary overload.
