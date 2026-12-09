# Debug log

One entry per attempt, including failed attempts (AGENT_RULES 8.2). Symptom → hypothesis →
experiment → result. Never delete entries.

Template:

```
## <date> T-xx — <symptom, one line>
- Attempt 1: hypothesis / experiment / result
- Attempt 2: ...
- Resolution: fixed | escalated | abandoned (why)
```

---

## 2026-12-03 T-01 — DSH `workspace-write` sandbox cannot apply its ACL grant

- Symptom: every shell command failed before running with
  `sandbox-local: windows-acl workspace grant failed: Win32Error: SetNamedSecurityInfoW failed (Win32 5)`.
- Attempt 1: hypothesised a transient failure, retried in `danger-full-access`.
  Result: command ran. Not a repo problem; the workspace ACL on `C:\android_dev\mogs` is not
  writable by the agent's sandbox helper.
- Resolution: escalated to human. Standing instruction for this session: ask per command and
  run with `danger-full-access` until the ACL is repaired. Owner action pending.

## 2026-12-03 T-01 — CI run failed with "Process completed with exit code 126"

- Symptom: first GitHub Actions run (`0ba2edb`) failed at step "Build and test"; job annotation:
  `Process completed with exit code 126`. Locally `.\gradlew.bat build test` was green.
- Hypothesis: 126 is "command found but not executable". The repository was created on Windows,
  where `gradlew` has no POSIX execute bit, so `./gradlew` cannot run on the Linux runner.
  (`.gitattributes` sets `gradlew text eol=lf`, so line endings were not the problem, and the
  wrapper-validation step had already passed.)
- Experiment: `git ls-files -s gradlew` printed mode `100644`; after
  `git update-index --chmod=+x gradlew` it prints `100755`.
- Result: mode fixed locally; also bumped `actions/checkout` and `actions/setup-java` to v5 (the
  job annotation flagged v4 as deprecated). Verification is the next CI run — recorded in
  `docs/PROGRESS.md` once it reports green.

## 2026-12-03 T-02b — LTO silently absent from the OpenCV build

- Symptom: the spec requires an LTO build, and `-DCMAKE_INTERPROCEDURAL_OPTIMIZATION=ON` was
  accepted by configure with only a policy warning, yet `build.ninja` contained **0** `-flto`
  flags.
- Hypothesis: `CMP0069` ("INTERPROCEDURAL_OPTIMIZATION is enforced when enabled") is OLD because
  OpenCV's `cmake_minimum_required(VERSION 3.5.1)` predates policy 3.9. Under OLD behaviour CMake
  does not add the IPO flags for a project at that policy level.
- Experiment: replaced the IPO variable with explicit `-flto` in `CMAKE_C_FLAGS_RELEASE` /
  `CMAKE_CXX_FLAGS_RELEASE` and re-configured.
- Result: `build.ninja` now contains 469 `-flto` occurrences, and the app link passes `-flto` so
  the bitcode archives are LTO-linked. No IPO policy variable is set any more.
- Resolution: fixed (explicit flags, independent of policy state).

## 2026-12-03 T-02b — native link failed: `undefined symbol: __android_log_print`

- Symptom: `libmogs_imaging.so`, `mogs_mat_leak_test_asan` and `mogs_mat_leak_test_hwasan` all
  failed to link for both ABIs once OpenCV was on the link line; `ld.lld` reported
  `undefined symbol: __android_log_print`, referenced from `cv::error(cv::Exception const&)` and
  `cv::utils::logging::internal::writeLogMessage`.
- Hypothesis: OpenCV's core routes logging/CV_Error through Android's liblog, and the NDK
  toolchain does not add `-llog` implicitly.
- Experiment: added `log` to the link libraries in `mogs_use_opencv()`.
- Result: green link for both ABIs and all three targets.
- Resolution: fixed (missing NDK system library, not a workaround).

## 2026-12-03 T-02b — ASan leak test failed: "live allocation count drifted during moves"

- Symptom: after replacing the stand-in buffer with a real `cv::Mat`, `mogs_mat_leak_test_asan`
  printed `FAIL: live allocation count drifted during moves` on the emulator.
- Hypothesis: the new move-assignment treated "target had data and source had data" as a net
  no-op. That is wrong: the source always ends up empty, so the number of data-owning holders
  drops by one whenever the target already owned data. The T-02a test was correct; the new
  implementation was not.
- Experiment: changed the move-assignment to decrement when `!mat_.empty()` before taking the
  source's matrix, matching the counter's definition (holders owning data), then rebuilt and
  re-ran under ASan.
- Result: `mogs_mat_leak_test: PASS`, exit code 0, with `libclang_rt.asan-x86_64-android.so` in
  `DT_NEEDED` (so the run really is instrumented).
- Resolution: fixed in the implementation, not by changing the test.


## 2026-12-03 T-04 — evaluation inversion stalled on the clamped page edge (4.6 px residual)

- Symptom: the first full T-04 evaluation reported `clean_max_invert_residual_px = 4.59` and
  `jittered_max_invert_residual_px = 5.23` in the heavy tier. Only 2 of 350 sampled text-line
  points in one sample (`0148_heavy`) were affected; the points sat ~4 px inside the page polygon
  but the solver returned `u = 1.0` with a 4.6 px residual.
- Hypothesis: the Newton Jacobian used a forward difference `eval(u + 1e-6, v)`. The edge curves
  clamp their parameter to [0,1], so at exactly `u = 1` the perturbed evaluation returns the same
  point, making the u-derivative zero and the 2x2 system singular. The clamp inside the iteration
  then stranded the point on the boundary.
- Experiment: switched the Jacobian to central differences, with one-sided differences at
  `u/v = 0/1` (spans of `h` instead of `2h`), and added `test_invert_points_just_inside_the_boundary`.
- Result: maximum inversion residual over all 200 samples dropped to **9.1e-13 px**; the tier
  means moved by at most 0.002 px (heavy 0.557 -> 0.558, overall 0.246 -> 0.247), so the earlier
  numbers were not materially wrong, only the worst-case point was.
- Resolution: fixed in the reference implementation; the native port only evaluates the forward
  map, so it needed no change.

## 2026-12-04 T-04b - strict side-endpoint validation rejected every jittered contour

- Symptom: after replacing the silent `left`/`right` endpoint overwrite with the 1e-3 tolerance,
  the first 3-sample evaluation failed on every jittered map with e.g.
  `left: first endpoint is 0.00236 from its corner (tolerance 0.001)`.
- Hypothesis: `jitter_contour` drew independent noise for all four edges and relied on `Contour`
  silently overwriting the side endpoints with the top/bottom corner values. The new validation
  sees the pre-snap values, which are ~sqrt(2)*1.5/800 = 0.00265 normalized from the corner.
- Experiment: drew the same noise (same RNG sequence) but assigned the already-jittered
  top/bottom corner value to the touching side endpoints before constructing `Contour`, matching
  the ADR section 8 "corners are one physical point" rule.
- Result: clean and jittered evaluation runs with 0 failures; the straightness table reproduces
  the T-04 numbers exactly and the five committed fixtures still reproduce, so the effective
  jitter was not changed. Resolution: fixed at the caller, not by weakening the validation.

## 2026-12-04 T-04b - bench timing ~2.5x the T-04 record on the same emulator

- Symptom: `mogs_dewarp_bench full` measured 1029-1091 ms/page (preview 236-271 ms) versus the
  T-04 record 420.9 ms (preview 105.9 ms), with identical memory (49.09 MiB declared, ~50 MiB RSS
  delta, heap end 0.01 MiB).
- Hypothesis (untested): host/emulator state (the A4@200 mesh tests had just run for ~54 s and the
  full evaluation used 6 host workers) rather than the strip-map helper refactor, whose arithmetic
  is identical and whose per-strip column-cache recomputation is O(W) per strip.
- Experiment: repeated the full bench 3x on an otherwise idle emulator; results were stable at
  ~1.03-1.09 s. No before/after A/B build was run.
- Result: **unresolved**; recorded as an open issue. No performance claim is made for a physical
  device, and no code was changed to chase the number.
- Attempt 2 (2026-12-04, same session): re-ran the **same, unmodified 40x56 binary** (the
  00:40 build) three times on an idle emulator, after the Python evaluation and Gradle builds had
  finished: full **210.70 / 332.16 / 336.99 ms** (min/median/max), preview **54.41 / 93.40 /
  98.16 ms**; declared buffers 49.09 MiB, RSS delta 50.08-50.45 MiB, heap end 0.01 MiB. All three
  values are **faster than the T-04 record** (full 420.9 ms), and 3-5x faster than the 1029-1091 ms
  recorded in attempt 1, with no code change. Under two deliberately started emulator CPU hogs the
  same binary measured full 291.78 ms, still inside the range, so plain CPU contention does not
  explain 1 s. The emulator (2 GB RAM, `Medium_Phone_API_36.1`) reports ~1.09 GB of swap in use at
  ~136 MB free; host/emulator performance state is the only consistent explanation. The only code
  difference in the timed path (hoisting two 1,654-entry column caches out of the strip loop)
  costs at most ~16.5k divisions per page, i.e. well under 0.5 ms of a 300 ms page.
- Resolution: not a code regression. The T-04b 1029-1091 ms entry is an unreproducible
  environment outlier; the T-04 and T-04b numbers must not be compared across emulator sessions.
  No code was changed to chase it, and no device performance claim is made.

## 2026-12-09 T-05 — CI fails at detekt with "Analysis failed with 124 issues"

- Symptom: the GitHub Actions `build and test` job fails at the detekt task with
  `> Analysis failed with 124 issues.` Locally the T-05 slice gates were `assembleDebug`, `lint`
  and `test` (AGENT_RULES 4.1 at the time), none of which runs detekt; detekt only runs inside
  `check`/`build`, which is what CI runs, so the slice was reported green while CI was red.
  Reproduced on `slice/T-05-camera-capture` at `0caf40a` with `.\gradlew.bat detekt`
  (`JAVA_HOME` set to the Android Studio JBR), full output saved to `detekt_before.txt` and the
  XML report parsed per file/rule. All 124 issues are in `:feature:camera`; every other module
  (including the 10 with no sources) is clean. No issue is in a test source set (the default
  detekt config excludes `**/test/**` and `**/androidTest/**`).
- The CI build job's Gradle command is exactly `./gradlew build test --no-daemon --stacktrace`
  (`.github/workflows/ci.yml`, "Build and test"); `build` runs `check`, hence detekt, lint and the
  unit tests. The same job also runs the two Python steps (`tools/build_opencv.py --check`,
  `tools/check_16kb_alignment.py`), which do not use Gradle.
- Counts by rule (before):

  | rule | count |
  |---|---:|
  | `MagicNumber` | **100** |
  | `SwallowedException` | **10** |
  | `ReturnCount` | **5** |
  | `CyclomaticComplexMethod` | **3** |
  | `LongMethod` | **3** |
  | `TooManyFunctions` | **2** |
  | `MaxLineLength` | **1** |
  | **total** | **124** |

- Counts by file (before; numbers are findings, and the rule mix is in brackets):

  | file | findings |
  |---|---:|
  | `exif/ExifOrientation.kt` | **47** (37 MagicNumber, 5 SwallowedException, 2 ReturnCount, 2 CyclomaticComplexMethod, 1 MaxLineLength) |
  | `coords/Mat3.kt` | **30** (30 MagicNumber) |
  | `exif/JpegDimensions.kt` | **19** (12 MagicNumber, 5 SwallowedException, 1 CyclomaticComplexMethod, 1 ReturnCount) |
  | `coords/FrameSpec.kt` | **8** (8 MagicNumber) |
  | `ui/CameraScreen.kt` | **7** (5 MagicNumber, 2 LongMethod) |
  | `coords/CoordinateMapper.kt` | **7** (6 MagicNumber, 1 TooManyFunctions) |
  | `camera/CameraSession.kt` | **2** (1 LongMethod, 1 TooManyFunctions) |
  | `ui/CameraDebugOverlay.kt` | **1** (1 MagicNumber) |
  | `capture/PageThumbnails.kt` | **1** (1 ReturnCount) |
  | `capture/YPlaneAnalyzer.kt` | **1** (1 MagicNumber) |
  | `camera/ResolutionReport.kt` | **1** (1 ReturnCount) |

- Hypotheses for the cause (all confirmed by reading each site, see the resolution below):
  1. `MagicNumber` is dominated by *format* constants: JPEG/EXIF marker bytes and IFD/TIFF
     offsets (`0xFF`, `0xD8`, `0x0112`, `12`, `42`, `0x49`/`0x4D`), the four supported clockwise
     rotations (`90`/`180`/`270`), row-major 3x3 matrix indices (`3`..`8`), ARGB literals, and a
     byte mask. They are unexplained literals, not noise: the parsers spell the container layout
     inline.
  2. `SwallowedException` is the parsers' "malformed input is not an error" contract implemented
     as `catch (IOException) { return NORMAL/null }` with the exception object unused.
  3. `ReturnCount`/`CyclomaticComplexMethod` are the same parsers written as long guard chains
     with many early `return null` exits.
  4. `LongMethod`/`TooManyFunctions` are `CameraSession.bindUseCases` (81 lines, 17 functions in
     the class) and `CameraScreen`/`CameraContent` (89/68 lines), whose layout and CameraX
     construction are inline.
- Experiment: fix each finding at its cause in code only — no `@Suppress`, no baseline, no
  `tools:ignore`, no edit to `config/detekt/detekt.yml` — then re-run `detekt`, the CI Gradle
  command, `lint test`, and the instrumented suites for `:feature:camera` and `:core:imaging`.
- Result: see "Resolution" below.
