# Teaching the IntelliJ Scala plugin about a compiler plugin: a guide for the Optimus IDE extension

For the people who maintain the IDE side of the Optimus entity compiler plugin. It covers what the IDE has to be told and what it does not, how the hook behaves, rules that keep an injector correct and cheap on a very large code base, the cost of the current workarounds, delivery and version compatibility, automated testing, and what else an extension can take part in.

It is written from the open-source compiler plugin in optimus-cirrus and the Scala plugin source at the 2025.3 line. The Optimus IDE extension itself is not public, so where this guide says what the extension does, that is read from the support classes it uses in package `intellij.only`.

## 1. What the IDE needs to be told

The Scala plugin does not run scalac or its plugins while you type. It has its own model of declarations (PSI, backed by stubs for files that are not open) and its own resolver and typechecker over that model. An extension's job is to describe the declarations as the typechecker in scalac sees them.

Only changes made **before or during typer** matter. What the entity plugin does after typer cannot be referenced from user source, so resolution, typing and highlighting never need to hear about it. The debugger does: it maps source lines to the classes and methods that were generated, and decides which frames, fields and classes to hide. That is a separate job from the injector, covered in section 8.

| Tell the IDE | Example | Where in the entity plugin |
|---|---|---|
| Added parents | `@entity class` gains `Entity`; its companion gains `EntityCompanionBase[T]` or the keyed variants; `@event` gains `BusinessEvent`; `@embeddable` gains `Embeddable` and `EmbeddableCompanionBase` | `AdjustASTComponent` |
| Companions created when absent, and their factory methods | `Foo.apply`, `Foo.uniqueInstance` for entities, `uniqueInstance` only for events, copying parameter lists and defaults | `CompanionMethodsGenerator` |
| Property members on the companion | for `val x: R` or `@node def x: R` on `Foo`: `Foo.x`, a `PropertyInfo` typed from the member, used as `Foo.x := v` and `Foo.x.find(..)`. `x_info` for `@entity object` | `PropertyInfoProvider` (a namer plugin, not the AST rewrite) |
| Key accessors | `get`, `getOption`, `makeKey` and their typed forms on the companion of a class with `@key` | `CompanionMethodsGenerator` |
| Rewritten types | `A => B @node` is `NodeFunction1[A, B]` wherever it is written | `AdjustASTComponent.transformToNodeFunction` |
| Replaced members | `@async @givenAnyRuntimeEnv val x: T` in a non-entity becomes `def x: T` and `def x$queued: NodeFuture[T]` | `NodeSynthesis` |
| Added constructor parameter | `@event` classes gain a trailing `validTime: Instant = storeContext` and a member of that name | `AdjustASTComponent` |
| Other added members | `x$init()` on events, `backed$foo`, `foo$node` for `exposeArgTypes`, `foo$md`, `foo$reified` | `AdjustASTComponent` |

| Do not tell the IDE | Why |
|---|---|
| `foo$queued` and `foo$newNode` for `@node` and `@async` methods | generated after typer; the plugin's own comments say they are invisible to the typechecker |
| `x$impl`, `x$backing`, `argsHash`, `argsEquals` | after typer |
| `EntityImpl` and `BusinessEventImpl` as parents, the real `$info` | swapped in after pickler |
| Interning, `readResolve`, unpickling constructors | after typer |

Two things follow from the second table. First, because the typer sees `Entity` and not `EntityImpl`, members such as `$info` and `log` look abstract and unimplemented to the IDE; that is the reason for the fake parent trait discussed in section 4. Second, errors the plugin reports in its own later phases, such as `new Foo(..)` on an entity, cannot be produced by describing declarations. Those need an inspection, or compiler-based highlighting.

The compiler plugin matches annotations syntactically: a bare `@entity`, or a qualified name containing `optimus.platform` (`UntypedUtils`). The IDE side can and should do the same, which is what makes rule 1 below possible.

## 2. The hook

`SyntheticMembersInjector` is registered under the extension point `org.intellij.scala.syntheticMemberInjector`. Its API did not change between the 2024.3 and 2027.1 development lines.

| Method | Returns | How it is used |
|---|---|---|
| `injectFunctions(source)` | texts of `def`s | parsed with the class as context and added to its members |
| `injectMembers(source)` | texts of `val`s and other definitions | as above |
| `injectInners(source)` | texts of classes and objects | parsed inside the class body |
| `injectSupers(source)` | texts of types | appended after the written parents |
| `needsCompanionObject(source)` | Boolean | a companion is synthesized if none is written |

Behaviour worth knowing, all read from the implementation:

- **The method is called for every class, trait and object the IDE looks at**, including the synthesized companion. There is no registration by annotation. The first thing each method does must be a cheap test that returns empty for classes it does not care about.
- **Injected text is resolved from the class, not from inside its body.** Imports and nested types of the class are not in scope. Write types fully qualified from `_root_`.
- **An injected member never replaces a concrete member written in the class.** When both have the same signature the written one is kept. An injected concrete member does take precedence over an inherited abstract one, so injecting an implementation silences "must be abstract or implement".
- **`injectMembers` drops any result that has the `override` modifier**, without a message. `injectFunctions` does not.
- **Text that does not parse is reported as an IDE error** in the log, and the member is skipped.
- **Results are cached per class** and recomputed when the class or anything outside method bodies changes. An injector should hold no state of its own.
- **Injected members are not indexed.** They are found by resolve, by member completion, by Java code looking at the class, and by implicit search in the lexical scope or in a companion. They are not found by Go to Symbol, by import quick-fixes, by extension-method completion or by search on a short name. Injected parents are not in the inheritor index.
- **Injectors run during indexing.** See rule 5.
- **Errors inside injected text are silent.** Unresolved names or type errors in the text of an injected member are not reported anywhere; the member just has a wrong or missing type.

PR 22 on retronym/intellij-scala prototypes additions that are not upstream:

| Method | For | Entity plugin case |
|---|---|---|
| `promotedParameters` | a plain constructor parameter that becomes a member | none (`@data`-style plugins) |
| `hiddenMembers` | a written member that is removed or replaced | `@async val` becomes a `def` |
| `rewriteType` | a written type that is seen as another type | `A => B @node` is `NodeFunction1[A, B]` |
| `rewriteModifiers` | changed modifiers | `@key` and `@indexed` members are final |
| `rewriteConstructorParameters` | what callers of the primary constructor see | `@event` appends `validTime` |
| `sourceElement` | the written element an injected member stands for, for navigation, find usages and rename of named arguments | a descriptor and the member it describes; `apply` and the constructor |

Two test-time listeners come with them: one reports an injector that asks for a type while collecting (rule 2), the other an injector whose answer to a question about a class needs the answer to the same question (rule 3).

A third aid, `InjectedTextProblems.in(source)`, returns the errors in the text injected into a class, each with the injector it came from. The editor never shows these errors, because the text is in no file: the member just has a wrong or missing type. Call it in a test for every class of every case.

## 3. Rules for an injector

### Rule 1: decide from syntax

Test for the annotation by name, without resolving it. `ScAnnotationsHolder.findAnnotationNoAliases` compares the last segment of the annotation's name and is what the bundled injectors for Circe, Simulacrum and Derevo use. This matches what the compiler plugin does and costs nothing on classes without the annotation.

Do not call `isInheritor`, `supers` or anything that resolves a reference in order to decide whether a class is yours.

### Rule 2: never ask for a type while collecting members

This is the rule that matters most, and the one that is easiest to break, because the natural way to write `Foo.x: PropertyInfo[Foo, R]` is to ask the `val` for its type and print it.

When `R` is written in the source, copy the text of the type element. No inference is involved.

When `R` is inferred, asking for it runs type inference on the member's body, and that body can refer to the companion whose members are being collected:

```scala
@entity class Foo { val x = 1; def y = Foo.x; def z = Foo.y }
```

An injector that asks for each result type while collecting gives `Foo.z` the type `PropertyInfo[Foo, Any]`. The type it asked for was unknown at that moment because the collection had re-entered itself, and the fallback went into the text of the member. scalac gets `PropertyInfo[Foo, PropertyInfo[Foo, PropertyInfo[Foo, Int]]]`, because the plugin enters the name first and completes the type later.

The IDE has the same laziness available: a definition without a type annotation is typed from its body when something uses it, not when it is injected. So leave the type out and let the body say it:

```scala
val x = {
  def info[R](member: Foo => R): _root_.optimus.graph.PropertyInfo0[Foo, R] = ???
  info((entity: Foo) => entity.x)
}
```

The example project uses this form for the entity plugin's descriptors and gets the same types as scalac, including for members whose inferred type goes through the companion twice.

Errors inside injected text are not shown anywhere: a body that does not typecheck silently gets a wrong type. Generated text `(???: Foo).x`, without a space before the colon, is one such case: `???:` is a single operator identifier, the body has an error, and the member is typed with `Nothing` in place of the inferred type. `InjectedTextProblems.in` (section 2) reports it to a test, and a test that checks the type of each kind of injected member against scalac catches what is well typed but wrong.

The names of the companion's members are then known from syntax alone, and each type is worked out on first use, when the collection is complete. A real cycle between two members is reported on those members, as for any recursive definition without a type annotation.

`SyntheticMembersInjectorLazinessTest` in PR 22 has both injectors and both results. The PR also adds a listener, `SyntheticMembersInjector.onTypeRequestedWhileCollecting`, that a test can set to find out whether an injector asks for types while collecting.

### Rule 3: read the class's written members, not its computed ones

Inside an injector for class `C`, use `C.members`, `C.functions` and the constructor's parameters. These are the declarations as written. `allVals`, `allMethods`, signature lookups by name and `supers` are computed from the member collection that the injector is part of, and re-enter it.

The companion may read the class and the class may read the companion's written members, but not both directions through computed members.

Some questions that look syntactic are not. Whether a method parameter has a default argument (`isDefaultParam`) looks at the overridden method, which needs the members of the class. In the example project that call, made while answering which members are hidden, recursed until the stack overflowed. Read the written default expression instead. The rule of thumb: anything that could be inherited is not syntax.

### Rule 4: assume the file is not parsed

For a file that is not open, declarations come from stubs: names, modifiers, annotation names, the text of written types. Building the member signatures of such a class happens with tree loading disallowed. An injector that reads method bodies or default-argument expressions forces the file to be parsed, which fails there and is slow everywhere else. Take what you need from the declaration's signature.

### Rule 5: work during indexing

Injectors are called while indexes are being built. Do not query an index or a class by name from an injector. If the platform throws `IndexNotReadyException` or `ProcessCanceledException` through your code, let it through; catching either and returning an empty result puts a wrong answer in a cache.

### Rule 6: keep the generated text small and explicit

Explicit result types are cheaper than inferred ones and are not invalidated by edits inside method bodies. Use the inferred form of rule 2 only where the type depends on something inferred.

Prefer one parent that carries many members over many injected members, when the members do not depend on the class. A parent is one line of text per class.

## 4. The current workarounds and their cost

**A fake parent trait for members implemented after typer.** `intellij.only.DoNotUseIJCompileTimeEntityInjectedImplementation` is added with `injectSupers` so that `$info`, `log` and the `dal$` members count as implemented. It works, and by rule 6 it is cheap. Its costs are that the trait shows up in completion, type hierarchy and quick documentation, that it must be kept in step with `EntityFlavor` by hand, and that it lives in the product's own jars. The Scala plugin's bundled Scio support uses the same technique, so this is the idiom of the current hook, not a misuse of it. The alternative within the current hook is to inject the concrete members, which is more text per class.

**Implicit conversions between function types and `NodeFunctionN`.** `DoNotUseIJNodeFunctionConversions` stands in for the plugin's rewrite of `A => B @node`. The IDE then believes a parameter has a function type and that every call site converts. Type hints and quick documentation show the wrong type, and each mismatch costs an implicit search. `rewriteType` in PR 22 gives the parameter its real type.

**A second constructor for `@event`.** `injectFunctions` accepts the text of a constructor, so `def this(<written parameters>, validTime: Instant)` can be added beside the written one, and calls that pass `validTime` resolve. The IDE then has two constructors where scalac has one.

**Nothing for `@async val`.** The current hook cannot remove the written `val`, so `x` remains a stable value in the IDE and `x$queued` can be added beside it but `x` cannot become a method.

## 5. Delivery and compatibility

An injector is delivered in one of two ways.

- **In an IntelliJ plugin** that depends on the Scala plugin and registers the injector in its `plugin.xml`. A dependency on a non-bundled plugin cannot state a version range, so the Scala plugin and the extension have to be distributed as a matched pair, and the extension should check the Scala plugin's version when it loads.
- **In a library extension**: a library on the project's classpath carries `META-INF/intellij-compat.json` naming an artifact; the Scala plugin downloads that jar after asking the user, and loads the implementations its `intellij-compat.xml` lists for the running plugin version. This ties the IDE support to the version of the library in use, which suits a monorepo where the compiler plugin and the IDE support change together. On a remote-development frontend from 2027.1 there are no library extensions.

Either way the injector is compiled against the Scala plugin's internal classes, and three things in the 2026 releases break that:

1. **2026.3 is compiled with Scala 3.** Everything before it is Scala 2.13. An extension has to be built per IDE line from 2026.3, and probably ported to Scala 3. This includes injectors loaded from libraries.
2. **2026.2 requires Java 25** for plugins; 2026.1 and earlier use Java 21.
3. **2027.1 renames the Scala plugin's public modules and moves PSI classes** to another module, keeping their packages.

Keeping the injector to a small set of PSI types (`ScTypeDefinition`, `ScClass`, `ScObject`, `ScFunction`, `ScPatternDefinition`, `ScParameter`, `ScAnnotationsHolder`) and to the text of declarations limits how much of this reaches it. `timeline-2025-26.md` in this folder has the full list by release.

## 6. Testing

Testing by hand does not scale to the table in section 1. The platform's light fixture tests run headless, start in seconds once the IDE classes are loaded, and need no project on disk.

A test has three parts: source text using the annotations, the injector registered for the duration of the test, and an assertion about what the IDE reports.

```scala
class EntityInjectorTest extends ScalaHighlightingTestBase {
  def testPropertyInfoOnCompanion(): Unit = {
    ApplicationManager.getApplication.getExtensionArea
      .getExtensionPoint(SyntheticMembersInjector.EP_NAME)
      .registerExtension(new EntityInjector, getTestRootDisposable)

    assertNoErrors(
      """@entity class Foo { val x = 1 }
        |object U { Foo.x := 2 }
        |""".stripMargin)
  }
}
```

The tests in PR 22 are written this way, against stand-in definitions of the annotations and base types declared in the test source. Stand-ins keep the tests free of the product's jars; the price is that the test does not notice when the real types change.

What to assert, in order of value:

1. **No errors on code scalac accepts.** One short source per row of the table in section 1, plus the combinations: an entity with a written companion, a generic entity, a nested entity, an `@entity object`.
2. **The type of an expression**, for the members whose types are computed: `Foo.x`, `Foo.get(..)`, `Foo.uniqueInstance(..)`.
3. **An error where scalac rejects.** This guards against an injector that makes too much compile.
4. **No type requests while collecting**, with the listener from rule 2.
5. **The same sources through scalac with the entity plugin enabled**, so that "scalac accepts this" is checked and not assumed. This is the part that needs the product's build.

An example project, `scala-plugin-injector-demo`, has a test kit built for this. A case is one Scala file with the expectations written as comments, and the same file is given to the IDE and to scalac with the entity plugin, so nobody maintains a transcript of what the IDE prints:

```scala
@stored @entity class Animal(@key val name: String, @indexed val city: String, val legs: Int, weight: Double)

object Use {
  val animal = /*<*/Animal.get("rex")/*>: Animal*/
  val found = /*<*/Animal.city.find("London")/*>: Iterable[Animal]*/
  val wrongKey = Animal.get(1) // error
  /*<*/Animal/*>. get, getOption, makeKey, name, city, legs, apply*/
}
```

A line without a marker must be free of errors on both sides. A known disagreement is written down with its own marker (`// ide-only-error: reason`) and the test fails when the disagreement goes away. Adding a case is adding a file. The kit is about 400 lines, depends only on the released Scala plugin and the platform's test framework, and can be copied.

In that project the entity plugin is built from the open-source checkout and run against hand-written stand-ins for the platform types, stopping after typer. Inside the real build the stand-ins are unnecessary: the cases can compile against the real platform. The project's README has a table of 25 things the entity plugin does, each marked as expressible with the released hook, expressible by a workaround, or not expressible, with the case that shows it.

The artifacts a test run needs are the IDE distribution, the Scala plugin, and the platform test framework (`com.jetbrains.intellij.platform:test-framework` in JetBrains' IntelliJ repository). They are ordinary Maven artifacts and can be mirrored. Running them from a build tool other than Gradle or sbt is not documented by JetBrains; the forked test JVM needs the IDE's jars on its classpath, a set of `--add-opens` options, and system properties naming a sandbox directory.

## 7. Diagnosing problems

- **A member is missing or has the wrong type.** With the IDE in internal mode, the PSI viewer shows the declarations of a file; the Scala plugin's Type Info action shows the type the IDE computes for an expression. Check first whether the injector was called and what text it returned, by logging in the injector.
- **An IDE error mentioning "Error during parsing template from injector".** The text returned did not parse, or resolving it threw. The message names the injector class.
- **A freeze.** Take a thread dump and look for the injector's frames under a read action. The usual causes are an injector that resolves or infers (rules 2 and 3), one that parses files (rule 4), and one that does real work for classes it should have skipped (rule 1).
- **Different results on different runs.** That is the signature of rule 2 being broken: the answer depends on which query reached the class first.

## 8. Beyond the injector

The injector is one of several places an extension for this code base can take part. `timeline-2025-26.md` goes through them by release; the ones that look most valuable:

- **Debugger.** Section 9 maps what the entity plugin emits after typer onto what the Scala plugin's debugger assumes, and names the extension point for each gap.
- **Expression evaluation in the debugger.** `evaluatorCompileHelper` lets a plugin compile the evaluated expression itself, with the real classpath and the entity plugin.
- **Agents.** From 2025.2 a plugin can register tools with the IDE's MCP server, and the server's built-in tools already expose file problems, builds, run configurations and the debugger. Correct highlighting of Optimus code therefore matters to agents as much as to people.
- **Freeze evidence.** From 2026.1 the `errorReportSink` extension point hands a plugin the freezes attributed to it, with thread dumps, which can be sent to an internal service.
- **Build import.** The stock BSP client imports everything in one pass and reimports fully on any change. Gradle and Bazel have a two-phase import that makes the project usable after a fast first phase; there is no generic API for it yet.

## 9. The debugger and code generated after typer

This section is from reading two sources side by side: the entity plugin and runtime in optimus-cirrus at its commit of 24 December 2025, and the debugger in this branch of the Scala plugin. Nothing was compiled or run under a debugger. "Read" below means the behaviour is in the cited source; "predicted" means it follows from the two readings and should be checked with `javap -l -p` on a compiled entity and a debug session. What the closed Optimus extension already handles is not known here; the runtime has hooks for it (`GraphDebuggerExtensionsServer`, `NodeStacks`, the `debugger` project of shared JSON types), so some of the gaps below are probably already closed there.

### What is in the VM

There are two modes, selected by the plugin option `-P:entity:loom:` and by `@loom` / `@loomOff` on a class.

**Classic.** For `@node def foo(a: A): B = body` on `Owner` (the same shape, with other base classes, for `@async def` and for `@node` outside entities):

| In the VM | Holds |
|---|---|
| `Owner.foo` | a stub: `foo$newNode(a).lookupAndGet` |
| `Owner.foo$queued`, `Owner.foo$newNode` | flagged synthetic; `foo$newNode` creates the node |
| class `Owner$$foo$node$N` | one per node method; parameters are fields of the same name |
| its `func()` | the body, when it calls no other node |
| its `childNode()` | the body, when it ends in exactly one node call |
| its `funcFSM(...)` | otherwise; creates a nested `stateMachine$async` class |
| `apply` of that nested class | the body as a state switch; the first segment runs from the constructor of `NodeStateMachine`, later ones from `NodeStateMachine.run` |

The body's trees are moved, not copied, so its line numbers are the source's. Locals that live across a node call are fields of the state machine class under their source name, or `x$N` when a name repeats. Node calls are started early and awaited later, so one source line can have two locations that are not in source order. A lambda passed where a node function is expected gets a class named from the function and its line and column, `$apply_22_33$node$N`, with the same three methods. A node whose body is a constant or stable reference has no class; the body is in `foo$newNode`.

A `val x` on an entity is stored in a field `x$impl`, with `def x` reading it. A `val` in a trait is stored as `x$backing`. A stored entity-typed `val` that is loaded lazily keeps in `x$impl` either the value or an unresolved reference, typed `AnyRef`. `@event` constructors have an extra last parameter `validTime`.

**Loom.** The classfile on disk keeps the body in `foo`; `foo$queued` and `foo$newNode` return null. A Java agent rewrites the class at load: the body is then in a private `foo$_`, the other three are stubs, and node classes are hidden classes named `Owner_foo-<id>`. The classfile and the running class differ, and the agent re-emits line numbers when it reorders node calls.

### What the Scala debugger does with it

| Action | Assumption (read) | Classic mode (predicted) |
|---|---|---|
| Line breakpoint in a node body | Classes for a position are the enclosing class by name, plus loaded classes whose name up to the first `$` equals it (`ScalaPositionManager.getNestedClasses`), plus classes prepared later under `Owner$*`. Locations in methods flagged synthetic are dropped. | Found for a top-level `class` or `trait`, since `Owner$$foo$node$1` has the prefix. For an `object` or a nested class the already-loaded scan compares against `Owner$` or `Outer$Inner` and misses; a breakpoint set before the class loads still works. Lost entirely if `func` / `funcFSM` / `apply` carry the synthetic flag, which was not checked. |
| Frame to source | File from the class name up to the first `$`; element from the line; the method name only picks among lambdas on a line. | Works: an unknown method name falls back to the first element on the line. |
| Lambda breakpoint ("stop in this lambda") | The method must be `$anonfun$…N` or `apply` in an `AbstractFunction`. | Does not hit for a node lambda, whose body is in `func`. |
| Step into `foo(...)` | Stops in any method that has line numbers, is not flagged synthetic, and whose name matches a `def` of the class. | Stops in the stub `foo`, then in scheduler code, not in the body. `foo$newNode` and `foo$queued` are skipped. The body is reached only when the scheduler runs the node, possibly on another thread. |
| Step over a node call inside a body | Next line in the same frame. | In `funcFSM` bodies the frame returns at each wait, so the step leaves the method. |
| Smart step into | Target JVM method name contains the source name and has the PSI signature. | Selects the stub `foo`. |
| Locals in the variables view | JDI locals of the frame, then callers with the same source name, up to twenty frames. | Locals kept as state machine fields are not shown as locals; they appear as fields of `this`. A same-named local in a caller frame can be shown instead. |
| `this` and members in evaluation | `this` of the frame is the PSI class; a `val` is read by calling method `x`. | `this` is the node or state machine class, so members of `Owner` are not found. The entity is behind the node's `entity` method. Evaluating `x` calls the accessor, which for a `@node val` runs graph code. |
| Field names in the variables view | `ScalaFieldNameAdjuster` strips a `$impl` suffix. | `x$impl` is shown as `x`. A lazily loaded `x$impl` shows the raw reference. |
| Stack | No async stacks; frames of methods flagged synthetic are marked as such. | Scheduler frames between a node and its caller; the logical caller is not on the JVM stack. The agent can flag `optimus.graph` scheduler methods synthetic to hide them. |

The Scala plugin's whole knowledge of async state machines is name checks: a class name containing `$stateMachine$` or `$macro` is exempt from one rule in `ScalaSyntheticProvider` and gets no extra variables, and expressions inside a macro call literally named `async` look for locals as `x$macro` fields. The entity plugin names its class `stateMachine$async` on purpose to match the first. Neither check does anything for `Owner$$foo$node$N`, `func` or `funcFSM`.

In Loom mode the body stays in a method of `Owner` named `foo$_`, so class lookup, `this`, locals and stepping over node calls should behave as for ordinary code, and the stepping filter accepts the name because it contains `foo$`. Whether the hidden node classes and the re-emitted line tables cause trouble was not examined.

### Where an extension can supply the missing knowledge

All of the debugger's extension points are the platform's, so a second plugin can implement them. How a second implementation combines with the Scala plugin's matters:

| Gap | Extension point | Combination rule |
|---|---|---|
| Classes for a breakpoint under `object` or nested owners; lambda bodies in `func` | `debugger.positionManagerFactory` | The first manager that answers wins and results are not merged, so the extension's manager must return the complete class list, including what the Scala manager would. Creating a second `ScalaPositionManager` for the process replaces the registered one. |
| Stops in stubs and scheduler code | `debugger.extraSteppingFilter`, `debugger.syntheticProvider` | Can only add skips. Cannot restore breakpoints in methods flagged synthetic: the Scala plugin asks only its own provider when dropping locations. |
| Stepping from a call into the body of the node it starts; stepping over a wait | `debugger.jvmSteppingCommandProvider` | Not implemented by the Scala plugin. |
| Logical callers of a node | `debugger.asyncStackTraceProvider` | Not implemented by the Scala plugin. The runtime's `NodeStacks` already produces the stitched stack. |
| State machine fields as locals; the entity as `this` | `debugger.frameExtraVarsProvider`, `debugger.nodeRenderer`, `debugger.nodeNameAdjuster` | Additive. |
| Evaluating expressions in a node frame | none for name mapping | The Scala plugin's only debugger extension point of its own is `evaluatorCompileHelper`, which is internal and compiles the fragment; there is none for how `this`, fields or classes are found. |

The last row and the first are where a change in the Scala plugin would help most: an extension point that lets a plugin say "for this PSI method the body is in these classes and methods, and `this` is reached this way", consulted by `ScalaPositionManager`, the stepping filter and the evaluator. That is the debugger's counterpart of the injector hook, and nothing on this branch prototypes it.
