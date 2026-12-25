# IntelliJ 2025.1 to 2026.3: what changed for an extension like the Optimus one

What landed in the IntelliJ Platform and in the Scala plugin over the 2025 and 2026 releases that a customization for a compiler-plugin-shaped Scala 2.13 monorepo (built with OBT, imported over BSP) can newly take part in, or has to adapt to.

## How to read this

Each item carries a marker for how it is sourced:

- **[src]** read in source: the Scala plugin's git history (`upstream/idea243.x` to `upstream/idea271.x`), the `intellij-community` repository at a release tag, or the open-source side of optimus-cirrus.
- **[doc]** read on a JetBrains primary page: the IntelliJ Platform SDK docs, the platform forum, or product help.
- **[sum]** seen only in a search-result summary. JetBrains blog pages refused automated fetches, so release-post content is in this class.
- **[inf]** an inference, not something read.

The reading was done by two research passes, one over the Scala plugin's history and one over the platform's documentation and source. Rechecked directly afterwards: the Scala version each release line is built with, the `canCompile` change (SCL-23352) and OBT's declared capabilities, OBT's resource URIs, and the date of the Scala 2 compiler-types commit. The other items have not been rechecked.

Nothing here was measured or run in an IDE. The Optimus IDE extension is closed source, so every statement about its effect on that extension is an inference from the open-source build tool and compiler plugin.

SDK doc pages are under `https://plugins.jetbrains.com/docs/intellij/`; forum threads under `https://platform.jetbrains.com/t/`.

## Timeline

| Release | IntelliJ Platform | Scala plugin |
|---|---|---|
| **2025.1** (251) | `invokeLater` and `Dispatchers.Main` no longer hold the write-intent lock [doc]. Completion returns partial results during indexing [doc]. `JvmLanguageDumbAware` and `IncompleteDependenciesService` appear, both experimental [src]. Last release of the generic BSP Marketplace plugin (`org.jetbrains.bsp`, 2025.1.2) [doc]. | Syntax-level annotators, inspections and keyword completion work during indexing (SCL-23124, SCL-21859) [src]. Types of Scala 2 whitebox macro expansions can be taken from scalac (SCL-23632) [src]. The BSP runner sends only targets that declare `canCompile` (SCL-23352) [src]. Incremental highlighting of the visible range, off by default (SCL-23216) [src]. `File` becomes `Path` in library extensions and in `evaluatorCompileHelper` [src]. |
| **2025.2** (252) | First background write actions; lock waits become cancellable [doc]. MCP server bundled, with an extension point for third-party tools [src]. LSP API free of charge [doc]. Bazel plugin GA [doc]. | Cancellation checks when iterating many modules (SCL-23957) [src]. Listeners at the end of indexing moved off the UI thread (SCL-23938) [src]. |
| **2025.3** (253) | VFS refresh and document commit in background write actions [doc]. One IDEA distribution instead of Community and Ultimate [doc]. `IdeProductMode` for split mode, experimental [doc]. | Compiler types on by default (SCL-24315) [src]. Debugger evaluators built in non-blocking read actions (SCL-24414) [src]. Structural Search for Scala (SCL-4599) [src]. A bundled injector for Scio's macro annotations, using `injectSupers` (SCL-24603) [src]. |
| **2026.1** (261) | Blocking `ReadAction.compute/run` deprecated in favour of cancellable forms [doc]. AWT event handlers lose write-intent [doc]. Debugger split into frontend and backend; `XDebuggerManager.newSessionBuilder` [src]. `ErrorReportSink` delivers plugin-attributed exceptions and freezes [doc]. | `bsp` and `testing-support` become public content modules (SCL-24490) [src]. Project metadata cached for compiler-based highlighting (SCL-24827) [src]. |
| **2026.2** (262) | Java 25 required for plugins [doc]. Suspending `writeAction` runs on a background thread; dumb-mode switches and workspace-model writes move there too [doc]. Test runner, service view and structure view become separate plugins that must be declared [doc]. | `getOrderEntriesForFile` replaced by workspace-model lookup (SCL-25550) [src]. BSP import freezes fixed (SCL-25215, SCL-25240) [src]. Synthetic class registration made cancellable (SCL-25281) [src]. Command completion (SCL-24924) [src]. Extension points for compile-server classpath and VM options removed [src]. |
| **2026.3** (263) | PSI trees become persistent and versioned [doc]. Debugger, external system and problems view extracted into modules that must be declared [doc]. Kotlin K2 loads third-party compiler plugins whose jar manifest declares a matching IDE build range [src]. | **All IDE modules compiled with Scala 3** (SCL-18840) [src]. Scheduling of compiler-based highlighting reworked (SCL-26007 to SCL-26010) [src]. New stub API with a stub version bump (SCL-23400) [src]. Extension point `typeHintFilter` [src]. Fastpass and Ammonite support removed [src]. |
| **2027.1** (271, in development) | `ModuleRootListener` callbacks may run in a background write action [doc]. JetBrains Focus announced: an IDE mode in which a project may never be fully indexed [doc, sum]. | Public modules renamed, PSI moved to a `scala-psi-impl` module (SCL-21681, SCL-26232) [src]. Debugger read-lock rules enforced: a debuggee request inside a read action is reported as an error (SCL-26387) [src]. Multi-module compiler-based highlighting over BSP had built nothing and recorded success; fixed (SCL-26186) [src]. |

The injector API itself, `SyntheticMembersInjector` with its five methods, did not change from 243 to 271 [src]. The Scala plugin added no extension point for the debugger, for AI tooling, for macros or for compiler-based highlighting in this period [src]. New participation in those areas goes through platform extension points.

## By theme

### Debugger

- `com.intellij.debugger.asyncStackTraceProvider` is a public platform extension point, present in every release from 2025.1. It replaces the rest of a stack with frames the plugin supplies [src]. This is the direct route to showing the logical callers of a `@node` in place of scheduler frames. The open-source Optimus tree already has the data model (`StackElemData`, `OptimusCutPoint` in `optimus/platform/projects/debugger`) [src].
- Without writing a plugin: `@Async.Schedule` and `@Async.Execute` mark where a task is captured and where it runs, and can be supplied as external annotations on the scheduler's enqueue and run methods [doc]. OBT's IntelliJ defaults include `disable-async-stack-traces` [src], so this may have been tried and turned off; worth asking why.
- Stepping over generated state-machine code, rendering node values and hiding synthetic members use public extension points (`extraSteppingFilter`, `nodeRenderer`, `syntheticProvider`, `frameExtraVarsProvider`, `positionManagerFactory`) [doc]. The Scala plugin registers its own implementations of these and an extension can register beside them [src]. Its only awareness of state machines is a name test for `$stateMachine$` [src].
- Kotlin's coroutine debugger view is built on internal extension points and is not reusable [src].
- `evaluatorCompileHelper` is a Scala plugin extension point whose documentation says it was added for proprietary plugins with non-standard builds: it compiles the expression typed into the debugger's evaluator. Backed by OBT, evaluation would use the real classpath and the entity plugin [src]. It is marked internal, and in 271 its module is not among the public ones [src].
- To adapt to: from 2026.1 `startSession` is deprecated for `newSessionBuilder` [src]; from 271 any custom position manager, evaluator or stepping filter must not talk to the debuggee inside a read action [src].

### AI and agents

- A third-party plugin can register its own tools with the IDE's built-in MCP server from 2025.2: depend on `com.intellij.mcpServer`, implement `McpToolset`, register it under `mcpServer.mcpToolset` [src, doc]. Tool sets are marked experimental by default, which hides them from the tool router; override that [src]. The API is Kotlin suspend functions.
- The server's built-in tools already include reading a file's problems, building the project, executing a run configuration and driving the debugger [doc]. So an OBT run configuration and Optimus inspections are usable by agents without further work, and false errors in Optimus-shaped code reach agents the same way they reach people [inf].
- AI Assistant has no plugin API of its own; JetBrains staff name MCP as the supported hook [doc].
- The Scala plugin's open-source tree contains no AI hook [src].

### Performance and freezes

- The platform's direction through 2026 is cancellable read actions and write actions off the UI thread. Code that holds a long non-cancellable read action delays every write, which is the usual freeze. Blocking `ReadAction.compute/run` is deprecated from 2026.1; from Scala the replacement is `ReadAction.nonBlocking()` [doc]. Swallowing `CancellationException`, including in a catch-all or `Try`, breaks cancellation [doc].
- `ErrorReportSink` (experimental, source present from the 261 line) hands a plugin the exceptions and freezes attributed to it, with thread dumps [doc]. For a plugin distributed in-house this is the way to collect freeze evidence from users' machines. The Marketplace freeze reports are not available to a plugin that is not on the Marketplace [doc].
- Scala plugin fixes that matter for a many-module project, by release: 252 SCL-23957, SCL-23938; 261 SCL-24827, SCL-24511; 262 SCL-25550, SCL-25215, SCL-25240, SCL-25281; 263 SCL-25208; 271 SCL-26384, SCL-26680, SCL-26486, SCL-26185 [src]. SCL-25550 is backported to 2025.3 in retronym/intellij-scala PR 21.
- From 2026.3, PSI is persistent and versioned, and state cached in plain fields on PSI can be stale [doc]. An extension should cache through the platform's cached-value mechanism or not at all.

### BSP and the build tool

- The generic BSP plugin stopped at 2025.1; its repositories are archived and development moved to the Bazel plugin. JetBrains' help attributes BSP client support to the Scala plugin [doc]. Which client OBT import uses is the first thing to establish.
- The Scala plugin's BSP import is full-sync only. A `buildTarget/didChange` notification triggers a full reimport [src]. There is no extension point on the resolver; the routes are data services on its keys, the three `bsp*Extension` points, or a separate task runner [src].
- Mismatches between OBT's BSP server and the stock client [src for each side, inf for the consequence]:
  - OBT declares `canCompile = false` for every target (`BspSyncer.scala`). Since 2025.1 the stock runner drops such targets, so a compile request would carry no targets.
  - OBT sends resource directories as `file:...?resource=true`. Converting a URI with a query to a path fails in the JDK, so the stock resolver would fail on them. This suggests the Optimus extension has its own resolver.
  - OBT does not implement clean, reload, dependency sources, test, run or main-class discovery.
- Phased sync exists for Gradle (`GradleSyncContributor`, experimental) and for Bazel (a first phase that is much faster, after which editing works), but not as a generic platform API [src, doc]. It is the pattern to aim at: names and source roots first, classpaths and generated sources second, with the project marked incomplete in between.
- The scalac options and `-Xplugin` jars from BSP are copied into the module's compiler settings. Nothing in the Scala plugin uses the presence of a compiler plugin to switch on an injector [src]. An extension could do that itself.

### Dumb mode

- Injectors are called during indexing; the only guard is on `needsCompanion`, and its condition is `!isValid && isDumb` [src]. An injector must therefore decide from annotation names and stubs, use no index lookup, and let `IndexNotReadyException` and `ProcessCanceledException` propagate.
- `JvmLanguageDumbAware` lets a JVM language opt in to dumb-mode support; Java and Groovy register it and the Scala plugin does not [src]. This is an upstream opportunity, not something an extension can fix.
- `IncompleteDependenciesService` marks a project as incomplete while dependencies are missing [src]. A build-tool importer could hold that state between sync phases so that unresolved references are not reported as errors [inf].
- Run configuration types and producers can be marked `DumbAware`, with `isEditableInDumbMode` for editing [doc], so OBT run configurations can work during indexing.
- Shared indexes are built in CI and downloaded [doc]. OBT already ships them (`SharedIndexesConfig.scala`) [src]. The 263 stub version bump means regenerating them on upgrade [inf].
- JetBrains Focus, announced December 2026, makes long-lived partial indexing a product direction [doc, sum]. The preparation is the same as for dumb mode: keep syntax-only features separate from index-backed ones.

### Macros and compiler-backed types

- Since 2025.1, and by default since 2025.3, the plugin can take the type of a whitebox macro expansion from scalac for Scala 2.12.13+ and 2.13.1+: its own compiler plugin reports types after typer and the IDE prefers them [src]. For a 2.13 code base with macros this may replace hand-written support. Two things are not established: whether it applies to 2.13 files when compiler-based highlighting for Scala 2 is off (the default), and whether the plugin coexists with the entity plugin in one scalac run.
- Kotlin K2 is the precedent for running the real compiler plugin in the IDE. From 2026.3 a third-party plugin jar loads if its manifest declares a matching IDE build range, and known first-party plugins are swapped for IDE-bundled copies [src]. The Scala plugin has its own typechecker, so the mechanism does not transfer; the contract does: the compiler plugin declares which IDE versions its IDE half supports.

## Risks to an existing extension

1. **2026.3 is compiled with Scala 3.** An extension compiled against the 2.13 build needs at least a rebuild and probably a port. This applies to injectors shipped inside libraries too, since they load with the Scala plugin's classloader as parent [src, inf]. JetBrains published a compatibility note under SCL-26052; it was not readable here.
2. **271 renames public modules and moves PSI classes** to another module, keeping packages [src].
3. **Platform modules must be declared**: test runner and service view from 2026.2; debugger, external system and problems view from 2026.3 [doc]. Missing declarations fail at class loading.
4. **Java 25 from 2026.2** [doc]. One jar for 2026.1 and 2026.2 needs Java 21 bytecode.
5. **Threading**: blocking read actions deprecated in 2026.1; debugger read-lock rules enforced in 271 [doc, src].
6. **Removed or changed extension points**: compile-server classpath and VM options (262); `File` to `Path` signatures (251); `BspProjectImportBuilder.setExternalBspWorkspace` (263) [src].
7. **Remote development**: in 271 resolve runs on the backend only, and a frontend has no library extensions [src].
8. **Case-class synthesis changed** in 2025.3 and 2026.2 (access modifiers and annotations on `apply`/`copy`), which can clash with members an injector adds to case classes [src, inf].
9. **A dependency on a non-bundled plugin cannot name a version range** [doc]. The Scala plugin and the extension have to be shipped as a matched pair, with a check at startup.

## Not established

- Which BSP client and which IDE versions the Optimus setup uses beyond 2025.2.2, and whether remote development is in use.
- The content of the JetBrains release posts for 2025.1 and 2025.2, of SCL-26052, and of the Focus announcement.
- Whether shared indexes cover the Scala plugin's stub indexes.
- An official recipe for running the platform test framework from a build tool other than Gradle. The artifacts are plain Maven coordinates in JetBrains' repositories (`com.jetbrains.intellij.platform:test-framework`, `test-framework-junit5`, `com.jetbrains.intellij.tools:ide-starter-squashed`) [doc]; the JVM options and sandbox layout have to be worked out.
