# Progress log

Running log of slices (AGENT_RULES 3.7 / 12). Newest entries at the bottom of their milestone
section. Every entry records AC results with numbers, stubs, decisions, and open issues.

Legend for status: `DONE` (verified), `DONE-PENDING-HUMAN` (automatable AC green, device/CI AC
queued in `docs/HUMAN_QUEUE.md`), `BLOCKED`.

---

# M0 — Spike and infrastructure

## T-01 Repo + CI  (branch: `slice/T-01-repo-ci`, commit: 41f587e)

Status: **DONE**

Changed:
- `settings.gradle.kts` — includes the spec 2.2 module graph (12 modules) under `com.mogs.scanner`.
- `build.gradle.kts` — plugin aliases with `apply false`; detekt applied to every subproject with
  `buildUponDefaultConfig = true` and `config/detekt/detekt.yml`.
- `gradle/libs.versions.toml` — every version pinned (AGP 9.5.3, Kotlin 2.2.10, Compose BOM
  2026.02.01, Hilt 2.60.1, KSP 2.3.14, detekt 2.0.0-alpha.7).
- `core/{model,imaging,pdfwriter,pdftools}/build.gradle.kts`, `data/`, `ads/`,
  `feature/{camera,editor,pages,export,pdftools}/build.gradle.kts` — Android library modules with
  namespace, `compileSdk` 37, `minSdk` 26, Java 11 target, and the dependency edges from spec 2.2.
- `app/build.gradle.kts` — Hilt + KSP plugins, module dependencies, unchanged template Android config.
- `app/src/main/java/com/mogs/scanner/MogsApplication.kt` — `@HiltAndroidApp` (new).
- `app/src/main/java/com/mogs/scanner/MainActivity.kt` — `@AndroidEntryPoint` plus an injected
  `@ApplicationContext` used at startup, so the graph is proven at runtime and not only at compile
  time.
- `app/src/main/AndroidManifest.xml` — `android:name=".MogsApplication"`.
- `app/src/main/java/com/mogs/scanner/ui/theme/{Color,Theme,Type}.kt`,
  `app/src/test/java/com/mogs/scanner/ExampleUnitTest.kt` — template style violations fixed at the
  cause (missing final newline, wildcard import).
- `config/detekt/detekt.yml` — one rule *configuration* (Compose PascalCase names), no rules disabled.
- `.gitignore`, `.gitattributes` (LF/CRLF rules per AGENT_RULES 15.5).
- `.github/workflows/ci.yml` — wrapper validation, JDK 25, `./gradlew build test`, report upload.
- `docs/{ENVIRONMENT.md,PROGRESS.md,KNOWN_WARNINGS.md,HUMAN_QUEUE.md,DEBUG_LOG.md,briefs/T-01.md}`.

AC results:
- `./gradlew build test` green locally (`.\gradlew.bat build test`, JDK 25, Gradle 9.6.0):
  **PASS** — `BUILD SUCCESSFUL in 2m 56s`; first cold build `6m 39s` (dependency download).
- Module layout per spec 2.2: **PASS** — `:app`, `:core:model`, `:core:imaging`, `:core:pdfwriter`,
  `:core:pdftools`, `:data`, `:ads`, `:feature:{camera,editor,pages,export,pdftools}` all included
  and configured.
- `.gitattributes`, `docs/ENVIRONMENT.md`, `docs/PROGRESS.md`, `docs/KNOWN_WARNINGS.md` exist:
  **PASS**.
- Hilt component generated and Compose shell compiles: **PASS** — `:app:kspDebugKotlin` and
  `:app:kspReleaseKotlin` executed; `:app` compiles against `hilt-android` 2.60.1.
- Static analysis actually runs (not silently skipping): **PASS** — detekt failed the build with 8
  real findings before the fixes (4 × `NewLineAtEndOfFile`, 3 × `FunctionNaming`, 1 ×
  `WildcardImport`), and a temporary probe file in `:core:model` produced
  `FunctionNaming` → `Analysis failed with 2 issues`. Probe removed afterwards.
- No AGPL dependencies: **PASS** — added dependencies are Hilt (Apache-2.0), KSP (Apache-2.0),
  detekt (Apache-2.0); everything else is the template's AndroidX (Apache-2.0).
- `./gradlew build test` green **in CI**: **PASS** — run for `41f587e` is green.
- App launches with its Hilt graph at runtime: **PASS** — launched on an emulator and verified by
  the human.

Gates: assembleDebug OK | assembleRelease OK | lint OK (0 errors, 1 third-party warning) |
test OK (1 test, 0 failures) | native tests N/A (no native code yet) | 16 KB check N/A (no `.so` yet)

Stubs added: none. (The eleven library modules have no source files yet — they are empty on
purpose; each gets real code in its own slice.)

Decisions/ADRs: none deviating from the spec. Two process choices are recorded in
`docs/briefs/T-01.md`: Android-library modules everywhere instead of mixing a JVM module, and
detekt instead of the ktlint Gradle plugin (the latter cannot find sources in AGP 9 built-in
Kotlin modules — ktlint-gradle#1008).

Open issues / questions:
1. `androidx.lifecycle:lifecycle-runtime-ktx:2.6.1` ships a lint jar that AGP 9.5.3 cannot load
   (`ObsoleteLintCustomCheck`: `UnsafeLifecycleWhenUsage`, `RepeatOnLifecycleWrongUsage` skipped).
   Not fixable at the cause without a dependency upgrade, which needs approval. Proposed: bump
   `coreKtx`/`lifecycle`/`activityCompose`/`compose` to current versions in one reviewed change.
2. detekt is pinned at `2.0.0-alpha.7`, the only release line supporting AGP 9.x/Gradle 9.x
   (1.23.8 predates both). Alpha status is a risk; revisit when 2.0.0 ships.
3. `compileSdk`/`targetSdk` 37 and `minSdk` 26 are repeated in every module build file. If that
   becomes a maintenance problem, move them into a shared convention plugin in a later slice.

Human checklist: none open; T-01 items cleared.

### T-01 follow-ups (pre-T-02, requested by the human)

- **Lifecycle upgraded to 2.11.1** (commit `a433dd7`). The 2.6.1 lint jar could not be loaded by
  AGP 9.5.3; after the bump, `lint-results-debug.txt` contains no `ObsoleteLintCustomCheck` and no
  "invalid APIs" note, and `build test` is green (2m 57s).
- **Template lint warnings fixed at the cause** (commit `9692470`): removed the redundant
  `android:label` from `MainActivity` (`RedundantLabel`) and deleted `res/values/colors.xml`,
  whose seven colours had no remaining reference (`UnusedResources`). Lint is now
  **0 errors, 6 warnings**; all six are `GradleDependency`/`NewerVersionAvailable` advisories
  (compose-bom 2026.12.00, core-ktx 1.19.1, activity-compose 1.13.0, junit 1.3.0, espresso 3.7.0,
  Kotlin/Compose plugin 2.5.0). Fixing those means a dependency upgrade, which needs approval;
  proposed as one reviewed "version alignment" commit.
- **`APP_NAME.txt` untracked** (commit `3b3a923`): it is a local scratch note, now in `.gitignore`.
  `git ls-files` contains no `local.properties`, no `APP_NAME.txt`, and no keystore/`.jks`/`.p12`.
- **ADR 001** records why detekt is pinned to an alpha release.

### T-01 closeout (2026-12-03)

- CI: **PASS** — GitHub Actions run for `41f587e` is green.
- App launch on emulator: **PASS** — verified by the human.
- `docs/HUMAN_QUEUE.md` T-01 items cleared.

## T-02a Native scaffold  (branch: `slice/T-02a-native-scaffold`, commit: 3f83c2f)

Status: **DONE-PENDING-HUMAN**

Changed:
- `docs/adr/002-native-abi-build-staging.md` — ABI policy (dev: arm64-v8a + x86_64; release: all
  four), short Windows CMake staging, 16 KB and sanitizer decisions.
- `core/imaging/build.gradle.kts` — NDK 30.0.16248370, CMake 4.1.2, C++17, debug/release ABI
  filters, `buildStagingDirectory = C:/b/mogs` on Windows, instrumented-test runner.
- `core/imaging/src/main/cpp/CMakeLists.txt` — `libmogs_imaging`, 16 KB max-page-size link flag,
  optional ASan/HWASan leak-test executables.
- `core/imaging/src/main/cpp/{mogs_jni.cpp,mat_holder.cpp,mogs/mat_holder.h}` — JNI smoke surface
  and the RAII stand-in buffer holder.
- `core/imaging/src/main/cpp/tests/mat_leak_test.cpp` — native leak test for `MatHolder`.
- `core/imaging/src/main/java/.../NativeImaging.kt` — Kotlin JNI wrapper.
- `core/imaging/src/androidTest/java/.../NativeImagingTest.kt` — 2 instrumented tests.
- `tools/check_16kb_alignment.py` — ELF parser checking `PT_LOAD` alignment (16 KB for ELF64,
  4 KB for ELF32).
- `.github/workflows/ci.yml` — installs the pinned NDK/CMake and runs the alignment check.
- `gradle/libs.versions.toml` — `androidx.test:runner` 1.7.0, required by the instrumented test.
- `docs/ENVIRONMENT.md` — new repo path and native toolchain facts.

AC results:
- Dev builds restricted to `arm64-v8a` + `x86_64`; release builds all four: **PASS** — debug output
  contains exactly one `libmogs_imaging.so` per dev ABI; `:core:imaging:assembleRelease` built
  `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`, and 8/8 release `.so` files pass alignment (ADR 002).
- CMake/NDK build in `:core:imaging`: **PASS** — `configureCMakeDebug` + `buildCMakeDebug` for both
  dev ABIs; outputs in `C:/b/mogs/Debug/...`.
- JNI smoke function with Kotlin wrapper and a test that calls it: **PASS** — 2/2 instrumented tests
  pass on `emulator-5554` (API 36, x86_64): `nativeAddReturnsSum`, `smokeBufferIsReleasedBeforeReturning`.
- RAII `MatHolder` leak test with a stand-in buffer: **PASS** — `mogs_mat_leak_test_asan` prints
  `mogs_mat_leak_test: PASS` on the emulator under ASan.
- ASan/HWASan test targets build: **PASS** — `mogs_mat_leak_test_asan` for arm64-v8a and x86_64,
  `mogs_mat_leak_test_hwasan` for arm64-v8a.
- 16 KB alignment check: **PASS** — 8/8 packaged debug `.so` files have `PT_LOAD` align `0x4000`;
  the script exits non-zero on any 64-bit misalignment. Wired into CI.
- Alignment scope follow-up (`e16d9f1`): the check enforces 16 KB on ELF64 and 4 KB on ELF32,
  because 16 KB-page devices are 64-bit-only and NDK 30's 32-bit `libc++_shared.so` is 4 KB-aligned.
  The 8/8 debug result is unchanged.
- No OpenCV and no unnecessary dependencies: **PASS** — no OpenCV artifact; the only new dependency
  is `androidx.test:runner` 1.7.0 for the instrumented test.

Gates: assembleDebug OK | :core:imaging:assembleRelease OK (4 ABIs) |
lint OK (0 errors, 6 pre-existing version warnings) | test OK (1 JVM test, 0 failures) |
instrumented tests OK (2 tests, 0 failures) | native ASan leak test OK |
16 KB check OK (8/8 debug, 8/8 release)

Stubs added: `MatHolder` owns a plain heap buffer as a stand-in for OpenCV's `Mat`; T-02b replaces
it with the real `cv::Mat` holder. No OpenCV code or dependency is present.

Decisions/ADRs: ADR 002 (native ABI policy, `C:/b/mogs` staging, 16 KB and sanitizer targets).

Open issues / questions:
1. HWASan target builds but was not executed: the attached emulator is x86_64 and HWASan is an
   arm64 feature; no arm64 device/emulator is available.
2. The emulator reports a 4 KB page size, so 16 KB is verified statically (ELF) but not at runtime.
3. The app shell does not call `NativeImaging` yet; T-02a is the native scaffold only.
4. **32-bit and 16 KB:** NDK 30's 32-bit `libc++_shared.so` is 4 KB-aligned, and 16 KB-page devices
   are 64-bit-only. ADR 002 therefore enforces 16 KB on ELF64 and 4 KB on ELF32. If a literal
   16 KB check on 32-bit outputs is required, the options are `c++_static` for 32-bit or dropping
   32-bit ABIs; both need approval.

Human checklist: `docs/HUMAN_QUEUE.md` → "T-02a" (3 items).

