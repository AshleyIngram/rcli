# Agent Engineering Standards for `rcli`

All agents contributing to or reviewing changes in `rcli` MUST follow these standards.

## 1. Pull Request & Change Discipline

- **Small, self-contained PRs**: Keep each PR focused on a single cohesive unit of work (target
  ~150–400 LOC of production code). Never bundle unrelated features or whole modules into a single
  mega-PR.
- **"Make the change easy, then make the easy change"**: Refactor continuously as you go, **but
  strictly separate refactoring PRs from functional PRs**:
  - `refactor: ...` PRs contain pure structural changes with zero behavioral change.
  - `feat: ...` / `fix: ...` PRs contain minimal, clean behavioral changes built on top.
  - Never mix refactoring and functional changes in the same PR.
- **Required PR evidence**:
  - Concise summary of *what* changed and *why*.
  - **Visual screenshots**: Any PR affecting rendering, layout, terminal profiles, CLI output, or
    demos MUST attach PNG screenshots showing what changed (generated deterministically via
    `AnsiToPngRenderer` / `KittyVirtualTerminalCompositor`).
  - **Conformance report delta**: Every PR MUST surface any changes to the conformance report
    (automatically computed and attached by CI; explain any new approximation or failure).

## 2. Kotlin Standards & Google Style Guide

- Follow the [Google Kotlin Style Guide](https://developer.android.com/kotlin/style-guide) strictly.
- Formatting is enforced in CI via `./gradlew ktfmtCheck` (`googleStyle()`). Run
  `./gradlew ktfmtFormat` before committing.
- Static analysis is enforced in CI via `./gradlew detekt` (`maxIssues = 0`).
- Compiler warnings are treated as errors (`allWarningsAsErrors = true`).
- Idiomatic Kotlin expectations:
  - Prefer immutable `val`s, read-only collections, `data class` / `value class`, and `sealed`
    hierarchies.
  - Keep public APIs in `:rcli-core` and `:rcli-lib` narrow, explicit, and documented with concise
    KDoc; keep implementation details `internal`.
  - Respect the module dependency DAG — `:rcli-core` MUST NOT depend on Skiko, JLine, or terminal
    emulation libraries.
  - Always restore terminal state cleanly (`AutoCloseable` / `finally`) and use structured
    concurrency.

## 3. Unit Testing Standards

- **Test naming (`Method_Scenario_Expected`)**: Every `@Test` method MUST follow the
  `Method_Scenario_Expected` convention — three camelCase segments separated by single underscores
  (`<methodOrTypeUnderTest>_<scenarioOrInput>_<expectedOutcome>`, e.g.
  `diffFrom_identicalSnapshot_returnsEmpty` or `renderToPng_emptyGrid_throwsIllegalArgument`).
- Test key flows, invariants, boundary conditions, and **negative controls** (verify both when a
  condition/feature triggers and when it does *not*).
- **Do NOT add pointless filler tests** (e.g., testing generated data-class getters, mocking out the
  unit under test, or asserting only that a call "does not throw").

## 4. Mandatory Strict Review Agent Gate (Pre-Human Review)

Before ANY PR is sent for human review, an independent **Review Agent** (running in a fresh context,
separate from the authoring agent) MUST review the PR diff strictly across:

1. **Architecture & module boundaries**
2. **Correctness, bugs, and edge cases** (off-by-one coordinates, clipping, Unicode widths, `NaN`
   RemoteCompose IDs, malformed `.rc` streams, terminal cleanup, concurrency)
3. **Google Kotlin Style Guide & idiomatic Kotlin compliance**
4. **Meaningful unit tests** (enforcing `Method_Scenario_Expected` test naming, rejecting missing
   key coverage, and rejecting pointless filler tests)
5. **PR structure & scope** (require splitting if oversized or mixing refactors with functional work)
6. **CI health, attached screenshots, and conformance report deltas**

The review may take multiple author ↔ reviewer cycles. **All reviewer issues MUST be resolved before
asking for human review**, unless an item explicitly requires human judgment or intervention (which
must be called out clearly in the PR handoff summary).
