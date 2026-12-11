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

## T-02b Trimmed static OpenCV  (branch: `slice/T-02b-opencv`, commit: 60e41e8)

Status: **DONE-PENDING-HUMAN** (CI run + release-ABI approval are human items)

Changed:
- `tools/build_opencv.py` — download + checksum verification + trimmed static build for
  `arm64-v8a`/`x86_64`; `--check` verifies artifacts; single source of truth for the pin.
- `docs/adr/003-opencv-android.md` — pin (version, tag commit, archive SHA-256), build flags, the
  LTO/policy findings, and the release-ABI deviation needing approval.
- `core/imaging/src/main/cpp/CMakeLists.txt` — imports the static archives (link group, `-flto`,
  `--gc-sections`, `log`), fails with instructions when the artifacts are missing.
- `core/imaging/src/main/cpp/mogs/mat_holder.h`, `mat_holder.cpp` — `MatHolder` owns a real
  `cv::Mat`; the live-allocation counter is now correct across move-assignment.
- `core/imaging/src/main/cpp/mogs_jni.cpp` — `nativeOpenCvVersion()` via `cv::getVersionString()`.
- `core/imaging/src/main/java/.../NativeImaging.kt` — `OPENCV_VERSION` const + the new extern.
- `core/imaging/src/androidTest/java/.../NativeImagingTest.kt` — 2 new tests (4 total).
- `core/imaging/build.gradle.kts` — release `abiFilters` narrowed to the two ABIs (ADR 003).
- `.github/workflows/ci.yml` — `actions/cache` keyed on OpenCV version + script hash; builds only
  on a cache miss; then `--check` verifies the restored artifacts.
- `.gitignore` — `third_party/opencv-android/`; `.idea/` local state ignored (shared tracked files
  kept). `docs/{ENVIRONMENT,DEBUG_LOG,HUMAN_QUEUE}.md`, `docs/briefs/T-02b.md`.

AC results:
- Source pinned by version **and** checksum: **PASS** — OpenCV **4.14.0**, tag commit
  `0654a42e19215ef25b1d367d822f3c630447e7c7`, archive
  `opencv-4.14.0.zip` (101,246,139 bytes) SHA-256
  `831375584ff7a680cbb4efbb242cf949d14a37a3c37cb029c503672fe035abb6`; `--verify-only` re-checks the
  cached archive offline and passes. Recorded in ADR 003.
- Only `core`, `imgproc`, `imgcodecs`; static; Release; `-Os`; LTO: **PASS** — configure reports
  `To be built: core imgcodecs imgproc`; `BUILD_SHARED_LIBS=OFF`; flags `-Os -g0 … -flto`, and
  `build.ninja` contains 469 `-flto` occurrences (0 before the fix — see DEBUG_LOG). JPEG2000, WebP,
  TIFF, AVIF, Jasper, OpenEXR, IPP, OpenCL, ITT, ADE, tests, examples and bindings are off.
- Per-ABI libraries for `arm64-v8a` + `x86_64` only: **PASS** — 8 archives for arm64, 7 for x86_64.
- Binaries git-ignored: **PASS** — `git status` lists none of `third_party/opencv-android/`.
- `tools/build_opencv.py` rebuilds from a clean tree: **PASS** — used for the whole slice; it
  re-downloads, verifies, extracts, configures, builds, installs and normalises in one command.
- CI restores via `actions/cache`, build only on miss: **PASS (locally reasoned, CI pending)** —
  key `opencv-<version>-<hashFiles(tools/build_opencv.py)>`; the build step is gated on
  `cache-hit != 'true'`; a `--check` step fails the job if the restore is incomplete. Needs a real
  run (human item).
- OpenCV linked into `:core:imaging`; `MatHolder` owns a real `cv::Mat`: **PASS** —
  `libmogs_imaging.so` has `cv::getVersionString()` and `cv::Mat::Mat(int,int,int)` as defined
  text symbols; `MatHolder` allocates `CV_8UC<channels>`.
- JNI version function + test: **PASS** — `nativeOpenCvVersion()` returns `4.14.0` on
  `emulator-5554`; test asserts equality with the pinned constant.
- `assembleDebug lint test`: **PASS** — `BUILD SUCCESSFUL in 2m 3s` (combined gate run);
  app lint **0 errors, 6 warnings** (the pre-existing version advisories), `:core:imaging` lint
  **No issues found**; 1 JVM test, 0 failures.
- Instrumented tests on the emulator: **PASS** — 4/4 on `emulator-5554`
  (`Medium_Phone_API_36.1`, API 36, x86_64): `nativeAddReturnsSum`,
  `smokeBufferIsReleasedBeforeReturning`, `openCvVersionIsReportedByTheLinkedLibrary`,
  `smokeBufferUsesRealNumberOfChannels`.
- ASan leak test: **PASS** — `mogs_mat_leak_test: PASS`, exit 0, x86_64 on the emulator with
  `libclang_rt.asan-x86_64-android.so` in `DT_NEEDED` (32 ASan symbols). It first **failed**
  with a genuine counter bug in the new move-assignment; fixed in the implementation, not by
  weakening the test (`docs/DEBUG_LOG.md`).
- 16 KB alignment: **PASS** — 8/8 debug and 8/8 release packaged `.so` files have `PT_LOAD`
  align `0x4000`.
- Sizes vs the spec's 4-6 MB per ABI estimate: **PASS, with a caveat** — see the table below.

### Size record (T-02b)

Static archives before linking (`third_party/opencv-android/4.14.0/<abi>/lib`, also in each
`opencv-build.json`):

| ABI | core | imgproc | imgcodecs | 3rdparty (jpeg/png/zlib/hal/cpufeatures) | total |
|---|---|---|---|---|---|
| arm64-v8a | 6,775,142 | 7,204,502 | 1,336,098 | 3,289,832 | **18,605,574 B (17.74 MiB)** |
| x86_64 | 8,261,922 | 12,242,286 | 1,357,580 | 2,321,874 | **24,183,662 B (23.06 MiB)** |

Shipped library (OpenCV is linked *inside* it; there is no separate OpenCV `.so`):

| ABI | debug `libmogs_imaging.so` | release `libmogs_imaging.so` | estimate |
|---|---|---|---|
| arm64-v8a | 2,368,264 B (2.26 MiB) | **2,205,880 B (2.10 MiB)** | 4-6 MB |
| x86_64 | 2,589,640 B (2.47 MiB) | **2,429,096 B (2.32 MiB)** | 4-6 MB |

APKs (both contain only `arm64-v8a` + `x86_64` for `:core:imaging`):

| APK | size |
|---|---|
| `app-debug.apk` | **36,114,174 B (34.44 MiB)** |
| `app-release-unsigned.apk` | **24,133,898 B (23.02 MiB)** |

**Caveat on the 4-6 MB comparison.** The shipped cost of OpenCV today is 2.10/2.32 MiB, i.e.
*below* the estimate, and that number is not yet the steady state: `-Wl,--gc-sections` plus LTO
currently drop almost all of `imgproc`/`imgcodecs`, because this slice's only call sites are
`cv::Mat` and `cv::getVersionString()` (both core). Expect the figure to move toward — and
probably into — the 4-6 MB band once dewarp (T-04) and filters/encode (T-11) actually call into
those modules. The 17.74/23.06 MiB archive totals are the honest upper bound for the trimmed set.

**The APK-size story is currently dominated by the STL, not OpenCV.** Each APK carries
`libc++_shared.so` at 9,485,032 B (arm64) and 9,091,400 B (x86_64) — 18.1 MB of the 23.0 MB
release APK — which looks like the unstripped NDK runtime. That predates T-02b (`c++_shared` comes
from ADR 002) and is recorded as open issue 3 rather than fixed here.

Gates: assembleDebug OK | assembleRelease OK | lint OK (0 errors, 6 version warnings) |
test OK (1 JVM test) | instrumented OK (4/4 on emulator-5554) | native ASan leak test OK |
16 KB check OK (8/8 debug, 8/8 release)

Stubs added: none. The T-02a stand-in buffer is gone; `MatHolder` now holds a real `cv::Mat`.

Decisions/ADRs: ADR 003 (OpenCV pin, build flags, explicit `-flto`, artifact/gitignore/CI policy,
release-ABI deviation **pending approval**).

Open issues / questions:
1. ~~**Release ABI coverage needs approval.**~~ **Resolved 2026-12-03:** ADR 003 is Accepted; the
   two-ABI release narrowing is approved for development, conditional on the release gate below.
   Without it, `assembleRelease` cannot link 32-bit at all.
2. **CI is unverified** until the branch is pushed; `git push` needs an escalated approval in this
   session (shell TLS is broken — see `docs/ENVIRONMENT.md`).
3. **`libc++_shared.so` is ~9 MB per ABI** in both APKs (18.1 MB of the release APK). Likely the
   unstripped NDK runtime and pre-existing, not caused by T-02b. Worth a follow-up slice: strip it,
   or switch 32-bit to `c++_static`, or move to the smaller `c++_shared` from the NDK's release
   variant. Needs approval (dependency/ABI policy).
4. `imgproc` and `imgcodecs` are configured, built and on the link line but not yet referenced by
   any shipped call site, so a defect inside them would not be caught by this slice's tests.
5. CMake 4.1.2 needed no `-DCMAKE_POLICY_VERSION_MINIMUM=3.5`; the flag remains available as
   `--policy-minimum` if a future bump reintroduces the error (ADR 003).
6. **Not verified:** the `FATAL_ERROR` guard for a checkout with no OpenCV artifacts. Two attempts
   to exercise it (by hiding the artifacts) stalled for minutes inside CMake's compiler detection
   on this host and were abandoned. The path is a plain `if(NOT IS_DIRECTORY …) message(FATAL_ERROR)`
   and `python tools/build_opencv.py --check` does cover the same condition for CI.

### Release gates

- **32-bit `armeabi-v7a` support (T-02b).** Before public release, decide on 32-bit
  `armeabi-v7a` support (target market includes low-end devices). If kept, build OpenCV for
  `armeabi-v7a` and re-enable it in release `abiFilters`.

Human checklist: `docs/HUMAN_QUEUE.md` → "T-02b" (4 items) and "Release gates" (1 item).


## T-03 Synthetic curved-page generator + metrics harness  (branch: `slice/T-03-synthetic-generator`, commit: 685c542)

Status: **DONE-PENDING-HUMAN** (all automatable AC pass locally; the new CI job is the only
unverified item because pushing needs an escalated approval on this host)

Changed:
- `tools/synthgen/config.py` - committed config loader, stable per-sample seed derivation, tier/effect parameters.
- `tools/synthgen/warp.py` - analytic cylindrical + gutter-curl + perspective warp, fitted projection, fold rejection, Newton inverse.
- `tools/synthgen/render.py` - flat page (text lines, grid, gradient, two simple figures) plus lighting, shadow, clutter, finger blobs, noise, and blur.
- `tools/synthgen/hashing.py` - canonical per-sample and dataset SHA-256 over GT, mesh, and raw RGB (not PNG bytes).
- `tools/synthgen/generate.py` - dataset CLI with `--check-hash` / `--write-hash`, manifest, 200-sample run.
- `tools/synthgen/metrics.py`, `tools/synthgen/harness.py` - metric primitives, 4-corner homography baseline, per-tier table, optional Tesseract CER.
- `tools/synthgen/tests/test_synthgen.py` - 6 unit tests (determinism, GT consistency, metrics sanity, contour shape, bowed-line guard).
- `tools/synthgen/configs/dataset.json`, `requirements.txt`, `expected_hash.json`, `README.md`, `assets/DejaVuSans*.ttf`, `assets/LICENSE-DejaVu.txt`.
- `.github/workflows/ci.yml` - `synthgen` job: install pins, run tests, regenerate 200 images, verify hash, print metrics.
- `.gitignore` - dataset/venv/temp/cache paths.
- `docs/adr/004-synthetic-generator.md`, `docs/briefs/T-03.md`.

AC results:
- Seeded generator under `tools/synthgen/`, never in a shipped source set: **PASS** - 200 images
  (66 mild / 67 moderate / 67 heavy) at 800x1000, flat page 680x940, master seed 20261203.
- Flat page content + known forward warp + effects: **PASS** - text lines, 3x3 grid, gradient,
  two figures; cylinder + localised gutter curl + perspective, lighting gradient, soft shadow,
  noise, blur, cluttered background, 0-3 finger blobs by tier. Parameters in the committed config.
- GT contour points: **PASS** - 9 points per edge (minimum 5), top/bottom left-to-right,
  normalised [0,1], corners included; left/right also emitted.
- GT backward mesh: **PASS** - `mesh/<id>.npz` `flat_to_image` float32 `(65,65,2)`, flat-page
  pixels -> image pixels, plus flat/image sizes. Naming/definition recorded in ADR 004.
- Dataset regenerated from committed seed/config, images ignored: **PASS** - first full run
  498.3 s; `git status` contains no generated image or `.venv`.
- Same seed -> identical content hash: **PASS** - second full run 724.4 s produced the same
  dataset SHA-256 `b8a43a12f4872442bda5b9f83163f95b4d28baf1c830fd0882318d080c97a479`
  (`hash check: OK`); single-sample reproduction also matched byte-for-byte. Config SHA-256
  `8edf1b32bfc98a111e255ad90e5686fda6225be0e4c1b287e8c6c913e73439f1`.
- CI generates the dataset and verifies the hash: **ADDED, UNVERIFIED** - new `synthgen` job in
  `.github/workflows/ci.yml`; needs a push.
- Harness metrics per tier (4-corner homography baseline; mean over images):

  | tier | images | text-line straightness RMS px | mask IoU | control-point RMS px | OCR CER |
  |---|---|---:|---:|---:|---:|
  | mild | 66 | **0.342** | 0.9903 | 7.219 | skipped (Tesseract absent) |
  | moderate | 67 | **1.972** | 0.9797 | 18.627 | skipped |
  | heavy | 67 | **8.044** | 0.9381 | 42.541 | skipped |
  | overall | 200 | **3.468** | 0.9693 | 22.874 | skipped |

  T-04 must beat these; heavy-curl straightness is the primary target. Heavy p95 straightness is
  16.120 px.
- OCR CER only when Tesseract exists: **PASS (skipped)** - binary not on PATH; harness prints
  `OCR CER: skipped (Tesseract not installed)`.
- Unit tests: **PASS** - 6/6 in 15.052 s. GT-consistency test warps the flat page with only the
  emitted mesh and compares to the clean render: mean |diff| 0.48, p99 2.0 grey levels inside the
  page. Metrics-sanity test gives straightness < 0.1 px and control-point error < 0.1 px on a flat
  page.
- `assembleDebug lint test`: **PASS** - `BUILD SUCCESSFUL in 1m 36s`, lint 0 errors / 6 pre-existing
  version warnings, 1 JVM test, 0 failures.
- No new Android dependencies and no `src/main` change: **PASS**.

Gates: assembleDebug OK | lint OK (0 errors, 6 pre-existing version warnings) | test OK (1 JVM test) |
native tests N/A (no native change) | 16 KB check N/A (no `.so` change)

Stubs added: none.

Decisions/ADRs: ADR 004 (warp math, tier ranges, GT format, "backward mesh" naming, hash policy,
DejaVu licence and SHA-256 pins, metric definitions, baseline numbers).

Open issues / questions:
1. **CI job not run**; it is queued in `docs/HUMAN_QUEUE.md`. Cross-platform determinism is the
   remaining risk: maps are quantised to 1/64 px and the hash ignores PNG bytes, but FreeType
   rasterisation of the bundled font on Ubuntu versus Windows is only proven on the Windows host.
2. Tesseract is not installed, so CER is skipped with a printed message. No OCR Python dependency
   was added.
3. The optional `testdata/real/` folder from the spec was not created; it is not required by CI and
   no real photos are available.
4. Dataset generation is CPU-bound (~8-12 min for 200 images); CI timeout is 30 minutes.

Human checklist: `docs/HUMAN_QUEUE.md` -> "T-03" (1 item: CI job).

---

## T-03 follow-up — CI hash split  (branch: `slice/T-03-synthetic-generator`, commit: d6e41e8)

Status: **DONE** (local; the CI re-run is queued behind the push)

Trigger: the first CI run failed the `synthgen` job at "Generate dataset and verify content hash"
on both the push and the pull request. Generation completed all 200 samples in 169.7 s, the config
SHA-256 matched, and only the exact dataset hash differed — exit code 1, no crash, no missing font,
no dependency or timeout error:

```
expected 'b8a43a12f4872442bda5b9f83163f95b4d28baf1c830fd0882318d080c97a479'
got      '19df8617782c670fc74b5a03b085766547ab4829df4dd1cb08985c42636729c8'
```

Diagnosis: the exact hash includes raw RGB pixels and was pinned on Windows. FreeType glyph
rasterisation, OpenCV SIMD paths, and last-bit float differences make pixels platform-specific; the
ground-truth geometry was already quantised (contour 1e-6, mesh 1e-4, sampling 1/64 px), so nothing
in the generator crashed or timed out.

Changed:
- `tools/synthgen/hashing.py` — added `sample_platform_sha256` / `platform_dataset_sha256`
  (config SHA-256 + contour + mesh, each coordinate formatted to 6 decimals, `-0.0` normalised).
  The exact hash is unchanged.
- `tools/synthgen/generate.py` — `--per-tier`, `--check-platform-hash`, `--write-platform-hash`;
  the manifest records a per-sample and an aggregate platform digest.
- `tools/synthgen/check_determinism.py` (new) — renders 4 samples per tier twice on the same
  runner and requires identical exact hashes and PNG bytes.
- `tools/synthgen/expected_platform.json` (new) — committed CI pin
  `8a7b4796aea36c5d9e6c11d72ac453409868eb0612587474c012e9138356e7f7`.
- `tools/synthgen/tests/test_synthgen.py` — 4 new tests (below-precision noise ignored, real edits
  detected, `-0.0`/dtype invariance, aggregate sensitivity).
- `.github/workflows/ci.yml` — the `synthgen` job now runs `--check-platform-hash` plus the
  determinism probe; the exact-pixel pin is no longer compared in CI.
- `tools/synthgen/README.md`, `docs/adr/004-synthetic-generator.md` (amendment) — document which
  hash is portable and why.
- `docs/PROGRESS.md` — this entry.

AC results:
- CI failure diagnosed from the log: **PASS** — complete 200-sample run, matching config hash, only
  the exact aggregate hash differed.
- Platform-independent CI check: **PASS (local)** — a fresh full 200-sample run (741.9 s) produced
  exact `b8a43a12…a479` (unchanged Windows pin) and platform
  `8a7b4796…e7f7`; the pin was independently re-derived from the previously verified full dataset
  and both agree.
- CI determinism, same runner: **PASS** — `check_determinism.py --per-tier 4` printed
  "12 samples rendered twice, identical hashes and PNG bytes".
- Exact pixel check kept and documented as platform-specific: **PASS** — `expected_hash.json` is
  unchanged and `--check-hash` still fails on any real pixel change.
- Unit tests: **PASS** — 10/10 in 13.085 s (6 existing + 4 new).
- Baseline numbers unchanged: **PASS** — no change to `render.py`, `warp.py`, `config.py`,
  `metrics.py`, `harness.py`, `configs/dataset.json`, or `expected_hash.json`.

Gates: Python tests OK (10) | determinism OK (12 samples × 2) | full generator run OK (200 samples,
both pins reproduced) | Gradle `test` OK (1 JVM test, 201 tasks up-to-date) | `assembleDebug`/lint
not re-run (no Android or native source touched)

Stubs added: none.

Decisions/ADRs: ADR 004 amendment — CI checks the platform-independent contour/mesh hash; the exact
RGB pin stays local and platform-specific. This follows the human's preferred approach; no
alternative design was needed.

Open issues / questions:
1. **The CI re-run is the final proof** that the platform pin matches on Ubuntu; it needs the push
   (escalated approval in this session).
2. CI still renders all 200 images (~170 s there) because the baseline metrics need them; only the
   hash comparison changed.

Human checklist: re-run the `synthgen` job after the push; expect
"platform hash check: OK (contour + mesh match tools/synthgen/expected_platform.json)",
"determinism check: OK (12 samples rendered twice, identical hashes and PNG bytes)", and the same
baseline table. Stop if either line is missing.
## T-04 Offline dewarp prototype — Python reference + native strip port  (branch: `slice/T-04-dewarp-math`, commit: d0e48ae)

Status: **DONE-PENDING-HUMAN** (CI, a real-device timing check, and the Section 11 second-opinion
review are human items; all automatable AC pass locally)

Follow-up commit `72bb020`: fixed the reference inversion's degenerate Jacobian on a clamped edge
and added the regression test; every number below is from the re-run after that fix.

Changed:
- `docs/adr/005-dewarp-math.md` — design + full math written **before** any code (AGENT_RULES 11):
  conventions, centripetal Catmull-Rom knots, arc-length tables and inversion, Coons patch and the
  ruled-only identity, output-size rules, coarse mesh/strips/remap, memory budget, the frozen
  evaluation and jitter protocol, native/JNI surface, parity tolerances.
- `tools/dewarp_ref/reference_dewarp.py` — Stage A reference (validation, splines, arc-length,
  Coons, 40x56 mesh, strip `cv2.remap`, Newton inversion).
- `tools/dewarp_ref/evaluate_dewarp.py` — per-tier evaluation over the T-03 set, clean and
  jittered contours, with the homography baseline recomputed from the same corners.
- `tools/dewarp_ref/make_fixtures.py` — five committed androidTest fixtures (one per tier + two
  jittered, 320x400, reference output + map sample).
- `tools/dewarp_ref/tests/test_reference_dewarp.py` — 26 tests (arc-length, flat page, Coons,
  validation, output size, inversion incl. the boundary regression, fixture reproducibility).
- `tools/dewarp_ref/README.md` — run instructions and the conventions that must not drift.
- `core/model/src/main/java/.../PageContour.kt` — spec 3.1 data class; enforces >= 4 points per
  top/bottom edge.
- `core/imaging/src/main/cpp/mogs/dewarp.{h,cpp}` — C++17 port: `unique_ptr` curves, scoped
  `cv::Mat`s, validation in the map constructor, strip remap, per-strip timing stats.
- `core/imaging/src/main/cpp/dewarp_jni.cpp` — narrow JNI (create/free/output size/sample
  boundary/sample map/dewarp file; pixels stay native via imread/imwrite).
- `core/imaging/src/main/cpp/tests/dewarp_bench.cpp` — 12 MP -> A4@200 benchmark and memory probe.
- `core/imaging/src/main/java/.../{DewarpEngine,NativeDewarp}.kt` — Kotlin `DewarpEngine.create`
  -> `DewarpSession` (`AutoCloseable`, idempotent close).
- `core/imaging/src/androidTest/java/.../DewarpEngineTest.kt` — the required unit tests plus
  five-fixture parity.
- `core/imaging/src/androidTest/assets/dewarp/` — 1.6 MiB of small committed fixtures (test
  assets, **not** `testdata/`).
- `core/imaging/src/main/cpp/CMakeLists.txt` — new sources plus `mogs_dewarp_bench` and
  `mogs_dewarp_bench_asan` executables.
- `.github/workflows/ci.yml` — dewarp reference tests and the full evaluation in the synthgen job.
- `.gitignore` — `/testdata/real/` (the human's photos; this slice never reads them).

AC results:
- **Python reference implements 3.1**: PASS — 26/26 tests. Boundary arc-length spacing on the
  bowed-contour fixture: CV **3.5e-6** (top), **7.6e-7** (bottom), **0** (left/right), limit 1e-2.
  Flat rectangular page returned unchanged (max **1** grey level, exact affine map). Ruled-only
  equals Coons-with-straight-sides to <1e-9 px. Bad point counts, non-monotonic ordering,
  duplicate points and absurd output sizes all rejected.
- **Per-tier straightness RMS vs the T-03 4-corner homography** (flat-page pixels; mean per tier,
  clean GT contour; negative delta is better):

  | tier | n | homography | dewarp clean | delta |
  |---|---:|---:|---:|---:|
  | mild | 66 | 0.342 | **0.029** | -0.313 |
  | moderate | 67 | 1.972 | **0.150** | -1.822 |
  | heavy | 67 | 8.044 | **0.558** | -7.486 |
  | overall | 200 | 3.468 | **0.247** | -3.221 |

  Target check: clearly better on moderate (13.1x) and heavy (14.4x); mild is 0.313 px **better**
  than the baseline, so the "no worse than +0.1 px" condition passes with room. All 200 samples
  evaluated, 0 failures; the maximum Newton inversion residual was **9.1e-13 px** (an earlier
  forward-difference Jacobian stranded 2 heavy-tier points on a clamped edge at 4.6 px; fixed and
  recorded in `docs/DEBUG_LOG.md`).
- **Jittered contour (Gaussian sigma 1.5 image px, fixed per-sample seed)**: PASS as a report, but
  **the mild tier is worse than the baseline** when the target is applied to jittered input:

  | tier | homography (jittered corners) | dewarp jittered |
  |---|---:|---:|
  | mild | 0.343 | **0.819** |
  | moderate | 1.971 | **0.882** |
  | heavy | 8.049 | **1.218** |
  | overall | 3.470 | **0.973** |

  Honest reading: the 4-corner homography barely reacts to per-point noise (it fits 4 points),
  while the spline interpolates all 36 jittered handles; the mild case therefore misses the +0.1
  target by +0.476 px **for jittered input**. On moderate and heavy the dewarp is still 2.2x and
  6.6x better than the jittered-corner baseline. This is not tuned away: it is handed to the
  T-13b curvature-scope gate and to the detection-smoothing work (spec 3.2 already specifies EMA/
  Kalman smoothing and a +/-6 px snap before dewarp, which this offline slice does not model).
- **Native port with RAII, narrow JNI, Kotlin API**: PASS — `assembleDebug` compiles both ABIs; no
  new dependency; no detection/filter/UI change.
- **Parity with the Python reference, 5 fixed fixtures** (`mild_clean`, `moderate_clean`,
  `heavy_clean`, `moderate_jitter`, `heavy_jitter`): PASS — 10/10 instrumented tests. Map maximum
  absolute difference **2.6e-5 px** (limit 1e-3); output image mean absolute difference
  **<= 8.6e-5 grey levels**, p99.9 = **0**, fraction above 8 = **0** (limits 1.0 / 8 / 0.05%).
- **Required native unit tests**: PASS — the same assertions were green in the Python reference
  before the C++ port, then ported to the instrumented suite (the Android tests were written
  against the finished JNI surface, not before it; recorded here rather than claimed otherwise):
  `boundaryArcLengthSpacingIsUniformWithinOnePercent` (all four edges, <1%),
  `flatUndistortedPageIsReturnedUnchanged` (max 1 grey level, 181x221 exact crop),
  `straightSidePointsGiveTheSameMapAsRuledOnlyMode`, `rejectsFewerThanFourTopOrBottomPoints`,
  `rejectsNonMonotonicOrdering`, plus the parity test.
- **Peak native memory, 12 MP (3000x4000) -> A4@200 (1654x2339), emulator**: PASS — declared
  buffers 49.09 MiB (source 34.33 + output 11.07 + strip map 3.23 + coarse map 0.02), process peak
  RSS delta **49.91 MiB**, bionic heap returns to **0.01 MiB** after freeing source/output. Budget
  in ADR 005 is **64 MiB**, so ~14 MiB headroom. **Emulator numbers, not device numbers.**
- **Time per strip/page, emulator**: preview 1000x1333 -> 899x1095 (5 strips): **105.9 ms/page**,
  19.5 ms mean/strip. Full 12 MP -> A4@200 (10 strips): **420.9 ms/page**, **41.0 ms mean/strip**
  (min 7.2, max 67.8). One full-res page alive at once in both cases. Emulator only; the spec 3.3
  device targets are **not** validated by these numbers.
- **`testdata/real/` ignored, nothing under `testdata/` committed**: PASS — the path is in
  `.gitignore`; `git status` shows no `testdata/` entry; the slice read none of those photos.
- **No new dependency**: PASS — the reference reuses the approved numpy/opencv-python-headless
  environment; native code uses only the already-linked OpenCV core/imgproc/imgcodecs.

Gates: assembleDebug OK | lint OK (0 errors, 6 pre-existing version warnings; `:core:imaging` "No
issues found") | test OK (1 JVM test, 0 failures) | detekt OK | instrumented tests OK (10/10 on
`emulator-5554`, API 36, x86_64) | ASan bench OK (no report, exit 0) | 16 KB check OK (16/16
packaged `.so` files, ELF64 `PT_LOAD` align 0x4000)

Stubs added: none.

Decisions/ADRs: **ADR 005** (all math and conventions; measured-parity/memory amendment).
Notable choices: corners are shared and jittered once; output pixel count is `round(length)+1`;
Python half-to-even rounding is mirrored by `std::nearbyint`; `BORDER_REPLICATE` for the remap;
`AUTO`/`ORIGINAL` ignore `targetDpi` because no camera intrinsics exist offline; parity fixtures
are test assets, not `testdata/`.

Open issues / questions:
1. **Jitter sensitivity (mild).** The clean contour result is excellent, but per-point noise costs
   more than it costs the 4-corner baseline on mild (0.819 vs 0.343). The real pipeline smooths
   and snaps contour points (spec 3.2); T-05/T-07 must show whether the delivered contour is
   closer to the clean or the jittered case. Relevant to T-13b. No smoothing was added in T-04
   because the spec says handles sit on the spline and T-04 is the offline prototype.
2. **Emulator numbers only.** No physical device attached; the spec 3.3 latency targets and the
   12 MP memory budget on real hardware remain unvalidated (queued for a device pass).
3. **CI is unverified** until the branch is pushed (network git needs an escalated approval on
   this host). The synthgen job now also runs 26 dewarp tests and the full 200-sample evaluation.
4. **ASan did not print an LSan summary** on the emulator; the evidence for no leak is the heap
   returning to 0.01 MiB and the existing `MatHolder` leak test. Do not read this as a
   LeakSanitizer pass.
5. Carried from T-02a/T-02b: HWASan (arm64) and the 16 KB runtime check on a 16 KB-page device.
6. Section 11 requires a second-opinion review of the dewarp math before merge; the ADR and the
   parity fixtures are the review material.
7. `DewarpSession` assumes single-threaded use (close() is guarded, calls are not). That matches
   the one-page-at-a-time rule; revisit if the editor preview shares a session.

Human checklist: `docs/HUMAN_QUEUE.md` -> "T-04" (3 items + carried items).

## T-04b Dewarp hardening  (branch: `slice/T-04b-dewarp-hardening`, commit: b9e906f hardening + 4133b24 B1 mesh/final report)

Status: **DONE-PENDING-HUMAN** - all six review items are complete and verified. A, C, D, E, F
**PASS**. B **PASSES** after the human-approved B1 decision to raise the default coarse mesh 2x per
axis to **80x112**: worst p99.9 is now **0.1359 px** against the unchanged 0.25 px target (0 of 30
rows fail; it was 8 of 30 at 40x56). CI, the Section 11 second-opinion review and a physical-device
timing check remain human items.

Trigger: independent review of ADR 005 and `dewarp.cpp` (A geometric fidelity, B mesh
interpolation, C validation, D JNI safety, E pixel-centre convention, F docs).

Changed:
- `docs/adr/005-dewarp-math.md` - amendment freezes A1/B1/C1/D1/E1/F1 **before** measurement; then
  records the measured A1/B1 numbers, the B1 miss and options, the **approved 80x112 decision and
  re-measurement**, the C/D verification, the pixel-centre analysis, and the section 6/7/10 + T-07
  documentation fixes.
- `tools/dewarp_ref/fidelity.py` (new) - A1 global anisotropic scale + translation fit, `sx/sy`,
  local horizontal-scale CV.
- `tools/dewarp_ref/reference_dewarp.py` - chord-projection monotonicity, 1e-3 side-endpoint
  tolerance (snap/don't overwrite), coarse-cell fold rejection + `min_cell_area_ratio`,
  `initial_uv` Newton seeding, `per_pixel_strip_map`; **mesh constants 80x112** (B1 decision).
- `tools/dewarp_ref/evaluate_dewarp.py` - A1 metric for clean/jittered dewarp and homography;
  explicit shared-corner jitter; `--workers` (same per-sample computation, needed for runtime).
- `tools/dewarp_ref/measure_mesh_error.py` (new) - B1 per-pixel bilinear-vs-exact measurement; now
  reports the 80x112 node count.
- `tools/dewarp_ref/tests/test_reference_dewarp.py` - 10 new tests (rotations 60/90, self-loop,
  fold, cell ratio, side snap/reject, fidelity identity/stretch/non-uniform).
- `tools/dewarp_ref/README.md` - new commands, files, and the changed conventions incl. 80x112.
- `core/imaging/src/main/cpp/mogs/dewarp.{h,cpp}` - chord validation, fold check,
  `minCellAreaRatio()`, `buildCoarseMesh`/`buildStripMap` helpers; **mesh constants 80x112**.
- `core/imaging/src/main/cpp/tests/dewarp_bench.cpp` - prints the coarse-mesh dimensions and
  derives the declared coarse-map bytes from the constants (`cv::Vec2d`, 16 B/node).
- `core/imaging/src/main/cpp/dewarp_jni.cpp`, `mogs_jni.cpp`, `mogs/jni_util.h` - shared exception
  translation; `nativeMinCellAreaRatio`, `nativeMeshInterpolationError`.
- `core/imaging/src/main/java/.../{DewarpEngine,NativeDewarp}.kt` - Kotlin surface for the two new
  diagnostics.
- `core/imaging/src/androidTest/java/.../DewarpHardeningTest.kt` (new) - 10 tests for C1, B1, D1.
- `core/imaging/src/androidTest/assets/dewarp/*_expected.png`, `manifest.json` - five reference
  renders regenerated at 80x112; the map/contour JSON is byte-identical.
- `docs/DEBUG_LOG.md` - bench-delta investigation closed as an environment outlier, not code.

### A1 geometric fidelity (new metric; flat px, 200 samples)

Both tables were re-run at the shipped 80x112 mesh: they reproduce to the printed precision (200
samples, 0 failures), as expected because A1 uses the exact `S` and exact-grid seeds.

Straightness is unchanged (clean 0.029 / 0.150 / 0.558 / 0.247; jittered 0.819 / 0.882 / 1.218 /
0.973), which is expected: A adds a diagnostic and does not touch the old metric.

Clean contour:

| tier | n | dewarp rms | asp | hcv | homography rms | asp | hcv |
|---|---:|---:|---:|---:|---:|---:|---:|
| mild | 66 | 6.817 | 1.0062 | 0.0649 | 3.398 | 0.9978 | 0.0368 |
| moderate | 67 | 15.673 | 1.0116 | 0.1501 | 10.267 | 0.9965 | 0.1064 |
| heavy | 67 | 29.626 | 1.0193 | 0.2998 | 29.442 | 0.9966 | 0.2904 |
| overall | 200 | 17.425 | 1.0124 | 0.1721 | 14.424 | 0.9970 | 0.1451 |

Jittered contour: dewarp 6.990 / 15.730 / 29.708 / 17.529; homography 3.512 / 10.344 / 29.473 /
14.498; dewarp asp 1.0122 and hcv 0.1754 overall. Full table in ADR 005.

**Honest reading:** the dewarp is worse than the 4-corner homography on geometric fidelity in
every tier (overall 17.4 vs 14.4) and only at parity on heavy (29.6 vs 29.4), while being much
better on straightness (heavy 0.558 vs 8.044). The fitted aspect is systematically >1 on heavy
(1.0193 clean, ~2% horizontal stretch) and the local horizontal scale is strongly non-uniform
(heavy hcv 0.2998). This is the stretch the old metric cannot see; it feeds T-13b. No generator,
metric, or baseline was tuned. All non-converged inversions are on the GT mesh boundary ring
(interior max residual 8.1e-13 px; clean worst boundary 9.81 px on `0150_heavy`, jittered worst
19.17 px on `0171_heavy`); boundary points are kept at their clamped prediction and the residual
is reported. The inversion keeps the 20-iteration cap but drops already-converged points from the
active set; the aggregate A1 numbers reproduce the full-iteration run to better than 1e-9.

### B1 mesh-interpolation error (target p99.9 < 0.25 px) - PASS at 80x112

The frozen 40x56 protocol measured a **miss** (8 of 30 rows over 0.25 px, worst 0.5742 px), which
was escalated. The human approved raising the default density 2x per axis; the decision and its
rationale are written in ADR 005 before the code change. Both implementations now use one shared
pair of constants: `COARSE_COLS = 80` / `COARSE_ROWS = 112` (Python) and `kCoarseCols = 80` /
`kCoarseRows = 112` (C++), orientation unchanged (columns across u/flat-x, rows across v/flat-y).

Same protocol, same 30 rows, after the change (`tools/dewarp_ref/measure_mesh_error.py`; per-pixel
`||bilinear map - exact eval||`, source px):

| configuration | before p99.9 (40x56) | after p99.9 (80x112) | before worst max | after worst max |
|---|---|---|---|---|
| 5 fixtures AUTO | 0.0044 - 0.1071 | **0.0012 - 0.0263** | 0.1230 | **0.0309** |
| 5 fixtures A4@200 | 0.0044 - 0.1068 | **0.0012 - 0.0258** | 0.1230 | **0.0328** |
| 10 heavy samples AUTO | 0.0881 - 0.5742 | **0.0233 - 0.1359** | 0.6617 | **0.1625** |
| 10 heavy samples A4@200 | 0.0881 - 0.5742 | **0.0234 - 0.1356** | 0.6616 | **0.1640** |

**0 of 30 rows fail at 80x112.** Worst row `0138_heavy`: p99.9 0.5742 -> **0.1359** (AUTO) /
0.1356 (A4@200), 4.22x better, matching the `h^2` expectation; max 0.6617 -> 0.1640. Target
headroom at the worst row is 1.84x. No 3x escalation was needed, so the default stays 80x112.
Per-sample tables (all 10 heavy ids, both configurations) are in ADR 005. Native agreement:
instrumented B1 reports `heavy_clean` 0.0262 AUTO / 0.0257 A4@200 and `heavy_jitter` 0.0200 /
0.0203, within one 1e-4 px histogram bin of Python.

**Parity fixtures were regenerated (only because of the mesh change).** The fixture map samples
(exact `S` on the 33x45 grid) did not change; only the five `*_expected.png` reference renders and
the PNG sizes in `manifest.json` changed. The reference render delta vs the old fixtures was mean
0.0054-0.0545 grey levels, p99.9 2-4, max 4-15, fraction above 8 grey levels 0-0.0062%, i.e.
inside the section 10 tolerances; regeneration keeps the oracle on the same mesh as the code.

### C validation fixes - PASS

- Chord-projection ordering: Python and C++ accept 60- and 90-degree rectangles and reject a
  self-looping edge. The 1e-6 projected duplicate guard is preserved.
- Fold-over: every coarse cell must be positive; the deliberately folded contour throws. At the
  shipped 80x112 density, 400 constructed maps (200 clean + 200 jittered) had **0 fold
  rejections**; smallest `minCellAreaRatio` **0.1185** (`0155_heavy`, jittered), heavy 0.1480
  clean / 0.1185 jittered, moderate 0.6702 / 0.6952, mild 0.9004 / 0.8920. (40x56 gave
  0.126 / 0.671 / 0.893, so no new fold appears and the near-degenerate minimum is similar.)
- Side endpoints: within 1e-3 snaps, outside throws, in both implementations. The frozen jitter
  model now assigns the shared top/bottom corner to the touching side endpoints before validation;
  the RNG draws and effective contour are unchanged, evidenced by the straightness table
  reproducing T-04 exactly and the five parity fixtures reproducing without regeneration at that
  stage. They were regenerated later only for the B1 mesh change (see above).

### D JNI exception safety - PASS

Every entry point in `dewarp_jni.cpp` and `mogs_jni.cpp` catches `DewarpError`/`invalid_argument`
-> `IllegalArgumentException`, other `std::exception` -> `RuntimeException`, `...` ->
`RuntimeException` via `mogs/jni_util.h`; no C++ exception crosses the JVM. Instrumented tests pass
too-few/looping/folded/non-finite contours, bad image size, bad aspect, closed/null handle, invalid
`MatHolder` size, and a `std::length_error` from an absurd map sample; each throws the expected
Kotlin exception and a following native call still succeeds.

### E pixel-centre convention - PASS (no shift, no change)

The review's premise (edge-based `nx*W` fed to index-based `cv::remap`) does not hold in this
codebase. T-03 defines normalized coordinates by dividing the generator's **index** coordinate by
`W` (`warp.py::_normalised`), the GT mesh is built on index grids, and `cv2.remap` consumes those
same indices. The output side is index-based too (`u = x/(W-1)`), which is why the flat-page test is
an exact integer crop. Applying `nx*W - 0.5` would introduce a half-pixel shift relative to the GT
and break that crop. Documented precisely in ADR 005 amendment E1; no fixture regeneration.

### F documentation - PASS

ADR 005 section 6 now matches the test (exact `S` on the 33x45 `(u,v)` grid, not coarse nodes;
rendered image separately) and section 10 already said that. The editor references are T-07, not
T-10. With the mesh change, section 6, section 7 (node size corrected to 16 B/node), the
`reference_dewarp.py`/`dewarp.h` comments, `README.md`, the B1 script docstring and the bench
memory line all state 80x112 and the real `cv::Vec2d` size.

### Section 12 report - AC results

- **A geometric fidelity: PASS.** Metric added and reported for all 200 samples, clean and
  jittered, against the 4-corner homography (three numbers per tier: RMS flat px, fitted aspect
  `sx/sy`, local horizontal-scale CV). Clean dewarp 6.817 / 15.673 / 29.626 / 17.425 RMS and
  homography 3.398 / 10.267 / 29.442 / 14.424; jittered dewarp 6.990 / 15.730 / 29.708 / 17.529
  and homography 3.512 / 10.344 / 29.473 / 14.498. Heavy is at parity on RMS (29.6 vs 29.4) and
  worse overall (17.4 vs 14.4) while much better on straightness; reported plainly, not tuned.
- **B mesh interpolation: PASS** at 80x112. 0 of 30 rows fail; worst p99.9 **0.1359 px** (limit
  0.25); fixture p99.9 0.0012-0.0263 and fixture max 0.0328. At 40x56 it was FAIL (8/30, worst
  0.5742). Target not loosened; no 3x escalation needed.
- **C validation: PASS.**
  C1 chord-projection: Python `test_accepts_contour_rotated_60_degrees`,
  `test_accepts_contour_rotated_90_degrees`, `test_rejects_self_looping_edge`,
  `test_rejects_non_monotonic_top`, `test_rejects_duplicate_points`; Kotlin
  `acceptsContoursRotatedPast45Degrees`, `rejectsSelfLoopingEdge`, `rejectsNonMonotonicOrdering`.
  C2 fold-over: Python `test_rejects_folded_contour`,
  `test_min_cell_area_ratio_is_reported_for_a_valid_page`; Kotlin
  `rejectsFoldedContourAndReportsCellRatioForValidPage`; 0 fold rejections across 400 evaluated
  maps, smallest `minCellAreaRatio` 0.1185 (`0155_heavy`, jittered).
  C3 side endpoints: Python `test_side_endpoint_within_tolerance_is_snapped`,
  `test_side_endpoint_outside_tolerance_is_rejected`; Kotlin `sideEndpointsAreSnappedOrRejected`
  (snap inside 1e-3, throw outside, never a silent overwrite).
- **D JNI exception safety: PASS.** 12/12 exported entry points are wrapped: `dewarp_jni.cpp`
  `nativeCreate`, `nativeFreeDewarp`, `nativeOutputSize`, `nativeMinCellAreaRatio`,
  `nativeMeshInterpolationError`, `nativeSampleBoundary`, `nativeSampleMap`, `nativeDewarpFile`;
  `mogs_jni.cpp` `nativeAdd`, `nativeSmokeBuffer`, `nativeLiveBufferCount`, `nativeOpenCvVersion`.
  Code changes: one shared `mogs/jni_util.h` (`throwJava`, `translateCurrentException` mapping
  `DewarpError`/`std::invalid_argument` -> `IllegalArgumentException`, other `std::exception` ->
  `RuntimeException`, `...` -> `RuntimeException`); every entry point body is inside
  `try { ... } catch (...) { translateCurrentException(env); }` with a safe default return; the
  previously unwrapped `nativeFreeDewarp`, `nativeOutputSize`, `nativeMinCellAreaRatio`,
  `nativeMeshInterpolationError`, `nativeDewarpFile` and all four `NativeImaging` functions were
  wrapped; null handles keep `IllegalStateException`. Instrumented tests cover too-few/looping/
  folded/non-finite contours, bad image size, bad aspect, invalid edge/sample count, closed/null
  handle, invalid `MatHolder` size and a `std::length_error`; each throws the expected Kotlin
  exception and a following native call succeeds.
- **E pixel-centre convention: PASS, no action.** The premise (edge-based `nx*W` + index-based
  `cv::remap`) is not true here: T-03 builds the GT from index coordinates divided by `W`, the GT
  mesh is index-based and `cv2.remap` consumes the same indices; the output is `u = x/(W-1)`, which
  is why the flat-page test is an exact 181x221 integer crop. Applying `nx*W - 0.5` would create a
  half-pixel shift and break that crop. Recorded in ADR 005 amendment E1; no code or fixture change
  was needed for this item.
- **F docs: PASS.** ADR 005 section 6 now states the parity map is exact `S` on the 33x45 grid (not
  coarse nodes); editor references are T-07 not T-10; with B1, section 6/7, the constants' comments,
  `README.md`, the B1 script and the bench memory line all state 80x112 and the true 16 B/node.

Gates: assembleDebug OK | lint OK (0 errors, 6 pre-existing version warnings; `:core:imaging` "No
issues found") | test OK (1 JVM test, 0 failures) | Python dewarp tests OK (36/36) | B1 Python
re-measurement OK (30/30 rows pass) | instrumented OK (20/20 on `emulator-5554`, API 36, x86_64) |
ASan bench OK (`mogs_dewarp_bench_asan small`, exit 0, no report) | 16 KB check OK (16/16 packaged
`.so` files, ELF64 PT_LOAD align 0x4000)

Bench after the mesh change (x86_64 emulator, idle, 3 repeats, min/median/max): preview
**72.45 / 73.25 / 76.61 ms/page** (mean strip 11.52 / 11.68 / 12.26 ms; strip range 3.37-15.45);
full 12 MP -> A4@200 **246.48 / 256.70 / 263.53 ms/page** (mean strip 22.76 / 23.89 / 24.09 ms;
strip range 3.10-29.92). Declared buffers **49.21 MiB**, process peak RSS delta **50.05-50.25
MiB**, bionic heap back to **0.01 MiB**. Budget 64 MiB -> ~14.8 MiB headroom. **Emulator numbers,
not device numbers**; the spec 3.3 device targets are not validated by them.

Bench-timing delta vs T-04 (the previous open issue) - **CLOSED as an environment outlier, not a
code regression.** Side by side:

| measurement | preview ms/page | full ms/page | declared / RSS |
|---|---:|---:|---|
| T-04 record (40x56) | 105.9 | 420.9 | 49.09 / 49.91 MiB |
| first T-04b record (40x56) | 235.7-271.1 | 1029-1091 | 49.09 / 49.9-50.2 MiB |
| same 40x56 binary re-run 3x now | 54.41 / 93.40 / 98.16 | 210.70 / 332.16 / 336.99 | 49.09 / 50.08-50.45 MiB |
| 80x112 final, 3x now | 72.45 / 73.25 / 76.61 | 246.48 / 256.70 / 263.53 | 49.21 / 50.05-50.25 MiB |

Cause: the same unmodified binary now beats the T-04 record in its best run and is ~4-5x faster
than the first T-04b record with identical memory, so the delta is not in the code. The only
timed-path code change is hoisting two 1,654-entry column caches out of the strip loop (~16.5k
divisions/page, <0.5 ms of a 300 ms page). Two emulator CPU hogs gave 291.78 ms (inside the range),
so 1 s is not plain CPU contention either; the 2 GB emulator reports ~1.09 GB swap in use with
~136 MB free, and host/emulator performance state is the consistent explanation. Within run-to-run
noise the emulator varies by ~1.6x; across sessions it varied ~5x. No code was changed to chase it
(`docs/DEBUG_LOG.md`).

Stubs added: none.

Decisions/ADRs: **ADR 005 amendment 2026-12-04** (A1/B1/C1/D1/E1/F1 protocols and results) plus the
**approved B1 decision**: default coarse mesh 40x56 -> **80x112** (2x per axis), expected `h^2`
error reduction, +107,520 B coarse map (~0.10 MiB), one shared constant pair per implementation,
with a fixed escalation rule to 120x168 if 0.25 px still missed (it was not needed).

Open issues / questions:
1. CI is unverified until this branch is pushed (network git needs an escalated single-command
   approval on this host). The `synthgen` job should now run 36 Python dewarp tests plus the B1
   measurement.
2. Section 11 second-opinion review of the dewarp math is still required before merge.
3. A1 boundary-ring clamping is expected but means the jittered A1 RMS includes boundary points;
   interior inversion is exact (8.1e-13 px). No points were dropped.
4. Carried from T-02a/T-02b: HWASan (arm64) and the 16 KB runtime check on a 16 KB-page device.
5. `DewarpSession` assumes single-threaded use (close() is guarded, calls are not); matches the
   one-page-at-a-time rule.
6. The 80x112 mesh raises the per-map Coons evaluations from 2,240 to 8,960 (construction + fold
   check + strip setup). Measured effect is inside the emulator noise; re-check on a device.

Human checklist:
1. Push the branch (escalated approval) and re-run the `synthgen` CI job; expect 36 Python dewarp
   tests and a B1 run with "0 failing" at 80x112.
2. Confirm the benchmark timing on a physical device or a freshly booted emulator; do not compare
   against the historical T-04/T-04b emulator numbers (see the delta table).
3. Perform the Section 11 second-opinion review of the dewarp math before merge.
4. The B1 mesh decision is closed; no further decision is needed.

## T-04c Geometric-fidelity analysis, metric controls and candidate dewarp models  (branch: slice/T-04c-fidelity-analysis, commits: 922371d ADR 006 protocol frozen before measuring, 658e040 analysis + results, 1fc7987 human-queue follow-ups)

Status: **DONE-PENDING-HUMAN** — the analysis is complete and verified; **no candidate was
adopted** under the frozen decision rule, and the human decision (whether to re-open the metric) is
queued. No C++, JNI, Kotlin or generator change; nothing was ported.

### What was asked and what was done

1. **Metric validation first (Step 1).** Three controls, all PASS: (a) the exact inverse of the GT
   mesh as a perfect dewarp scores RMS 0.000000000 / asp 1.000000000 / hcv 0.000000000 (three
   samples), and the analytic generator map scores 5.1e-5 - 8.7e-4 flat px (the GT mesh's own
   1e-4 px float32 quantisation); (b) a pure uniform-scale page (1.25x + translation) scores exactly
   0; (c) a **perspective-only** page built from the generator's own `WarpParams.flat()` makes the
   4-corner homography exact (1.2e-4 / 2.0e-4 flat px, asp 1.00000, hcv 4e-6) while C0 scores
   **3.62 / 8.70 flat px** with hcv 0.0101 / 0.0301. No metric bug was found, so no previous table
   was re-run; the ADR 005 A1 and straightness tables reproduce exactly (C0 clean overall
   17.425/1.0124/0.1721, homography 14.424/0.9970/0.1451).
2. **Error decomposition (Step 2).** Ring split, boundary mismatch, local scale maps for the three
   worst-curl heavy samples and an attribution with numbers. Headline: the boundary ring is 11.9%
   of the points but carries 30.8% of the squared error on heavy; the spline boundary deviates from
   the GT border by up to 3.05 px on heavy (mean 0.066 px) with a mixed sign (signed mean -0.017 px,
   worst outward +2.39 px) — under-sampling, not a one-sided underfit; after a global scale fit the
   horizontal-scale error tracks the page's own image compression at r = 0.94-0.999 for every model,
   i.e. the residual is curl/depth, not a mapping bug. C1 removes the vertical non-uniformity almost
   completely (sy span 0.987-1.016 vs C0's 0.807-1.227).
3. **Candidates (Step 3).** C1 (homography pre-rectification), C2 (rectified-arc-length boundaries)
   and C3 (projective v along image-space rulings) in the Python reference only, all 200 samples,
   clean and jittered, 0 failures. C1/C2 cut heavy RMS 26.8% (29.626 -> 21.674) and moderate 44.5%
   (15.673 -> 8.696) versus C0, beat the homography on both, and improve hcv on heavy (0.262 vs
   0.300 / 0.290); C3 is a smaller, v-only gain (26.358). **Decision rule: no candidate meets it.**
   C1 and C2 fail exactly one of the 16 conditions — moderate/jittered hcv 0.10905 / 0.10885 versus
   the homography's 0.10667 (C0 0.15268) — and that condition is ring-only: with the ring excluded
   C1/C2 beat the homography in all four required tier/mode combinations (0.0955/0.0956 vs
   0.0971/0.0973 and 0.2336/0.2345 vs 0.2618). The rule was not loosened. Straightness passes
   everywhere (worst margin -0.014 px).
4. **Visual check (Step 4).** `tools/dewarp_ref/out/contact_sheet_heavy.png` (git-ignored,
   1290x3182): six heavy samples x GT flat / C0 / best candidate, each with the GT grid at k/8 and
   per-panel RMS/hcv/asp. Also `scale_sx_heavy.png` and `scale_sy_heavy.png`.
5. **Recommendation (Step 5, ADR 006 section R6).** Do not port now. If the human wants the gain,
   the cheap port shape is C2 (four rectified-arc-length tables instead of the image-space ones, no
   second map, no new JNI) and the port must keep C0's output-size rule; the fitted aspect gets
   worse (heavy 1.0311 vs C0 1.0193 vs homography 0.9966) and the AUTO frame gets 5.2% wider on
   heavy, so the spec 3.1 homography+intrinsics aspect estimate must stay the aspect source.

### Addendum 1

- **Boundary mismatch (1):** per-tier max/mean and the ring share are in ADR 006 R2.2; the spline
  does not systematically underfit, it oscillates (see above).
- **More control points (2):** 5/9/13/17 per edge, clean and jittered, all 200 samples. Straightness
  has a knee at 9 (heavy clean 1.342 -> 0.558 -> 0.553 -> 0.553 px); fidelity does not improve at
  all (29.507 -> 29.626 -> 29.707 -> 29.737); boundary mismatch improves ~4x per doubling
  (7.065 -> 1.575 -> 0.598 -> 0.300 px); and the jittered contour **folds** at 13 points on
  `0150_heavy` and at 17 points on `0155_heavy` / `0195_heavy` (3 of 1,600 rows), so those means are
  over 66/65 samples and the 17-point apparent RMS gain is that exclusion. Editor default should
  stay 9 (T-07); cap the point count (already queued for the next C++ slice).
- **GT contour on the analytic border (3):** yes, to ~1e-3 px (stored contour max 0.00102 px, mean
  0.00034 px; 65-pt GT mesh border max 0.00077 px, mean 0.00007 px) — exactly the stored
  quantisation. The generator is not modified and is not the source of any boundary mismatch.

### Changed

- `docs/adr/006-fidelity-analysis.md` — new: frozen protocol, decision rule, metric controls,
  candidate maths (C1/C2/C3), error-decomposition protocol, the addenda protocols, the results
  (R1-R5) and the recommendation (R6).
- `tools/dewarp_ref/fidelity.py` — ring mask/split, per-point residuals, local scale maps, Pearson;
  `fidelity_stats` behaviour unchanged.
- `tools/dewarp_ref/reference_dewarp.py` — extracted `build_boundaries()`/`Boundaries` so every
  candidate uses the same spline construction (behaviour identical; the 36 existing tests pass).
- `tools/dewarp_ref/candidates.py` — new: 4-point double-precision DLT, C1 rectified Coons, C2
  rectified-arc-length boundaries, C3 projective v, ruled-only diagnostic, factory.
- `tools/dewarp_ref/analysis.py` — new: shared per-sample analysis (ring split, boundary mismatch
  with signed outward distance, scale maps, generalised jitter, analytic border, summaries).
- `tools/dewarp_ref/metric_controls.py` — new: the three Step 1 controls.
- `tools/dewarp_ref/evaluate_candidates.py` — new: all-200 evaluation + the frozen decision rule
  (sharded, because this sandbox blocks multiprocessing pipes).
- `tools/dewarp_ref/decompose_error.py` — new: scale maps, quantiles, correlation, ring split for
  the three selected heavy samples.
- `tools/dewarp_ref/evaluate_point_counts.py` — new: 5/9/13/17 points per edge, fold handling, GT
  border check.
- `tools/dewarp_ref/make_contact_sheet.py` — new: the six-row contact sheet.
- `tools/dewarp_ref/tests/test_fidelity_analysis.py` — new: 26 tests.
- `tools/dewarp_ref/README.md` — new commands and file table.
- `.gitignore` — `/tools/dewarp_ref/out/` (analysis output, never committed).
- `docs/HUMAN_QUEUE.md` — "Review follow-ups for the next C++ slice" (7 items, own commit).

### Gates

Python dewarp tests **62/62 OK** (36 existing + 26 new, 9.8 s). Metric controls **ALL PASS**.
200-sample candidate evaluation **0 failures**. Point-count evaluation: 3 fold rejections at 13/17
points, reported not hidden. `.\gradlew.bat test` **BUILD SUCCESSFUL** (203 tasks up-to-date; no
Android/native input changed, so `assembleDebug`/lint/instrumented/16 KB were not re-run).

Stubs added: none.

Decisions/ADRs: **ADR 006** (protocol frozen before measurement; results; no candidate adopted).
Also `docs/HUMAN_QUEUE.md` next-C++-slice follow-ups (7 items from the review).

### Open issues / questions

1. **The decision hinges on one ring-only condition.** C1/C2 fail only moderate/jittered hcv, and
   only with the boundary ring included; with the ring excluded they beat the homography on
   moderate and heavy in both modes. Whether the T-13b gate should use ring-included hcv is a metric
   decision that needs a new ADR and a full re-baseline; it is not taken here.
2. **C1/C2 fitted aspect is worse than C0's** (heavy 1.0311 vs 1.0193; homography 0.9966) and the
   AUTO frame is 5.2% wider on heavy. A port must keep C0's output size and must not use the
   dewarp's measured lengths for the aspect.
3. **Residual curl is irreducible with contour-only information** (r = 0.96-0.98 with the page's own
   compression; ~21 px RMS left on heavy). A port must not be sold as a heavy-page fix.
4. **More control points buy edge fit, not fidelity, and add fold risk** under jitter (3 rows at
   13/17 points). Feeds T-07 and T-13b; the editor default should stay 9.
5. Jittered boundary mismatch is dominated by the jitter itself (~1.1 px mean at every tier), so it
   is not a useful quality signal for delivered contours; a smoothing step (spec 3.2) is what would
   move it.
6. Carried from T-02a/T-02b: HWASan (arm64) and the 16 KB runtime check on a 16 KB-page device.
7. Section 11 second-opinion review of the dewarp math is still required before merge, now with ADR
   006 as additional material.

### Human checklist

1. **Decision (blocking any port):** accept "no adoption" as the T-04c outcome, or direct a new ADR
   that redefines the primary hcv (interior-only) and re-baselines every table. Nothing is ported
   either way without a separate slice.
2. **Visual check:** open `tools/dewarp_ref/out/contact_sheet_heavy.png`; expect six rows, and in
   every row the right-hand (c2) grid closer to regular than the middle (c0) grid. The GT grid is
   drawn at flat fractions k/8, so "straight, evenly spaced, axis-aligned" is correct.
3. **Section 11 second opinion:** review ADR 006 (protocol, results, recommendation) together with
   ADR 005. No code change is requested.

---

# M1 — Core loop

## T-05 CameraX capture  (branch: `slice/T-05-camera-capture`, commits: 421e7f1 feature + unit tests, 5af0965 instrumented tests, faa4965 wider instrumented timeouts, c17d50b docs)

Status: **DONE-PENDING-HUMAN** — every automatable AC is green (JVM tests, emulator instrumented
tests including a real capture, debug/actual resolution logging on both a phone and the emulator).
Real-camera behaviour (focus, exposure, torch, rotation, real capture) is **not** verified and is
queued for the human; the AC for it is explicitly **not** marked done.

### What was built

1. **`CoordinateMapper`** (`:feature:camera`, pure Kotlin, no Android types): buffer -> analysis crop
   -> display-normalized -> preview/ViewPort and EXIF-normalized full-res, plus the inverse of every
   path. `ImageInfo.rotationDegrees`, the `ImageProxy` crop rect, `sensorToBufferTransformMatrix`
   (cross-use-case mapping and reflection detection) and aspect mismatch are all handled explicitly;
   the maths is written down in ADR 007 section 3 **before** the code, as AGENT_RULES 11 requires.
   Tests were written first: rotations 0/90/180/270, crop-rect differences, aspect mismatch (4:3 in
   a 9:16 and in a 2:1 view), mirroring composed with rotation, `sensorToBuffer` scale-only
   cross-use-case agreement, perspective matrices, and round-trip identity for every pair within
   1e-6. **Two expectations in my first draft were wrong** (the crop-translation test compared two
   different crop widths, and the truncation test cut bytes after the APP1 segment); both were
   corrected with the arithmetic spelled out, not by loosening a tolerance.
2. **`ExifOrientation` + `JpegDimensions`**: hand-written JPEG/EXIF readers (both TIFF byte orders,
   all 8 orientation values, missing APP1, truncation, non-JPEG). No `androidx.exifinterface` was
   added; the orientation value maps to rotation/mirror/size-swap, which is what the mapper needs.
3. **`CameraSession`**: `Preview` + `ImageAnalysis` + `ImageCapture` in one `UseCaseGroup` with one
   4:3 `ViewPort` (FILL_CENTER), 12 MP capture cap (bound `4000x3000` = 12.0 MP) with
   `FALLBACK_RULE_CLOSEST_LOWER`, analysis bounded at 960x720 with closest-lower-then-higher,
   `STRATEGY_KEEP_ONLY_LATEST`, Y-plane-only analyzer that closes the `ImageProxy` in a `finally`,
   tap-to-focus with `FocusMeteringAction`, torch, `targetRotation` updates with a rebind, and
   unbind on detach. Requested vs actual resolutions come from the three use cases'
   `getResolutionInfo()` (all three exist in 1.7.0, verified with `javap` on the resolved jars, not
   from memory) plus the live `ImageProxy` and the stored JPEG's own SOF/EXIF.
4. **Capture**: `filesDir/pages/<uuid>/original.jpg`, written by CameraX itself and never decoded,
   re-encoded or reoriented. The stored size and EXIF orientation are read back from the file.
5. **Screen + state**: `CameraViewModel` (`StateFlow`, `AndroidViewModel`, no `Activity`/`View`
   references) and a minimal Compose screen (preview, shutter, tap-to-focus ring, torch toggle,
   permission rationale, denied state with an "Open app settings" path, thumbnail-only result, debug
   text). `:app` now launches on it; the template greeting is gone.

### AC results

- `CoordinateMapper` unit tests, rotations/crops/aspect/mirror/round-trip: **PASS** (24 tests;
  worst round-trip error ~1e-13, asserted at 1e-6).
- EXIF reader: **PASS** (10 tests, both byte orders, all 8 values, truncation -> NORMAL).
- JPEG geometry + thumbnail subsampling: **PASS** (5 tests).
- `ImageProxy` always closed, including when the callback throws: **PASS** (4 tests on the close
  seam).
- Shared `ViewPort` with three use cases bound on a real camera: **PASS** (emulator instrumented
  test; three `ResolutionInfo` entries, analysis crop 3:4 in buffer = 4:3 upright).
- Analysis 4:3 at <= 960x720, capture <= 12 MP: **PASS** on the emulator (640x480 crop 360x480;
  capture 1280x960) and on the phone (960x720 crop 540x720; capture 3264x2448 = 8.0 MP, the largest
  4:3 size the 3-stream combination supports under the 12 MP cap).
- Capture to `filesDir/pages/<uuid>/original.jpg`: **PASS** (emulator instrumented capture, stored
  720x960 with EXIF 6 -> upright 960x720; plus the path-layout test).
- EXIF consistency against `cv::imread` for orientations 6, 3 and 8: **PASS** (dimensions and marker
  cell agree; see below).
- Debug requested-vs-actual text on screen: **PASS** on device (read back with `uiautomator dump`).
- Real focus/exposure/torch/rotation/capture behaviour: **NEEDS HUMAN** (`docs/HUMAN_QUEUE.md`).

### Verification

```
Gates: assembleDebug OK | lint OK (0 errors; feature:camera "No issues found") |
       test OK (44 unit tests: 43 feature:camera + 1 app) | 16 KB check OK (24/24 libraries)
Instrumented: 5/5 on Medium_Phone_API_36.1 (API 36, x86_64, 4 KB pages)
```

- Unit tests: `CoordinateMapperTest` 24, `ExifOrientationTest` 10, `JpegGeometryTest` 5,
  `YPlaneAnalyzerTest` 4. Instrumented: `CameraSessionInstrumentedTest` 1 (33.5 s, real capture),
  `ExifImreadConsistencyTest` 2, `PageCaptureStoreInstrumentedTest` 2.
- **One instrumented run failed and is reported, not hidden**: on a loaded emulator (its launcher
  was ANR-ing) the session test timed out at 20 s waiting for `CaptureSaved` — the event arrived
  just after the deadline, and the failure message already listed it. The timeouts were widened
  (ready 30 s, frame 20 s, capture 90 s) and the whole gate re-ran green (faa4965). The capture
  itself took ~30 s on that emulator, which is the emulator, not the pipeline: the same test
  finished the capture well inside 20 s on the earlier run and the phone binds and previews
  immediately.
- **The EXIF assumption holds**: the instrumented test writes a real JPEG with orientation 6, 3 and
  8, and `cv::imread` (debug-only probe in `:core:imaging`) returns exactly the dimensions
  `ExifOrientation.normalizeSize` predicts and puts the stored top-left marker in the 3x3 cell the
  mapper predicts. No stop condition was triggered.
- Red phase was kept local and uncommitted. Native code changed only by a debug-only probe
  (`MOGS_DIAGNOSTIC_JNI`); the ASan/HWASan leak targets were not re-run because no shared native
  path changed, and the 16 KB alignment check was re-run (24/24 pass).
- Emulator (CameraX actually chose): Preview `1280x960` crop `720x960` rot 90; ImageAnalysis
  `640x480` crop `360x480` rot 90; ImageCapture `1280x960` crop `720x960` rot 90; captured JPEG
  stored `720x960` EXIF 6 -> `960x720`.
- Phone **Xiaomi M2101K7BG, Android 12 (SDK 31), arm64-v8a** (`adb -s DAFYWCWGINK78DCA install
  -r` succeeded; app launched and bound the camera): Preview `1600x1200` crop `900x1200` rot 90;
  ImageAnalysis `960x720` crop `540x720` rot 90, mean luma 124.9; ImageCapture `3264x2448` crop
  `1836x2448` rot 90. Available 4:3 JPEG sizes reported by the camera service include
  `4624x3472` (16 MP, above the cap), `4096x3072`, `4032x3024`, `3280x2464`, `3264x2448`,
  `2560x1920`, `1920x1440`, `1600x1200`, `1280x960`, `960x720`, `640x480`, `320x240`.
  CameraX picked `3264x2448`, not the next size up (`3280x2464` or `4032x3024`), which is exactly
  the OEM behaviour that "never trust the requested size" exists for.
- **MIUI hid the app's own `Log.d` lines from `adb logcat`** on the phone, so the phone's numbers
  were read from the on-screen debug overlay (via `uiautomator dump`), which renders the same
  strings the debug log would contain. Stated rather than glossed: the phone logcat line could not
  be captured.
- **Launch destination**: installed and launched on both devices. On the emulator (fresh install,
  permission not granted) the UI dump shows the rationale screen exactly as written
  ("Camera access is needed to scan pages" + "Allow camera access"); the activity was
  `topResumedActivity` with no `FATAL EXCEPTION` in logcat. On the phone the app launched straight
  into the live preview with the debug overlay, the shutter button and the torch toggle. The
  emulator's launcher ANR-ed twice during the UI dump (headless + swiftshader after the instrumented
  run) and its dialog covered the screen; that is emulator health, not the app, and it is why the
  emulator UI dump needed a `force-stop` of the launcher before it succeeded.

### Changed

- `gradle/libs.versions.toml` — CameraX 1.7.0 (core/camera2/lifecycle/view), concurrent-futures
  1.3.0, lifecycle-viewmodel (same 2.11.1 pin).
- `feature/camera/build.gradle.kts` — Compose + activity-compose + CameraX + test deps;
  `buildConfig` on for the debug flag.
- `feature/camera/src/main/AndroidManifest.xml` — `CAMERA` permission, optional
  `android.hardware.camera.any` feature.
- `feature/camera/src/main/java/.../coords/{Point2,SizePx,RectD,Mat3,FrameSpec,CoordinateMapper}.kt`
- `feature/camera/src/main/java/.../exif/{ExifOrientation,JpegDimensions}.kt`
- `feature/camera/src/main/java/.../capture/{PageCaptureStore,PageThumbnails,YPlaneAnalyzer}.kt`
- `feature/camera/src/main/java/.../camera/{CameraSession,ResolutionReport}.kt`
- `feature/camera/src/main/java/.../{CameraViewModel}.kt`, `.../ui/{CameraScreen,CameraDebugOverlay}.kt`,
  `.../permissions/CameraPermissions.kt`
- `feature/camera/src/test/java/...` — the four JVM test classes above.
- `feature/camera/src/androidTest/java/...` — the three instrumented test classes + `TestJpegs`.
- `core/imaging/{build.gradle.kts,src/main/cpp/CMakeLists.txt,src/main/cpp/mogs_jni.cpp}` — debug-only
  `-DMOGS_BUILD_DIAGNOSTIC_JNI=ON` and the `cv::imread` probe under `#ifdef`.
- `core/imaging/src/debug/java/.../diag/ImreadProbe.kt` — debug-only Kotlin half.
- `app/src/main/java/com/mogs/scanner/MainActivity.kt` — the capture screen is the launch
  destination; the template greeting is removed.
- `docs/adr/007-camerax-capture.md`, `docs/briefs/T-05.md`, this entry, `docs/HUMAN_QUEUE.md`,
  `docs/ENVIRONMENT.md`.
- `docs/PROGRESS.md` — also repaired: it had 19 stray cp1252 bytes and was not valid UTF-8, which
  made it unreadable by tooling (separate commit 7c9b92b).

### Decisions / notes

- **ADR 007** records the dependency set, licenses, size note (`camera-view` -> `camera-video` ->
  Guava 32.0.1-android) and the coordinate-space maths.
- `CameraSession` takes a `Preview.SurfaceProvider` and a `MeteringPointFactory` instead of a
  `PreviewView`. That is what makes the instrumented test headless (a `SurfaceTexture` is the same
  surface contract) and keeps a `View` out of anything that could outlive the screen.
- Coroutines (`StateFlow`) are used through the existing transitive classpath (CameraX/Compose/
  lifecycle expose `kotlinx-coroutines-core`); no coroutines pin was added, per the approved
  dependency list. If a future dependency change removes that exposure, an explicit pin needs
  approval.
- `Preview` has no separate "requested size" (highest available 4:3 is requested), so its debug line
  says "4:3 (device default)" and reports the actual `ResolutionInfo` size instead of inventing a
  request.

### Open issues / questions

1. ~~**Framing orientation (product question).**~~ **Resolved 2026-12-04** by ADR 007 amendment 6:
   the shared `ViewPort` is now 3:4 on a portrait display and 4:3 on a landscape one, so an upright
   phone frames an upright portrait page. The old measurement is kept below as the "before" number:
   `ViewPort(4:3, rotation=90)` was interpreted in the display frame, so on a portrait phone the
   *upright* capture was 4:3 landscape (`1836x2448` stored, EXIF 6 -> `2448x1836`) and used 56.25%
   of the capture buffer. The follow-up entry at the end of this section has the after numbers.
2. **`camera-view` pulls Guava** (~2.6 MB) through `camera-video`. Acceptable for debug; the
   release-gate size impact should be re-checked at M1 close (alternatives are in ADR 007).
3. The analysis crop and the capture share a field of view on both the emulator and the phone
   (aspect 4:3 after rotation, crop ratio 1:2 of the capture stream), and the instrumented test
   asserts it, but only one real device has been measured.
4. Carried from earlier slices: HWASan (arm64) run and the 16 KB *runtime* check on a 16 KB-page
   device are still open; the camera fragmentation matrix (spec 7) has only Xiaomi coverage so far.

### Human checklist

See `docs/HUMAN_QUEUE.md` (T-05). Short form: permission rationale and denial path, preview
orientation across rotation, tap-to-focus and its ring, torch on/off, shutter producing a thumbnail
and a file under `filesDir/pages/<uuid>/original.jpg`, and holding the phone upright **and** sideways
with a real page. The 4:3-vs-3:4 framing question is resolved (ADR 007 amendment 6).

## T-05 follow-up — Portrait framing on a portrait display (ADR 007 amendment 6)  (branch: `slice/T-05-camera-capture`, commits: f9a05b3 ADR amendment, 75d3b46 EXIF/thumbnail fix, 87ca2bd viewport framing)

Status: **DONE-PENDING-HUMAN** — the framing change is green in every automatable gate, the emulator
instrumented suite covers it against a real camera, and the phone reports the new crops in both
display rotations. A physical book page and a shutter tap on the phone remain human checks.

### The decision (open issue 1)

The `ViewPort` must follow the display orientation: upright portrait phone -> upright portrait
preview and capture. The aspect is now **3:4** at display rotation 0/180 and **4:3** at 90/270, with
`FILL_CENTER`, the same shared `ViewPort` for all three use cases, and the `ResolutionSelector`s
untouched (4:3 sensor buffers, ~12 MP cap, closest-lower fallback). The reasoning, the CameraX
mechanism and the arithmetic were written into ADR 007 section 6 **before** the code changed.

Why the old constant was wrong, verified in the pinned `camera-core-1.7.0` rather than from memory:
`ViewPorts.calculateViewPortRects` receives `cameraInfo.getSensorRotationDegrees(viewPort.rotation)`
and applies `ImageUtil.getRotatedAspectRatio` to the display aspect (inverted for 90/270) before
fitting the largest rect of that aspect into the sensor rect. A 4:3 *display* aspect on a
90-degree-mounted sensor is therefore a 3:4 *buffer* crop, i.e. a landscape upright frame.

### Sensor-area use, before -> after (the addendum asks for capture MP vs full 4:3 output MP)

"Full 4:3 output" is the `ImageCapture` buffer the 12 MP-capped 4:3 selector resolves; the stored
JPEG is the viewport crop of that buffer. Share = crop width / buffer width in portrait.

| device | display | full 4:3 output | before: capture | before share | after: capture | after share |
|---|---|---|---:|---:|---:|---:|
| phone M2101K7BG | portrait (rot 0) | 3264x2448 = **7.99 MP** | 1836x2448 = **4.49 MP** | **56.25%** | 3264x2448 = **7.99 MP** | **100%** |
| phone M2101K7BG | landscape (rot 90) | 3264x2448 = 7.99 MP | 3264x2448 = 7.99 MP | 100% | 3264x2448 = 7.99 MP | 100% |
| emulator API 36 | portrait (rot 0) | 1280x960 = **1.23 MP** | 720x960 = **0.69 MP** | **56.25%** | 1280x960 = **1.23 MP** | **100%** |
| emulator API 36 | landscape (rot 90) | 1280x960 = 1.23 MP | 1280x960 = 1.23 MP | 100% | 1280x960 = 1.23 MP | 100% |

The portrait share is `2448/3264` and `960/1280` = **0.5625**: a 3:4 rect inside a 4:3 buffer keeps
the full height and loses 25% of the width. In the new portrait configuration the buffer crop is the
full 4:3 frame, so the captured sensor area equals the landscape case (the same 4:3 sensor area) and
only the presentation rotates. The upright sizes are portrait: phone 2448x3264, emulator 960x1280.

### Requested vs actual, measured this session (all three use cases, portrait)

Emulator `Medium_Phone_API_36.1` (API 36, x86_64, sensor rotation 90), portrait (`ROTATION_0`),
from the instrumented session report:

| use case | requested | actual buffer | crop | rot | upright crop | share of buffer |
|---|---|---|---|---|---:|---:|
| Preview | 4:3 (device default) | 1280x960 | **1280x960** | 90 | 960x1280 | 100% |
| ImageAnalysis | 4:3 <= 960x720 | 640x480 | **640x480** | 90 | 480x640 | 100% |
| ImageCapture | 4:3 <= 4000x3000 | 1280x960 | **1280x960** | 90 | 960x1280 | 100% |

The captured JPEG: stored **1280x960**, EXIF **6**, upright **960x1280** (portrait). After the same
session's `ROTATION_90` rebind the report is viewport 4:3 at display rotation 90 with all three
crops full-buffer `rot 0` (upright 1280x960 / 640x480 / 1280x960): a rotation change rebinds with the
new aspect.

Phone Xiaomi M2101K7BG (Android 12, SDK 31, arm64-v8a, sensor rotation 90), read from the debug
overlay with `uiautomator dump` (MIUI hides the app's own `Log.d`):

| display | use case | requested | actual buffer | crop | rot | upright crop |
|---|---|---|---|---|---:|---|
| portrait (rot 0) | Preview | 4:3 (device default) | 1600x1200 | **1600x1200** | 90 | 1200x1600 |
| portrait (rot 0) | ImageAnalysis | 4:3 <= 960x720 | 960x720 | **960x720** | 90 | 720x960 |
| portrait (rot 0) | ImageCapture | 4:3 <= 4000x3000 | 3264x2448 | **3264x2448** | 90 | 2448x3264 |
| landscape (rot 90) | Preview | 4:3 (device default) | 1600x1200 | 1600x1200 | 0 | 1600x1200 |
| landscape (rot 90) | ImageAnalysis | 4:3 <= 960x720 | 960x720 | 960x720 | 0 | 960x720 |
| landscape (rot 90) | ImageCapture | 4:3 <= 4000x3000 | 3264x2448 | 3264x2448 | 0 | 3264x2448 |

Before this change the same phone reported `Preview crop 900x1200`, `ImageAnalysis crop 540x720`,
`ImageCapture crop 1836x2448` (all 56.25%), i.e. a 3:4 slice of each 4:3 buffer. The landscape run
was taken after the app was already bound in portrait (forced with `wm user-rotation lock 1`), so it
also demonstrates the runtime rebind on the phone, not just a fresh bind. The overlay printed
`matches` for every line in both rotations and no `MISMATCH`.

### Changed

- `docs/adr/007-camerax-capture.md` — **section 6 amendment** (decision, verified mechanism, area
  arithmetic, consequences, rejected alternatives), written before the code.
- `feature/camera/src/main/java/.../camera/ViewPortFraming.kt` (new) — Android-free framing type:
  display rotation -> 3:4 or 4:3, orientation/aspect checks with a one-pixel rounding tolerance
  (`aspectWidth + aspectHeight` units), and the human-readable verdict strings.
- `.../camera/CameraSession.kt` — the shared `ViewPort` is built from
  `ViewPortFraming.forDisplayRotation(surfaceRotation)`; the report carries the framing.
- `.../camera/ResolutionReport.kt` — the viewport plus each use case's upright crop and a
  `matches`/`MISMATCH` verdict, so the debug overlay is the proof on screen.
- `.../coords/FrameSpec.kt`, `.../coords/CoordinateMapper.kt` — one shared `uprightSizeOf` helper
  instead of two copies of the rotation rule.
- `.../ui/CameraScreen.kt` — `DisplayManager.DisplayListener` tracks the display rotation so a change
  rebinds (and the aspect follows); the thumbnail frame takes the upright capture's aspect.
- `.../CameraViewModel.kt` — the capture debug line states whether the upright page is portrait.
- `.../capture/PageThumbnails.kt` — applies `ExifOrientation` (rotate, then mirror) to the
  **downsampled** bitmap only, so the thumbnail is upright and portrait-shaped.
- `.../exif/ExifOrientation.kt` — **fix:** values 5 (transpose) and 7 (transverse) had their rotations
  swapped for the pipeline's "rotate, then mirror" order. Found while testing the thumbnail: an
  independent `cv2.imread` probe puts a stored top-left marker in TL/TR/BR/BL for values 1..8, while
  the old pair mapped 5 -> BR and 7 -> TL. Now 5 = 90 + mirror, 7 = 270 + mirror. The shipping path
  (back camera, EXIF 6) is unaffected; the mirrored path is now correct instead of untested.
- Tests: `ViewPortFramingTest` (new, 9 tests), `ExifOrientationMappingTest` (new, 2 tests),
  `PageThumbnailsInstrumentedTest` (new, 2 tests), `CoordinateMapperTest` (+2, one expectation
  rewritten with its arithmetic), `ExifOrientationTest` (5/7 table corrected),
  `ExifImreadConsistencyTest` (widened from 3/6/8 to all eight values),
  `CameraSessionInstrumentedTest` (portrait framing for all three use cases, the overlay verdict,
  the EXIF-normalized portrait capture, and the landscape rebind).

### AC results

- Shared `ViewPort` is display-relative (3:4 portrait, 4:3 landscape): **PASS** — `ViewPortFramingTest`
  9/9; the emulator and phone reports above show `viewport 3:4 at display rotation 0` with every
  upright crop 3:4 portrait and `matches`.
- Portrait preview/analysis/capture crops are portrait-shaped and 3:4 within rounding: **PASS** —
  emulator `960x1280` / `480x640` / `960x1280` (all `|w*4 - h*3| = 0`), phone `1200x1600` / `720x960` /
  `2448x3264` (all exactly 3:4). Instrumented assertion on the camera, not just a unit test.
- Stored capture upright is portrait after EXIF normalization: **PASS (emulator)** — stored
  `1280x960`, EXIF 6 -> `960x1280`; the test also checks the stored buffer is 4:3 (one pixel of
  rounding) and the upright shape is 3:4. Phone: crop measured `3264x2448` (the region the capture
  writes); a shutter tap is a human item (see open issues).
- A rotation change rebinds with the new aspect: **PASS** — instrumented `ROTATION_90` rebind within
  the session (4:3 landscape, all crops full-buffer `rot 0`), and the phone's overlay switched from
  the portrait to the landscape report on a running session.
- `ResolutionSelector` unchanged (4:3, ~12 MP cap, closest-lower): **PASS** — the requested strings
  and the actual capture sizes are the same as before (`3264x2448` phone, `1280x960` emulator);
  only the crop changed.
- `CoordinateMapperTest` expectations updated, no tolerance loosened: **PASS** — the portrait cover
  fit is now `scale = max(1080/480, 2400/640) = 3.75`, offsets `-360/0`, edges `(-360,0)` and
  `(1440,2400)`; the arithmetic is in the test.
- Thumbnail upright for every EXIF value: **PASS** — `PageThumbnailsInstrumentedTest` 2/2, the red
  marker's quadrant matches `cv::imread` for orientations 1..8; `ExifImreadConsistencyTest` all eight.
- Orientation and screen lock audit (addendum 1): **PASS** — no `android:screenOrientation`,
  `configChanges`, or `setRequestedOrientation` anywhere in the app or feature manifests
  (`grep` over the repository: no matches), and none was added. Both devices' manifests allow all
  rotations; the app follows the display rotation.

### Gates

```
assembleDebug OK | lint OK (app: 0 errors, 6 pre-existing version warnings;
                      feature:camera: "No issues found")
test OK (55 feature:camera + 1 app unit tests, 0 failures)
instrumented OK (7/7 on emulator-5554, API 36, x86_64)
16 KB check OK (24/24 packaged libraries, ELF64 PT_LOAD align 0x4000)
```

- Emulator instrumented: `CameraSessionInstrumentedTest` 1 (14.2 s incl. capture and rebind),
  `PageThumbnailsInstrumentedTest` 2, `ExifImreadConsistencyTest` 2, `PageCaptureStoreInstrumentedTest`
  2. Run with `ANDROID_SERIAL=emulator-5554` so the phone is not a factor (see open issue 1).
- The phone *app* build installed and ran with `adb -s DAFYWCWGINK78DCA install -r` and was measured
  from the overlay in both rotations.

### Open issues / questions

1. **The phone cannot run the instrumented suite in this environment.** MIUI rejects installing a
   new test package: `INSTALL_FAILED_USER_RESTRICTED` via `adb install`, and the Gradle test engine's
   `INSTALL_GRANT_RUNTIME_PERMISSIONS` install fails with a `SecurityException`. With the phone
   attached, `:feature:camera:connectedDebugAndroidTest` therefore exits non-zero (the emulator's 7
   tests still pass) unless `ANDROID_SERIAL=emulator-5554` is set. App APK updates install fine. Not
   a code problem; recorded in `docs/ENVIRONMENT.md`.
2. **The phone's stored JPEG for the new framing is not measured.** MIUI also blocks input
   injection (`input tap/keyevent` -> `INJECT_EVENTS`), so the shutter could not be tapped. The crop
   is measured and the emulator proves stored == crop; the human checklist asks for the real page
   photo and the thumbnail check.
3. **Sensor mounts of 0/180 degrees** would get a 3:4 crop of the 4:3 buffer in portrait (56.25%
   area) - still correctly oriented, but not the full frame. Both measured devices are 90-degree
   mounts, where the crop is the full sensor. Nothing to fix unless a tablet-class device is in
   scope.
4. **The EXIF 5/7 fix touches `CoordinateMapper`'s mirrored path**, a Section 11 high-risk component.
   It is covered on the JVM (`ExifOrientationMappingTest`) and on device against `cv::imread`
   (`ExifImreadConsistencyTest`, all eight values), but it deserves the second-opinion review.
5. Carried from earlier slices: HWASan (arm64) and the 16 KB *runtime* check on a 16 KB-page device.

### Human checklist

`docs/HUMAN_QUEUE.md` -> "T-05" (framing question removed; upright-hold, sideways-hold and real-page
thumbnail steps added).

## T-05 fix — detekt gate (CI red, 124 findings)  (branch: `slice/T-05-camera-capture`)

Status: **DONE** locally; the CI re-run is a human item (nothing is pushed from this session).

Trigger: GitHub CI failed the `build and test` job at detekt with `Analysis failed with 124 issues`
— all 124 in `:feature:camera`, none in a test source set. The slice gates had been
`assembleDebug lint test`, which does not run detekt; CI runs `./gradlew build test`, which does.
Cause, per-rule fix and the full before/after counts are in `docs/DEBUG_LOG.md` (2026-12-09 entry).

Changed:
- `feature/camera/src/main/java/.../coords/{RotationDegrees,FrameNormalizer,CoordinateMapperConversions}.kt`
  (new) and `{FrameSpec,Mat3,CoordinateMapper}.kt` — the four rotations, the row-major 3x3 layout
  and the per-frame conversion maths each named/split once.
- `feature/camera/src/main/java/.../exif/{JpegSource,ExifSegmentReader}.kt` (new) and
  `{ExifOrientation,JpegDimensions}.kt` — a total, bounded read contract; format constants named;
  the marker/IFD walkers rewritten as single-exit loops; a file that cannot be read reports why
  through an `onFailure` callback instead of dropping the exception.
- `feature/camera/src/main/java/.../camera/{CameraUseCases,ResolutionReporter}.kt` (new) and
  `{CameraSession,ResolutionReport}.kt`, `.../ui/{CameraScreen,CameraDebugOverlay}.kt`,
  `.../capture/{PageThumbnails,YPlaneAnalyzer}.kt` — long methods split, ARGB literals named,
  single-exit helpers.
- `AGENT_RULES.md` section 4.1 — `detekt` added to the per-slice gate, plus the rule that a slice is
  not reported done until the same Gradle commands as CI's build job have been run (own commit).
- `docs/DEBUG_LOG.md` — symptom with per-rule/per-file counts, then cause, fix and re-verification.

Gates (all re-run after the fixes):
```
detekt (all modules) OK (0 issues, was 124)
build test --no-daemon --stacktrace OK (CI build job command, 9m 1s)
lint test OK (app 0 errors / 6 pre-existing version warnings; feature:camera "No issues found")
test OK (56 unit tests: 55 feature:camera + 1 app, 0 failures — same tests as before)
build_opencv.py --check OK (14 artifacts) | 16 KB check OK (32/32 libraries)
instrumented OK (:core:imaging 20/20, :feature:camera 7/7, emulator-5554, then shut down)
```

Stubs added: none. Decisions/ADRs: none; no dependency, permission or config change
(`config/detekt/detekt.yml` untouched, no suppression, no baseline).

Open issues / questions:
1. The CI run itself is unverified until the human pushes (`docs/HUMAN_QUEUE.md`, T-05).
2. `MagicNumber` for *format* constants (JPEG markers, IFD offsets, matrix indices) is high volume
   and low value even after naming; a config-level decision (e.g. a reviewed `ignoreNumbers`
   extension) is proposed for the human, not taken.

---

## T-06 Project/page storage  (branch: `slice/T-06-page-storage`, commit: 71af497)

Status: **DONE-PENDING-HUMAN** — every automatable AC is green, including a real force-stop/relaunch
cycle on `emulator-5554`. The phone checklist (real photos + force-close + delete + restart) and the
CI run remain human items; nothing was pushed.

### What was built

1. **`:core:model` contracts** — `PageRepository` (split into the `PageQueries`/`PageMutations`
   super-interfaces so no single type declares 13 storage operations), `Page`, `Project`,
   `FilterSpec`/`FilterName` (`Original`, `MagicColor`, `BW`, `Grayscale`, `ShadowRemoval`, parameters
   map, defaults; **no filters implemented**), `ProjectId`/`PageId`, and the thread-safe
   `PageAutosave` (300 ms debounce, per-field merge, `flush()`).
2. **`:data` Room v1** — `ProjectEntity`, `PageEntity` (spec 2.5 fields + `projectId`, `createdAt`,
   `contourNeedsReview`, `originalMissing`), `DerivedArtifactEntity` keyed by
   `(pageId, revision, filterHash, kind)`. Schema exported to `data/schemas/` and committed
   (`identityHash f39bcf4e…bcd6`); **no `fallbackToDestructiveMigration`** and
   `MigrationTestHelper` scaffolding reads the exported schema as an androidTest asset.
3. **Contour/filter JSON** — `ContourJson` DTO/codec with validating read and write, 256 KB cap,
   deterministic encoding, and the 8% inset default (5 points per top/bottom edge, corners + 3
   evenly spaced interior points, no side points). A corrupt/invalid contour reads as the default and
   flags `contourNeedsReview` (persisted with an idempotent UPDATE). `FilterSpecJson` falls back to
   `Original` for malformed/unknown specs.
4. **Repository semantics** — atomic append (`max(orderIndex)+1`), revision bump only on a real
   contour/filter/rotation change (read + write in one `withTransaction`), row-first then file delete,
   atomic reorder with exact-permutation validation, startup sweep (delete files with no row; flag
   and keep rows with a missing original), main-safe `suspend` API, `Flow` observers.
5. **Derived-artifact cache** — `cacheDir/derived/<pageId>/<revision>/<filterHash>/<kind>`, atomic
   temp+rename writes, missing file = miss + row removed, revision invalidation on write, 200 MB cap
   with pure LRU selection, tested with fake bytes/files and a seeded clock.
6. **Hilt/startup** — database, DAOs (read/write split), repository, cache, autosave and an
   `@ApplicationScope` scope in a `SingletonComponent` module. `MogsApplication` starts
   `PageStorageStartup` (default project `default` + orphan sweep). `MainActivity.onStop` flushes
   autosave; T-07 supplies the edits.
7. **Camera + pages UI** — after a capture `CameraViewModel` calls
   `addPage(projectId, storedJpegPath, exifRotation.rotationDegreesClockwise)`. A new
   `:feature:pages` screen shows a thumbnail grid (existing downsampled `PageThumbnails.decode`,
   never full-res), the live page count, and long-press delete with a confirmation dialog; it is
   reachable from the camera screen via a two-state `rememberSaveable` switch in `:app` (no
   navigation dependency).
8. **Tests first** — the JVM tests (default contour, JSON round-trip/corrupt fallback, filter
   fallback, revision policy, LRU selection, autosave merge/flush) were written before the codecs and
   wiring existed (red phase local, uncommitted). The instrumented tests use an in-memory database for
   the DAOs, repository rules, delete order, sweep, reorder, corrupt-contour recovery, cache and the
   exported-schema migration scaffold. `ProcessDeathSeedTest`/`ProcessDeathVerifyTest` plus
   `tools/process_death_check.py` are host-orchestrated around a real `am force-stop`.

### AC results

- **Pure-Kotlin `PageRepository`; `:feature:camera` sees only the interface**: PASS —
  `:feature:camera`'s build file has no `:data` dependency; Hilt wiring lives in `:app`
  (`StorageEntryPoint`). `gradle :feature:camera:dependencies` shows `:core:model` only.
- **Room v1 schema, exported, no destructive fallback, migration scaffolding**: PASS — schema
  `data/schemas/com.mogs.scanner.data.db.MogsDatabase/1.json`; `grep -R
  fallbackToDestructiveMigration` has no match; `MogsDatabaseMigrationTest` 2/2 on the emulator opens
  the exported v1 database and asserts the three tables and the `pages` columns.
- **Default contour / JSON / corrupt fallback**: PASS — 7/7 `ContourJsonTest`; 7/7
  `DerivedArtifactCacheTest`; instrumented `aCorruptContourIsReplacedByTheDefaultAndThePageIsFlagged`
  verifies the fallback, the 5-point default and the persisted flag.
- **Revision rules, delete order, reorder, sweep, flows, main safety**: PASS — 8/8
  `PageRepositoryTest`, including `revisionsBumpOnlyWhenContentActuallyChanges` (1→2→2→3→3→4→4),
  `deletePageDeletesTheRowBeforeTheFiles` (the fake file operation queries the DB at delete time and
  finds the row already gone), `reorderIsAtomicAndRejectsAnIncompleteOrDuplicatedList`, and
  `sweepRemovesFilesWithoutRowsAndFlagsRowsWithoutFiles` (orphan deleted; missing row kept + flagged).
- **Autosave debounce + flush**: PASS — 6/6 `PageAutosaveTest` (5 rapid writes → one write; two
  fields both persist; flush writes without waiting; a stale batch cannot overwrite a newer edit).
  `MainActivity.onStop` calls `flush()`; no screen edits yet (no editor in T-06).
- **Cache miss / invalidation / cap**: PASS — 7/7 `DerivedArtifactCacheTest` and 7/7
  `LruEvictionTest`: deleted file → miss + row removed; revision 2 write deletes revision 1 row/file;
  cap eviction is LRU and deterministic; the just-written artifact is not evicted by its own write;
  no `.part` file left.
- **Hilt + default project + `addPage` after capture + pages screen**: PASS — `assembleDebug` builds
  the Hilt graph; the default project exists in the DB (`default`/`My scans`); a capture now creates a
  page row with its EXIF rotation (code path in `CameraViewModel.saveCapturedPage`, compiled and
  covered indirectly by the process-death/flows tests). UI smoke on `emulator-5554`:
  camera screen → "Pages" → header "3 pages" and a 3-cell grid; long-press → "Delete page 1?" with
  Cancel/Delete; Delete → "2 pages"; force-stop + relaunch + Pages → still "2 pages", and
  `run-as … ls files/pages` shows `seed-1`, `seed-2` only (`seed-0` row and directory deleted). The
  cells showed placeholders because the seeded files are 4-byte fakes, not JPEGs; real thumbnails are
  part of the phone checklist.
- **Process death**: PASS — `ProcessDeathSeedTest` wrote 3 pages (ids `seed-0..2`, EXIF 90/0/0) in
  process 1; the script force-stopped the app and asserted `pidof` returned nothing; `MainActivity`
  relaunched as `topResumedActivity` in a new process (pid 9009); after a second force-stop,
  `ProcessDeathVerifyTest` in a fresh process read the database and asserted all 3 ids, order,
  rotations, revision 1, 5-point contours at 0.08/0.92, no review flag, and existing JPEG files.
  Output: `PASS: three pages and their contours survived a real process kill`.
- **Gates** (see below): PASS.

### Gates

```
build test detekt lint --no-daemon --stacktrace: BUILD SUCCESSFUL
        (first full run 8m 4s; final rerun after the onStop change 3m 55s, mostly up-to-date)
detekt: 0 issues (was 8 in the first run; split DAO/repository interfaces and simplified
        return/throw counts — no suppression, no baseline, config untouched)
lint: app 0 errors, 9 warnings — all 9 are NewerVersionAvailable version advisories
      (6 pre-existing + 3 for the deliberately pinned serialization plugin 2.2.10,
      serialization-json 1.9.0, coroutines 1.9.0); every other module "No issues found"
unit tests: 84/84 (was 56): core:model 6, data 22, feature:camera 55, app 1
instrumented: :data 21/21 (emulator-5554, API 36), :feature:camera 7/7,
              process-death 2/2 host-orchestrated phases
python tools/build_opencv.py --check --abi arm64-v8a,x86_64: OK (14 artifacts)
python tools/check_16kb_alignment.py --require-any app/build/intermediates/merged_native_libs:
      32/32 libraries pass page-size alignment
APK sizes: app-release-unsigned.apk 33,748,241 B; app-debug.apk 48,770,700 B
```

### Changed

- `gradle/libs.versions.toml`, `build.gradle.kts` — Room 2.8.5, serialization 1.9.0,
  coroutines 1.9.0 (already-resolved version), serialization plugin, Compose foundation, Room
  runtime/ktx/compiler/testing library aliases.
- `core/model/build.gradle.kts`, `core/model/src/main/java/.../{PageIds,FilterSpec,Page,
  PageRepository,PageAutosave}.kt`, `core/model/src/test/java/.../PageAutosaveTest.kt`.
- `data/build.gradle.kts`, `data/schemas/**`, `data/src/main/java/.../db/**`, `.../dao/**`,
  `.../json/**`, `.../repo/**`, `.../cache/**`, `.../di/**`, `.../startup/**`.
- `data/src/test/java/.../{ContourJsonTest,FilterSpecJsonTest,LruEvictionTest,RevisionPolicyTest}.kt`.
- `data/src/androidTest/java/.../{PageDaoTest,PageRepositoryTest,DerivedArtifactCacheTest,
  MogsDatabaseMigrationTest}.kt`.
- `feature/pages/build.gradle.kts`, `.../PagesViewModel.kt`, `.../PagesScreen.kt`.
- `feature/camera/.../{CameraViewModel,CameraScreen}.kt` — repository injection, `addPage` after
  capture, and the "Pages" action.
- `app/build.gradle.kts`, `app/src/main/java/.../{MainActivity,MogsApplication,StorageEntryPoint}.kt`.
- `app/src/androidTest/java/.../storage/{ProcessDeathSeedTest,ProcessDeathVerifyTest}.kt`,
  `tools/process_death_check.py`.
- `docs/{briefs/T-06.md,adr/008-page-storage.md,PROGRESS.md,HUMAN_QUEUE.md,ENVIRONMENT.md,
  DEBUG_LOG.md}`.

### Stubs added

None. Test fakes (`RecordingPageRepository`, `RecordingFileOps`) live only in `src/test` /
`src/androidTest`; no stub is shipped.

### Decisions/ADRs

**ADR 008** — schema v1, extra columns, contour/filter JSON, revision semantics, file lifecycle,
cache policy, autosave, Hilt/startup (`awaitReady`), module/UI note, migration policy, process-death
method, measured sizes. Dependency record: Room 2.8.5 (Apache-2.0), serialization 1.9.0
(Apache-2.0; newest stable compatible with Kotlin 2.2.10 — 1.13.0 needs Kotlin 2.4.10),
coroutines 1.9.0 (Apache-2.0; required by the requested `Flow` API and already the graph's version).

### Open issues / questions

1. **CI is unverified until the human pushes**; this session did not run any network git.
2. **Lint: 3 new version advisories** (`kotlinx-serialization-json` 1.13.0,
   `kotlinx-coroutines-core` 1.11.0, Kotlin serialization plugin 2.5.0). They are the same
   `NewerVersionAvailable` category as the 6 pre-existing warnings and cannot be fixed without the
   Kotlin/dependency alignment that needs approval (ADR 008 §2.1/§2.2). No suppression, baseline or
   config change.
3. **Autosave is not exercised by a shipped screen** because there is no editor until T-07. The
   debouncer is unit-tested, Hilt-provided, and `onStop` flushes the singleton; T-07 must call
   `submit()` on edits (ADR 008 §14).
4. **`:feature:pages` depends on `:feature:camera`** to reuse `PageThumbnails` rather than duplicating
   the EXIF/thumbnail code (ADR 008 §10). Revisit when a neutral image-preview module exists.
5. **The process-death tests are host-orchestrated** (`tools/process_death_check.py`) and are not
   part of `connectedDebugAndroidTest`, because `am force-stop` cannot be issued from inside the
   instrumentation process. Running the app's connected suite without the script would run the two
   phases in one process; the script is the authoritative check.
6. **Emulator health**: after the instrumented runs, Pixel Launcher/System UI ANR-ed repeatedly and
   `uiautomator dump` blocked on the live camera preview. The UI smoke used `screencap` + `input tap`
   after force-stopping the launcher (and a clean reboot for the final run); this is emulator noise,
   not app code (same class of issue as T-05). `docs/ENVIRONMENT.md` records the workaround.
7. **Duplicate `addPage` for the same capture path** aborts on the primary key (no silent overwrite);
   no UI can trigger it today, but a retry path in T-07 should handle it explicitly.
8. **Backup**: `allowBackup` still includes the DB and `filesDir/pages` while `cacheDir` is not
   backed up; the cache handles that as a miss, but whether pages should be backed up is an open
   product question (ADR 008 §14.3).

### Human checklist

`docs/HUMAN_QUEUE.md` → "T-06": push/CI, then on the phone take 3 photos, open the pages screen,
force-close and reopen (3 pages still there), delete one and restart (2 pages, gone); optional
`run-as … ls files/pages` check.

## T-06b Capture-screen layout: the shutter disappeared after the first capture  (branch: slice/T-06-page-storage, commits: c63c5c6 toolchain, be7834b fix + tests + records)

Status: **DONE-PENDING-HUMAN** - every automatable AC is green (6 new Compose layout tests on the
emulator, the full CI gate, and an emulator before/after dump of the real app). The real-phone
three-photo run is the only open item and is queued in `docs/HUMAN_QUEUE.md`.

Trigger: the phone report (Xiaomi M2101K7BG, Android 12, portrait) - after the first capture the
shutter disappeared, the thumbnail and four debug lines appeared at the bottom, "Pages" was drawn
under the status bar and the debug box covered a third of the preview. Root cause, hypothesis check,
red phase and measurements: `docs/DEBUG_LOG.md` (2026-12-09 entry).

### Root cause (verified, and different from the report's hypothesis)

Not "the text pushes the shutter below the screen": the shutter is **width-starved to 0x0 in place**.
It shared one `Row` with the thumbnail and the four status/path lines. The text is an unweighted Row
child measured first, with the Row's whole remaining width; the long
`.../pages/<uuid>/original.jpg` path made it 996 px wide, so the shutter was measured with ~0 px and
`Modifier.size(76.dp)` could not exceed that. `uiautomator`: shutter `[440,2158][640,2358]` before the
capture (already 21 px into the gesture area), `[0,0][0,0]` after it - still clickable and enabled, so
invisible rather than gone. The top row sat 41 px inside the 63 px status bar, and the debug overlay
had no maximum height, no scroll and no toggle.

### What changed

- `ui/CameraScreen.kt` - every control is now an independent slot of one Box inside a single
  `windowInsetsPadding(WindowInsets.safeDrawing)` container (the preview stays full-bleed); the
  layout rules are documented at `CameraContent`.
- `ui/CameraControls.kt` (new) - the fixed top row ("Pages", debug toggle, torch), the fixed 56 dp
  thumbnail slot, the error messages at a fixed offset above the shutter bar, and the shutter: an
  80 dp ring-and-dot `Canvas` with `contentDescription = "Capture photo"`, no text, in its own
  bottom-centre bar of fixed height.
- `ui/CameraDebugOverlay.kt` - debug-only, collapsed by default, small toggle, 240 dp maximum height,
  vertical scroll, not composed while collapsed; it now also carries the capture's status/path lines.
- `gradle/libs.versions.toml`, `feature/camera/build.gradle.kts` (commit c63c5c6) - test-only
  espresso 3.5.1 -> 3.7.0 (API 36 removed the hidden `InputManager.getInstance` that Espresso 3.5.1
  reflects on) and the Compose test artifacts for the new tests; ADR 007 amendment 7.1.
- Tests: `feature/camera/src/androidTest/.../ui/CameraControlsLayoutTest.kt` (6 tests),
  `CameraLayoutTestActivity.kt` + `AndroidManifest.xml` (edge-to-edge host activity).
- Docs: ADR 007 amendments 7.1 (test toolchain, licence) and 7.2 (layout rules + measurements);
  `docs/DEBUG_LOG.md` root cause, red phase and after-numbers.

### AC results

- **Red phase on the old layout, for the right reason: PASS.** 6/6 tests failed with the expected
  messages (shutter 21 px inside the navigation bar in portrait; "not displayed" after a capture;
  missing debug toggle; 21 px inside the bar in landscape; missing content description). The first
  attempt aborted in `Espresso.onIdle` for an environment reason and was fixed first (see above).
- **Shutter displayed, enabled, >= 72 dp and inside the safe area: PASS** in all five required states
  - initial, after a simulated capture with the long path/status lines, overlay expanded, second
  capture in a row, and portrait/landscape. 6/6 instrumented tests.
- **Shutter in its own fixed bottom container, never in a text flow: PASS** - `CaptureShutterBar`
  contains only `ShutterButton`; the thumbnail and the messages are separate Box slots.
- **Circular graphic, no wrapped text, `contentDescription = "Capture photo"`, >= 72 dp: PASS** -
  80 dp (210 px at 2.625 density) `Canvas` ring + dot; the test asserts the tag and the description
  resolve to the same node and that no "Capture" text exists any more.
- **Thumbnail in a fixed slot, status/path lines only in the debug overlay: PASS** - 56 dp
  bottom-start slot; with the overlay collapsed no status text is in the semantic tree (asserted),
  expanded it is.
- **Debug overlay debug-only, collapsed by default, toggle, maximum height, scrolling, no touch
  interception when collapsed: PASS** - the panel is displayed, has a scroll action, its height stays
  under half the safe height, and it is not composed at all while collapsed.
- **Insets: top row below the status bar, bottom controls above the navigation bar, both
  orientations: PASS** - measured on the emulator: "Pages" `[893,22][1059,148]` ->
  `[64,111][166,164]`; shutter bottom `2358` -> `2305` against a navigation bar starting at `2337`.
- **Torch: clear on/off state plus contentDescription, behaviour unchanged: PASS** - the label and the
  description both read "Torch: on/off"; the shown state still comes from
  `CameraInfo.getTorchState()`; the phone screenshot shows "Torch: off" below the status bar.
- **Landscape keeps working: PASS** - the shutter stays bottom-centre above the bar in landscape too
  (choice recorded in ADR 007 7.2); the landscape instrumented test passes, plus a phone landscape
  screenshot.
- **No behaviour change to capture, storage or the camera session: PASS** - `CameraSession`,
  `CameraViewModel`, `:data` and the storage code are untouched.
- **Real-phone three-photo run: NEEDS HUMAN** (`docs/HUMAN_QUEUE.md`, T-06b).

### Gates

```
build test detekt lint --no-daemon --stacktrace: BUILD SUCCESSFUL in 7m (exit 0)
detekt: 0 issues
lint: app 0 errors, 8 warnings (all NewerVersionAvailable version advisories; was 9 - the espresso
      3.5.1 advisory is cleared by the bump), :feature:camera "No issues found"
unit tests: 84/84 (core:model 6, data 22, feature:camera 55, app 1), 0 failures
python tools/build_opencv.py --check --abi arm64-v8a,x86_64: OK (14 artifacts)
python tools/check_16kb_alignment.py --require-any app/build/intermediates/merged_native_libs:
        PASS, 32/32 libraries, ELF64 PT_LOAD align 0x4000
instrumented :feature:camera: 13/13 (7 existing + 6 new layout tests). One run had 1 failure: the
       T-05 camera-binding test timed out after 30 s waiting for Ready with no events on a loaded
       emulator; after an emulator reboot the whole suite re-ran green 13/13. Reported, not hidden.
instrumented :data: 21/21
instrumented :app: process-death seed + verify PASS ("three pages and their contours survived a real
       process kill"), ExampleInstrumentedTest 1/1
instrumented :feature:pages: no test classes exist (the connected task succeeds with 0 tests); its
       grid is still covered only by the T-06 :app UI smoke
emulator: shut down after the run (`adb emu kill`); the phone was detached before the end
```

Stubs added: none. `CameraLayoutTestActivity` lives in `src/androidTest` only.

Decisions/ADRs: ADR 007 amendments **7.1** (test-only espresso 3.7.0; Apache-2.0; no shipped
artifact; no Compose test artifact changed version) and **7.2** (layout rules, landscape choice,
measured bounds).

### Emulator evidence (real app, real CameraX capture, 1080x2400, insets 63 top / 63 bottom)

| state | shutter bounds (px) |
|---|---|
| before the fix, before capture | `[440,2158][640,2358]` - 21 px into the navigation bar |
| before the fix, after 1 capture | `[0,0][0,0]` - invisible |
| after the fix, before capture | `[435,2096][645,2305]` |
| after the fix, after 1 capture | `[435,2096][645,2305]` (identical) |
| after the fix, after 2 captures | `[435,2096][645,2305]` (identical) |

Thumbnail slot `[32,2158][179,2305]` (56 dp); the expanded overlay starts at y=227 and is capped at
240 dp. Screenshots (git-ignored): `build/ui-check/emulator-before-capture.png`,
`emulator-after-capture.png`, `emulator-fixed-after-capture.png`,
`emulator-fixed-debug-expanded.png`, plus the phone `phone-after-fix.png` (landscape) and
`phone-after-fix-portrait.png`.

### Open issues / questions

1. **The phone's three-photo run is the remaining device check** (`docs/HUMAN_QUEUE.md` T-06b). The
   fixed build was installed on the phone and portrait + landscape screenshots were taken, but MIUI
   blocks `adb shell input tap` (`INJECT_EVENTS`), so the shutter cannot be driven from the host.
2. **Test-only dependency change:** espresso 3.5.1 -> 3.7.0 was approved by the human in-session and
   is recorded in ADR 007 7.1. It is the only dependency change in this slice, affects the androidTest
   classpath only, and clears one lint advisory.
3. **`:feature:pages` has no instrumented tests** (none were ever written; T-06 covered the grid with
   an `:app` UI smoke). Not added here: that is a separate test slice, unrelated to the shutter fix.
4. Carried: CI is unverified until the human pushes; HWASan and the 16 KB runtime check remain open
   from earlier slices.

### Human checklist

`docs/HUMAN_QUEUE.md` -> "T-06b": three upright photos in a row with the shutter always visible, the
top row below the status bar, the pages screen, one landscape capture, and the debug overlay toggle.

## T-07a Photo import + contour editor  (branch: `slice/T-07a-import-editor`, commits: `12e7b66` import, `aecbcc6` editor, `c28b154` import message fix)

Status: **DONE-PENDING-HUMAN** — every automatable AC is green locally (115 JVM tests, 67
instrumented tests plus the two host-orchestrated process-death phases, detekt 0, lint 0 errors,
OpenCV check and 16 KB alignment). The phone import/editor checklist and the CI run remain human
items; nothing was pushed. Loupe, edge-snap and the live flattened preview are explicitly T-07b.

### What was built

1. **Photo import (permanent)** — `:feature:pages` has a visible Import action using
   `PickMultipleVisualMedia`; no storage permission is added. Each stream is copied sequentially to
   `cacheDir/import-tmp/`, the type is sniffed from bytes (JPEG SOF/EXIF, PNG IHDR, HEIC/WebP
   brands, otherwise unreadable), and a pure `ImportPlanner` decides:
   - JPEG <= 12 MP: moved untouched, EXIF preserved, page rotation from `ExifOrientation`;
   - JPEG > 12 MP or PNG: new native normaliser writes upright, quality-95, <= 12 MP, orientation-1
     JPEG and the page rotation is 0;
   - HEIC/WebP: "not supported: HEIC/WebP in this version"; anything else: its readable reason.
   Progress ("Importing n of m"), cancel-after-current, and a final summary are in the ViewModel.
   Successful files go through the existing `PageRepository.addPage`; a duplicate-page retry is
   detected with `getPage` and treated as success (T-06 issue 7). `PageFileOps.clearImportTemp()`
   runs from `PageStorageStartup`.
2. **Native normaliser** — `mogs::normalize::normalizeFile` in `:core:imaging`, JNI in
   `mogs_jni.cpp`, RAII `cv::Mat` only. `cv::imread` applies EXIF; the Kotlin side selects the
   reduced-colour flag from the header size (2/4/8) and the native code resizes only if still above
   the cap. No Java `Bitmap` is used for an imported full-resolution image.
3. **Editor** — new `:feature:editor` screen with the requested top bar (back, undo, redo, reset,
   copy previous, pair-lock, previous/next, zoom-to-fit) plus explicit -/+ zoom controls. The
   ~2048 px proxy is produced by the existing EXIF-correct downsampling path and cached as
   `ArtifactKind.PROXY` keyed by page/revision (`filterHash = "original"`); cache miss/eviction and
   OS-deleted files regenerate. Curves are a real Kotlin port of ADR 005's centripetal Catmull-Rom +
   dense arc-length inverse; left/right sides are straight. Handles are 48 dp targets with
   content descriptions ("Top edge point 2 of 5"), custom +/-1 px nudge actions, drag/insert/
   long-press delete, pinch zoom and two-finger pan through `EditorTransform`.
4. **Pure rules** — `ContourEditor` enforces projection-ordered points with 1%-of-edge spacing by
   backing a proposed move along its path until valid, pair-locks matching top/bottom points
   horizontally, keeps a 50-step history with one step per completed gesture, and clamps to
   [-10%, +110%]. Reset/copy/insert/delete are single steps. Completed gestures autosave through
   `PageAutosave`; native `DewarpEngine` validation is debounced 250 ms off the main thread and maps
   to OK / "shape is very tight" (cell ratio < 0.1) / "outline folds over; move a point".
5. **Review follow-ups 1-3** — `throwJava` now returns when a Java exception is pending (debug-only
   probe proves the original exception survives); `computeOutputSize` validates measured extents as
   finite doubles before any int cast, in C++ and Python; both reject >64 points per edge. Items 4-7
   stay in `docs/HUMAN_QUEUE.md` / `docs/BACKLOG.md`.
6. **Storage range** — contour JSON now permits editor points in [-0.10, 1.10] and at most 64 points
   per edge (ADR 009 section 4.3); the default stays 5 points at 8% insets.

### AC results

- Picker/import/permission: **PASS** — `PagesImportPickerTest` drives a fake `ActivityResultRegistry`
  with generated JPEG + PNG + garbage through the real launcher/importer; 2 pages added, 1 rejection
  shown as "notes.txt: unreadable"; no permission is declared. **NEEDS HUMAN** for real gallery
  photos.
- Header type sniffing / decisions / summary: **PASS** — 7 JVM tests (`ImportLogicTest`).
- Native normalisation upright for EXIF 6/3/8: **PASS** — 5/5 `NormalizeEngineTest`; dimensions and
  the red marker cell match the EXIF prediction, and output has no EXIF APP1.
- 108 MP no-OOM: **PASS** — synthetic 12,000x9,000 low-entropy JPEG generated on device and
  normalised to **3000x2250 = 6,750,000 px** in **0.798 s** (test-suite time 1.127 s); no OOM.
- Sequential import/cancel/pages-before-interruption: **PASS** by code + picker test; the importer
  copies one file at a time, never rolls back added pages, and `finally` removes the temp. The
  cancel path is unit-shaped but has no dedicated UI test.
- Startup import-temp sweep: **PASS** — `PageRepositoryTest.startupCleanupRemovesImportTemporaryFiles`.
- Editor proxy/cache: **PASS** functionally (compiled + exercised by every editor UI test through the
  real `DerivedArtifactCache`/`PageProxy`); no dedicated eviction/OS-deleted-file UI test was added.
  Underlying cache miss/eviction/revision tests are the T-06 suite.
- Kotlin/native curve parity: **PASS** — 5 committed fixtures, 129 samples/edge, worst
  **1.684e-5 px** against the 0.25 px limit.
- Editor interactions: **PASS** — 4/4 Compose tests: drag changes contour, undo/redo restores,
  long-press deletes but stops at 4, zoom keeps the 48 dp handle node the same size, and a folded
  outline shows "outline folds over; move a point".
- Pure editing rules: **PASS** — 19 JVM tests across `EditorTransform` (round trips, zoom limits,
  pan clamping), `ContourEditor` (ordering/spacing, pair-lock, insert/delete/min-4/max-64, clamp,
  50-step history, reset/copy, nudge) and `BoundaryCurve` (endpoints, <1% spacing CV, clamp, count).
- Autosave/reopen/process death: **PASS** — completed gestures submit `PageEdit.Contour`; the host
  script re-ran with a 6-point edited contour, force-stopped, relaunched, and verified revision 2
  and all six points on the edited page while the other two pages stayed at revision 1/default.
- Accessibility: **PASS by implementation + semantics assertions in Compose tests** (handles are
  nodes with the exact descriptions; nudge actions are attached). No TalkBack device run.
- Follow-up 1: **PASS** — debug-only guard probe leaves `java.lang.IllegalStateException` pending.
- Follow-up 2: **PASS** — instrumented huge-extent contour throws `IllegalArgumentException`;
  Python tests cover NaN/Inf/above-limit before `round`.
- Follow-up 3: **PASS** — 64 accepted / 65 rejected in Python, C++ and JSON; editor max is 64.
- No storage permission / no new dependency: **PASS** — no manifest permission; no version catalog
  change. `:feature:editor` adds module edges to `:data`/`:feature:camera` (existing artifacts).
- Detekt/suppressions/config: **PASS** — 0 findings, no `@Suppress`, no baseline, no config change.
- Lint: **PASS** — 0 errors, 12 warnings; all 12 are `NewerVersionAvailable`/`GradleDependency`
  version advisories (the 8 previously recorded plus Hilt 2.61 for its three artifacts and detekt
  2.0.0-alpha.8). No non-version warning. Fixing them requires the reviewed version-alignment change
  in `docs/BACKLOG.md`.

### Gates

```
./gradlew build test detekt lint --no-daemon --stacktrace: BUILD SUCCESSFUL in 2m 36s final
    (first full run 3m 30s; both on the same tree except the final import-message wording)
detekt: 0 issues (all modules)
lint: app 0 errors / 12 version advisories; feature:editor and all other modules no errors
unit tests: 115/115 (core:model 6, core:imaging 3, data 24, feature:camera 55,
             feature:pages 7, feature:editor 19, app 1), 0 failures
instrumented: core:imaging 25/25, data 22/22, feature:camera 13/13, feature:pages 1/1,
              feature:editor 5/5, app example 1/1 (emulator-5554, API 36, x86_64)
process death: seed + verify PASS ("three pages and their contours survived a real process kill",
              edited page revision 2, six points restored)
python tools/build_opencv.py --check --abi arm64-v8a,x86_64: OK (14 artifacts)
python tools/check_16kb_alignment.py --require-any app/build/intermediates/merged_native_libs:
              32/32 libraries pass (ELF64 0x4000, ELF32 >=0x1000)
emulator shut down after the run: yes
```

### Changed

- `core/imaging` — `normalize.{h,cpp}`, JNI normaliser + debug guard/synthetic-JPEG probes,
  `NormalizeEngine.kt`, max-edge/output-double validation, `throwJava` guard, tests.
- `feature/pages` — import sniffing/planning/importer, ViewModel progress/cancel/summary, Photo
  Picker UI; JVM and fake-registry instrumented tests.
- `feature/editor` (new implementation) — pure transform/contour/curve model, proxy cache, ViewModel,
  canvas/drawing/screen, 19 JVM + 5 instrumented tests including curve parity.
- `data` — import-temp sweep seam, `ArtifactKind.PROXY`, contour range/max-point validation.
- `app` — editor navigation/wiring, `StorageEntryPoint.derivedArtifactCache`, process-death edit.
- `tools/dewarp_ref` — double extent guard and 64-point maximum with tests.
- `docs/adr/009-import-and-editor.md`, `docs/BACKLOG.md`, `docs/briefs/T-07a.md`, this entry,
  `docs/HUMAN_QUEUE.md`, spec T-07 line.

Stubs added: none. Test-only native helpers are compiled under the existing debug-only
`MOGS_DIAGNOSTIC_JNI`; nothing test-only ships in release.

Decisions/ADRs: **ADR 009** (import pipeline, native normaliser, proxy/cache, Kotlin curve parity,
editor rules, validation/autosave, follow-ups). It also amends ADR 008's stored-contour range to
[-0.10, 1.10] and 64 points/edge. No dependency, permission, schema or config change.

### Open issues / questions

1. **CI is unverified until the human pushes**; this session ran no network git.
2. **Phone verification is the remaining device AC**: real gallery photos from
   `Pictures/MOGS-test`, an unsupported file, and the full editor/process-death checklist in
   `docs/HUMAN_QUEUE.md`. MIUI blocks `adb input`, so these are human steps.
3. **T-07b is not built**: no loupe, no edge-snap assist, no live flattened preview/frame-time
   measurement. ADR 009 records the split.
4. The editor now depends on `:data` for `DerivedArtifactCache` and on `:feature:camera` for the
   shared downsampling decode. Moving that code to a neutral module remains in `docs/BACKLOG.md`.
5. The proxy producer itself has no dedicated cache-eviction/OOM UI test; the cache's T-06
   miss/eviction/revision tests and the editor's use of it are green.
6. Lint has 12 version advisories (all recorded above); no non-version warning and no error.
7. The process-death edit is performed at the repository boundary, not by driving the editor UI;
   the editor's own save path is covered by `PageAutosave`/UI tests.
8. A synthetic 108 MP generator helper exists only in the debug JNI and bounded to 120 MP.

### Human checklist

`docs/HUMAN_QUEUE.md` → "T-07a": import 5 photos from `Pictures/MOGS-test`; confirm they are upright
in Pages and that an unsupported file gives a clear message; open a page, drag corners to the page
corners, add/delete a point, undo/redo, reset, pinch zoom, next page, close the app completely and
reopen to confirm the contours are restored.
