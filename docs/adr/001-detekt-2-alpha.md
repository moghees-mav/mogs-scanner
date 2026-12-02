# ADR 001 — Pin detekt 2.0.0-alpha for AGP 9 built-in Kotlin

- Date: 2026-12-03
- Slice: T-01
- Status: accepted

## Context

T-01 requires "ktlint/detekt" static analysis on a project that uses AGP 9.5.3 with built-in
Kotlin (the `org.jetbrains.kotlin.android` plugin is not applied), Gradle 9.6.0, and Kotlin 2.2.10.

Three candidate tools were evaluated:

1. **`org.jlleitschuh.gradle.ktlint` 14.2.0** — latest release, but it cannot identify Android
   modules that use AGP 9 built-in Kotlin, so it either fails or silently checks nothing
   ([ktlint-gradle#1008](https://github.com/JLLeitschuh/ktlint-gradle/issues/1008)).
2. **detekt 1.23.8** (`io.gitlab.arturbosch.detekt`) — last stable release (2025-02), predates
   Gradle 9.x and AGP 9.x; its Gradle plugin is documented as built against Gradle 8.12.1.
3. **detekt 2.0.0-alpha.7** (`dev.detekt`) — released 2026-11-29, built and tested against
   Gradle 9.9.3, Kotlin 2.4, AGP 9.5.3 and JDK 25 (detekt 2.0 requires Gradle >= 8.14.3).

## Decision

Use **detekt 2.0.0-alpha.7**, applied to every subproject from the root `build.gradle.kts`
(`apply(plugin = "dev.detekt")`), with `buildUponDefaultConfig = true` and
`config/detekt/detekt.yml` configuring only `FunctionNaming.ignoreAnnotated = ["Composable"]`
(Compose UI functions are PascalCase by convention). No rule is deactivated, no baseline file is
used, and no `@Suppress`/`tools:ignore` is added.

ktlint is not installed. If ktlint-gradle adds built-in-Kotlin support, revisit: detekt's
formatting rules cover style, but the project would then have two style tools to reconcile.

## Consequences

- Static analysis actually runs: on first use it failed the build with 8 genuine findings
  (4 missing final newlines, 3 PascalCase composables, 1 wildcard import), and a probe file in
  `:core:model` produced `FunctionNaming` + `Analysis failed with 2 issues`.
- **Risk:** an alpha dependency in the gate that must pass on every commit. Mitigation: the version
  is pinned in `gradle/libs.versions.toml`, detekt is upgraded only in its own reviewed commit, and
  the pin is re-examined when detekt 2.0.0 reaches a stable release.
- detekt analyzes with its own embedded Kotlin compiler, so it is independent of the KGP version
  that AGP supplies; a KGP bump (e.g. when AGP 9.6 defaults to 2.4.20) does not require a detekt
  change.
