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
- Result: 124 -> 0, all in code (see "Resolution").
- Resolution: fixed.

### Resolution (2026-12-09, same session)

Per-rule counts, before -> after (`.\gradlew.bat detekt`, all modules):

| rule | before | after |
|---|---:|---:|
| `MagicNumber` | 100 | **0** |
| `SwallowedException` | 10 | **0** |
| `ReturnCount` | 5 | **0** |
| `CyclomaticComplexMethod` | 3 | **0** |
| `LongMethod` | 3 | **0** |
| `TooManyFunctions` | 2 | **0** |
| `MaxLineLength` | 1 | **0** |
| **total** | **124** | **0** |

Cause, per rule (each one is a real defect in how the code was written, not a detekt quirk):

1. **`MagicNumber` (100).** The container and geometry formats were spelled inline: JPEG marker
   bytes, IFD/TIFF offsets and type ids, the four compass rotations, the row-major 3x3 element
   indices, the unsigned-byte mask, and ARGB literals. Fix: give each fact one name where it is
   used, and share the ones that appear in two files.
   - New `coords/RotationDegrees.kt`: `NONE`/`QUARTER_TURN`/`HALF_TURN`/`THREE_QUARTER_TURN`,
     `SUPPORTED` and `swapsDimensions()`; `FrameSpec` and `FrameNormalizer` use it instead of
     repeating `0`/`90`/`180`/`270`.
   - `coords/Mat3.kt`: `ROWS`/`COLUMNS`/`ELEMENT_COUNT`, `SINGULAR_EPSILON` and `M00`..`M22`, so
     the algebra reads as matrix algebra instead of array offsets.
   - New `exif/JpegSource.kt`: the shared byte-level constants (`JPEG_MARKER_PREFIX`,
     `JPEG_MARKER_BYTES`, `JPEG_SEGMENT_HEADER_BYTES`, `JPEG_SOI_BYTES`, `BITS_PER_BYTE`,
     `UNSIGNED_BYTE_MASK`) plus `u8`/`jpegSegmentLength`.
   - New `exif/ExifSegmentReader.kt`: `TIFF_OFFSET`, `TIFF_MAGIC`, `TIFF_LITTLE_ENDIAN`/
     `TIFF_BIG_ENDIAN`, `IFD_*`, `TIFF_TYPE_SHORT`, and the eight EXIF tag values (`EXIF_VALUE_*`
     in `ExifOrientation.kt`).
   - `exif/JpegDimensions.kt`: `MARKER_SOI`, `MARKER_SOS`, `MARKER_TEM`, `STANDALONE_MARKERS`,
     `SOF_PAYLOAD_BYTES`, the `SOF_*` field offsets, `NOT_A_SEGMENT`.
   - UI: the ARGB literals became named `const val`s (`FOCUS_DONE_ARGB`, `ERROR_TEXT_ARGB`,
     `MUTED_TEXT_ARGB`, `DEBUG_TEXT_ARGB`, `OVERLAY_ALPHA`); `YPlaneAnalyzer` names the byte mask.
2. **`SwallowedException` (10).** Every parser path used `catch (IOException) { return NORMAL/null }`
   and dropped the exception object. Fix: the bounded-read contract became total — a read that
   cannot happen returns `null` instead of throwing — and the one unavoidable catch (opening the
   file) now hands the exception to an `onFailure` callback instead of discarding it. `CameraSession`
   passes a callback that logs it, so an unreadable capture now leaves a warning in logcat instead of
   vanishing. No exception is silently dropped anywhere.
3. **`ReturnCount` (5) and `CyclomaticComplexMethod` (3).** The marker/IFD walkers were long guard
   chains (`readOrientation` 11 returns, `readExifSegment` 9, `JpegDimensions.read` 13) with
   complexity 15-21. Fix: rewritten as single-exit loops plus small predicates
   (`markerKind`, `app1Segment`, `tiffHeader`, `byteOrderOf`, `orientationEntry`, `markerStep`,
   `frameSize`/`sizeOfSofPayload`), keeping the same bounds checks and the same stop-at-SOS /
   stop-at-first-orientation-tag behaviour. The three small helpers (`uprightCropSize`,
   `PageThumbnails.decode`, `frameSize`) became single-expression/single-exit functions.
4. **`TooManyFunctions` (2).** `CameraSession` (17) and `CoordinateMapper` (19) had absorbed
   unrelated responsibilities. Fix: `camera/CameraUseCases.kt` (use-case and viewport construction),
   `camera/ResolutionReporter.kt` (the requested-versus-actual report), `coords/FrameNormalizer.kt`
   (per-frame crop/rotation/mirror maths) and `coords/CoordinateMapperConversions.kt` (the six
   one-line cross-space compositions). The public API of `CoordinateMapper` is unchanged at the call
   site, so no test was edited.
5. **`LongMethod` (3).** `CameraSession.bindUseCases` (81), `CameraScreen` (89) and `CameraContent`
   (68) were split into `rememberCameraPermission`, `rememberCameraSession`,
   `rememberDisplayRotation`, `FocusRing`, `CaptureControls` and the use-case factory above.
6. **`MaxLineLength` (1).** The `swapsDimensions` getter was wrapped.

Behaviour preservation: every refactor was mechanical (named constants, extracted functions, single
exits). The JVM suite is 56 tests — the same 55 `:feature:camera` tests plus the one `:app` test as
before this change — with no expectation or tolerance edited; the `:core:imaging` and
`:feature:camera` instrumented suites are 20/20 and 7/7 as before.

Verification after the fixes (CI's build job runs `./gradlew build test --no-daemon --stacktrace`,
which is what was run here as `.\gradlew.bat build test --no-daemon --stacktrace`):

| gate | result |
|---|---|
| `gradlew.bat detekt` (all modules) | **BUILD SUCCESSFUL**, 0 issues (was 124) |
| `gradlew.bat build test --no-daemon --stacktrace` (CI build job) | **BUILD SUCCESSFUL in 9m 1s** |
| `gradlew.bat lint test` | **BUILD SUCCESSFUL in 1m 46s**; app 0 errors / 6 pre-existing version warnings, `:feature:camera` "No issues found" |
| unit tests | 56/56 pass (55 `:feature:camera` + 1 `:app`), 0 failures |
| `python tools/build_opencv.py --check --abi arm64-v8a,x86_64` (CI step) | OK, 14 artifacts present |
| `python tools/check_16kb_alignment.py --require-any …` (CI step) | PASS, 32/32 libraries |
| `:core:imaging` instrumented (`emulator-5554`) | 20/20 pass |
| `:feature:camera` instrumented (`emulator-5554`) | 7/7 pass (incl. the real capture test, 31.5 s) |
| emulator | shut down after the run (`adb emu kill`), no devices attached |

No rule was loosened, suppressed or baselined, and `config/detekt/detekt.yml` is untouched. The one
judgement call — that `MagicNumber` over *format* constants is high volume and low value — is left
for the human as a config decision and is **not** taken here; the code fixes the findings instead.

## 2026-12-09 - T-06 process-death seed failed: the startup sweep raced the seeded files

Symptom: `ProcessDeathSeedTest` failed at `the repository must own the seeded files` even though
`addPage` had returned pages with ids `seed-0..2`. The three page rows were in the database, but the
capture files were not on disk.

Hypothesis: `PageStorageStartup` starts the orphan sweep on the application scope at process start.
The test process begins at the same moment as the app process, so the sweep could run between the
test's `File.writeBytes(...)` and its `addPage(...)` call. A file under `filesDir/pages/` with no row
is exactly what the sweep is specified to delete (ADR 008 section 6.3), so this was the sweep doing
its job, not a storage bug - but the lifecycle made the ordering unobservable and the seed
unreliable.

Experiment: reproduced deterministically by running `tools/process_death_check.py`; the failure
appeared in the seed phase with all three rows present and the directories gone. Reading the
sweep path confirmed `sweepOrphans()` has no grace period and no ordering relationship with
`addPage` other than "startup finished first".

Fix: `PageStorageStartup` now exposes `suspend fun awaitReady()` backed by a `CompletableDeferred`
that completes after `ensureDefaultProject()` + `sweepOrphans()` (including on failure). The seed and
verify phases await it before touching files/rows. The sweep semantics did not change (unknown files
are still removed, missing rows are still flagged, never deleted); the contract is now explicit for
any caller that writes a capture file before its row exists. This is the same ordering production
gets because the sweep runs from `Application.onCreate` before the camera screen can capture.

Second, smaller issue in the same run: the host script treated `adb shell pidof com.mogs.scanner`
exiting 1 as a command failure. Exit 1 there means "no matching process", which is exactly the
assertion after `force-stop`; the script now tolerates it and requires empty output instead.

Verification: `python tools/process_death_check.py --serial emulator-5554 ...` prints
`PASS: three pages and their contours survived a real process kill`; `:data` instrumented 21/21 and
`:feature:camera` 7/7 still pass. No test expectation was loosened.

## 2026-12-09 - Camera screen: the shutter disappears after the first capture (phone report)

Symptom (Xiaomi M2101K7BG, Android 12, portrait): after the first successful capture the shutter
button is gone. A thumbnail and four lines of debug text (stored size, resolved size, file path,
"page ... saved at revision 1") appear at the bottom instead. Rotating to landscape or restarting
the app brings the shutter back. The same screenshots show "Pages" drawn under the status bar, the
top debug box covering about a third to a half of the preview, and the shutter's "Capture" label
wrapping inside a small circle.

### Reproduction (emulator-5554, API 36, 1080x2400 at 420 dpi, gesture navigation)

`dumpsys window` insets: statusBars `[0,0][1080,63]`, navigationBars `[0,2337][1080,2400]`, so the
system-bar-safe area is x 0..1080, y 63..2337.

Before the capture (`adb exec-out uiautomator dump`, debug build, camera granted, portrait):

| node | bounds (px) | note |
|---|---|---|
| shutter (`android.widget.Button`, text "Capture") | `[440,2158][640,2358]` | 200x200 px = 76.2 dp; **bottom 2358 > 2337**, i.e. 21 px inside the gesture area |
| "Pages" | `[893,22][1059,148]` | **top 22 < 63**, i.e. 41 px inside the status bar |
| debug overlay box | `[37,37][1043,793]` | 756 px tall (31.5% of the screen), starts under the status bar |
| shutter label node | `[503,2205][577,2311]` | "Capture" already wraps ("Capt/ure") in a 76 dp circle |

After tapping the shutter at (540,2258) and waiting for the real CameraX capture:

| node | bounds (px) | note |
|---|---|---|
| shutter (`android.widget.Button`) | **`[0,0][0,0]`** | zero-sized: invisible and untappable, still `clickable=true`/`enabled=true` |
| capture status text (4 lines incl. the full path) | `[42,2043][1038,2358]` | 996 px wide, 315 px tall |
| thumbnail (`ImageView`, "Last captured page") | `[477,1875][603,2043]` | inside the status text's column |

Screenshots (git-ignored): `build/ui-check/emulator-before-capture.png`,
`build/ui-check/emulator-after-capture.png`.

### Hypothesis from the report, and the result

Hypothesis: the bottom column lays the thumbnail/status text and the shutter out together, and the
growing text pushes the shutter below the visible area.

**Partly wrong.** The shutter does not move below the screen; it stays at the bottom and is
*width-starved to 0x0* in place, which is why it "disappears" while the layout around it grows. The
rest of the report is confirmed: same row, text and shutter in one flow, and no window insets.

### Root causes

1. **The shutter shares a `Row` with variable-length text.** `CaptureControls` is
   `Row { thumbnail+debug text; Button(shutter); torch }` inside a bottom-aligned `Column`. The
   debug `Text` is an unweighted child measured first, with the Row's whole remaining width; the
   long file path makes it 996 px wide. The shutter is then measured with the ~0 px left, and
   `Modifier.size(76.dp)` cannot exceed its incoming max-width constraint, so it is laid out at 0x0
   (200x200 px before the capture). The same Row also grows from 200 px to 483 px tall, so the
   thumbnail/status block occupies y 1875..2358.
2. **No window insets.** Edge-to-edge is enabled in `MainActivity`, but the top row and the bottom
   controls are placed 8/16 dp from the physical screen edges, which puts them inside the 63 px
   status bar and the 63 px navigation bar (numbers above).
3. **The debug overlay is always expanded in debug builds.** `CameraDebugOverlay` renders every
   line with no maximum height, no scrolling and no toggle; with the 9 resolution/analysis lines it
   is 756 px tall and starts at y=37, overlapping the status bar.
4. **Text inside a 76 dp circle cannot fit.** The 12 sp "Capture" label wraps ("Capt/ure" on the
   emulator, "Ca/ptu" on the phone) because a text label is used where a graphic belongs.

### Fix (same commit as the regression tests)

The layout is rebuilt around independent, inset-aware slots: the shutter lives in its own fixed
bottom-centre container (a circular ring+dot graphic, no text, 80 dp target,
`contentDescription = "Capture photo"`), the thumbnail moves to a fixed 56 dp slot at the
bottom-start corner, the status/path lines move into a debug-only overlay that is collapsed by
default, toggled by a small button, capped in height and scrollable, and a single
`windowInsetsPadding(WindowInsets.safeDrawing)` container puts the top row below the status bar and
the bottom controls above the navigation bar in both orientations. The torch control states its
state in text and in `contentDescription`. Capture, storage and camera-session behaviour are
unchanged.

### Regression tests: red on the old layout, green after the fix

The new instrumented Compose class is `:feature:camera` `CameraControlsLayoutTest` (6 tests). The red
phase was run against the unmodified layout (test hooks only: the shutter's test tag and an
internal, preview-slot-taking `CameraContent`; no layout change) and every test failed for its own
reason, not for a test-infrastructure reason:

| test | red-phase failure |
|---|---|
| `shutterIsDisplayedEnabledAndInsideTheSafeAreaInitially` | safe area `(0,63)-(1080,2337)`, shutter `(420,2158)-(620,2358)` -> 21 px into the navigation bar |
| `shutterStaysInsideTheSafeAreaAfterACaptureWithLongStatusLines` | `The component with TestTag = 'camera_shutter' is not displayed!` (0x0) |
| `shutterStaysInsideTheSafeAreaAfterASecondCaptureInARow` | same "not displayed" |
| `shutterStaysInsideTheSafeAreaWithTheDebugOverlayExpanded` | no node with `TestTag = 'camera_debug_toggle'` (there is no toggle yet) |
| `shutterStaysInsideTheSafeAreaInLandscape` | safe area `(0,63)-(2400,1017)`, shutter `(1080,838)-(1280,1038)` -> 21 px into the navigation bar |
| `shutterIsACircularCaptureTargetWithADescription` | no node with `ContentDescription = 'Capture photo'` (old button's label was the text "Capture") |

The first attempt at the red phase aborted all six in `Espresso.onIdle` with
`NoSuchMethodException: android.hardware.input.InputManager.getInstance` - an environment failure
(Android 16 removed that hidden API, pinned Espresso 3.5.1), not the bug. It was fixed first, in its
own commit `chore: bump test-only espresso to 3.7.0` (ADR 007 amendment 7.1), before any red phase
was claimed.

### Verification after the fix

- Instrumented `CameraControlsLayoutTest` on `emulator-5554`: **6/6 pass** (initial, simulated capture
  with the long path, overlay expanded, second capture in a row, landscape, content description).
- Real app on `emulator-5554` (debug build, real CameraX capture), `uiautomator dump`:
  shutter `[435,2096][645,2305]` (210 x 209 px = 80 dp) before the capture, **the same bounds** after
  the first capture and after the second one; `2358 -> 2305`, i.e. from 21 px inside the navigation
  bar to 32 px above it. "Pages" `[893,22][1059,148] -> [64,111][166,164]`, i.e. 48 px below the
  status bar. With the debug overlay collapsed there is no status/path text on screen; expanded, the
  panel starts below the top row and is capped at 240 dp with scrolling.
- Screenshots (git-ignored): `build/ui-check/emulator-fixed-after-capture.png`,
  `build/ui-check/emulator-fixed-debug-expanded.png`.
- The full gate results for the slice (build/test/detekt/lint, OpenCV check, 16 KB alignment, and
  the `:feature:camera`, `:feature:pages`, `:data` and `:app` instrumented suites) are recorded in
  the T-06b entry of `docs/PROGRESS.md`.
