# Human verification queue

Device-only or CI-only checks awaiting a human (AGENT_RULES 4.3, 10). Items are appended with
the slice and commit SHA, and cleared in a batch.

Format:

```
## <slice id> — <commit sha> — Status: OPEN | PASSED | FAILED
1. <exact step>
   Expected: <observable result>
```

---

## T-02a — commit 3f83c2f — Status: OPEN

1. **CI**: push `slice/T-02a-native-scaffold` and open the workflow run for it.
   Expected: `build and unit tests` is green, including the new `Install NDK and CMake` step, and
   `Check 16 KB alignment` prints `N/N libraries pass page-size alignment` with no `FAIL` lines
   (the debug and release outputs together contain roughly 20 `.so` files).
2. **HWASan (arm64 only)**: on an arm64 device/emulator, push the arm64
   `mogs_mat_leak_test_hwasan` from `core/imaging/build/intermediates/cxx/Debug/*/obj/arm64-v8a/`,
   plus `libc++_shared.so` and `libclang_rt.hwasan-aarch64-android.so`, to `/data/local/tmp/mogs-hwasan`;
   then run it with `LD_LIBRARY_PATH=.`.
   Expected: `mogs_mat_leak_test: PASS`, no HWASan report.
3. **16 KB runtime**: install and run the `:core:imaging` instrumented tests on a 16 KB page-size
   device or emulator (`getconf PAGE_SIZE` = `16384`).
   Expected: both `NativeImagingTest` cases pass and logcat has no `dlopen`/`UnsatisfiedLinkError`.

## T-02b — commit 60e41e8 — Status: OPEN

1. **Approval needed — release ABI coverage (blocking merge).** ADR 003 narrows `:core:imaging`'s
   **release** `abiFilters` from four ABIs (ADR 002) to `arm64-v8a` + `x86_64`, because the
   trimmed OpenCV build covers only those two and a 32-bit ABI cannot link a library that does not
   exist for it.
   Expected: you either accept it (release APK covers 64-bit devices) or direct the alternative
   (build OpenCV for all four ABIs first).
2. **CI**: push `slice/T-02b-opencv` and open the workflow run for it.
   Expected on the **first** run: `Build static OpenCV (cache miss only)` executes and succeeds
   (~tens of minutes), `Verify static OpenCV artifacts` prints
   `OK: 14 artifacts present for arm64-v8a, x86_64`, and `Build and test` plus `Check 16 KB
   alignment` are green.
3. **CI cache hit**: re-run the workflow (or push a follow-up commit).
   Expected: `Build static OpenCV (cache miss only)` is **skipped** and the cache restores
   `third_party/opencv-android`, so the run is fast.
4. **Carried over from T-02a, still open**: HWASan (arm64) run, and the 16 KB *runtime* check on a
   16 KB page-size device. T-02b does not change those; they are unchanged items 2 and 3 above.

## T-03 — commit 685c542 — Status: OPEN

1. **CI**: push `slice/T-03-synthetic-generator` and open the workflow run for it.
   Expected: the new `synthetic generator and metrics harness` job is green; `Generator unit tests`
   reports 6 OK, `Generate dataset and verify content hash` prints
   `hash check: OK (dataset matches tools/synthgen/expected_hash.json)` with
   `dataset sha256: b8a43a12f4872442bda5b9f83163f95b4d28baf1c830fd0882318d080c97a479`, and
   `Print 4-corner baseline metrics` prints the mild/moderate/heavy table (heavy straightness
   ~8.0 px). If the hash differs, the job fails: that is the cross-platform font-rendering risk
   recorded in ADR 004, not a silent pass.

## Release gates — Status: OPEN

1. **32-bit `armeabi-v7a` support (T-02b).** Before public release, decide on 32-bit
   `armeabi-v7a` support (target market includes low-end devices). If kept, build OpenCV for
   `armeabi-v7a` and re-enable it in release `abiFilters`.

## Cleared

- **T-01** (commit `ea83dab`): remote created; CI green on `41f587e`; app launched on an emulator and
  verified by the human. Cleared 2026-12-03.

## T-04 — commit d0e48ae — Status: OPEN

1. **CI**: push `slice/T-04-dewarp-math` and open the `synthetic generator and metrics harness` job.
   Expected: `Dewarp reference unit tests` reports 26 tests OK; `Generate dataset and verify
   platform-independent hash` still passes; `Evaluate dewarp against the homography baseline`
   prints mild 0.029 / moderate 0.150 / heavy 0.557 in the `dewarp clean` column (clean
   homography 0.342 / 1.972 / 8.044) and exits 0. A printed `error:` line or a non-zero exit is a
   failure: stop and send the log.
2. **Second opinion before merge (AGENT_RULES 11, dewarp math is high-risk)**: review
   `docs/adr/005-dewarp-math.md` and the parity method. Focus on: arc-length reparameterization
   applied to all four boundaries, the Coons/ruled-only identity, the `round(length)+1` output
   sizing, and whether the five fixtures are a credible oracle. No code change is requested; a
   "looks right" or a concrete objection both count.
3. **Visual sanity check (local, no device)**: open
   `tools/synthgen/out/dewarp_ref/0000_mild_dewarp.png`, `0066_moderate_dewarp.png` and
   `0133_heavy_dewarp.png` (generated from the T-03 set; regenerate with
   `python tools/dewarp_ref/evaluate_dewarp.py --data tools/synthgen/out/dataset --render 1`).
   Expected: text lines visibly horizontal, no fold/tear along the gutter, no black or smeared
   band at the page edge. The heavy sample keeps a small residual bow by design (0.56 px metric).
4. **Carried from T-02a/T-02b (unchanged by T-04)**: HWASan run on arm64, and the 16 KB runtime
   check (`getconf PAGE_SIZE` = 16384) on a 16 KB-page device.

## T-04b — commit b9e906f (hardening) + 4133b24 (B1 mesh) — Status: OPEN

1. **CI**: push the branch and open the `synthetic generator and metrics harness` job.
   Expected: `Dewarp reference unit tests` reports **36 tests OK**; the B1 step prints
   `coarse mesh: 80x112 nodes` and `rows: 30  failing (p99.9 >= 0.25): 0`, with worst p99.9
   ~0.1359 px; the A1 evaluation still exits 0. A non-zero exit or a `FAIL` row is a failure.
2. **Section 11 second opinion (dewarp math)**: review ADR 005 including the 2026-12-04 amendment
   and the B1 decision. Focus on the arc-length/Coons conventions, the 80x112 mesh choice, the
   A1 fidelity numbers (heavy is worse than the homography), and whether the regenerated fixtures
   remain a credible oracle. No code change requested.
3. **Device timing**: run `mogs_dewarp_bench full` on a physical device or a freshly booted
   emulator. Expected: it completes and prints `PASS`; do **not** compare against the historical
   T-04/T-04b emulator numbers (the delta was an environment outlier, see `docs/DEBUG_LOG.md`).
   The spec 3.3 targets (30-60 ms preview, ~0.6-1 s full) still need real hardware.
4. **Closed in-slice**: the B1 mesh decision (80x112) was approved, implemented, and re-measured;
   no human decision remains for it.

## Cleared

- **T-04b B1 mesh decision**: approved 2026-12-04 (80x112, 2x per axis), implemented and verified
  by the agent; worst p99.9 0.1359 px against the 0.25 px target. Cleared 2026-12-04.

---

# Review follow-ups for the next C++ slice — Status: OPEN

Recorded from the ADR 005 / `dewarp.cpp` review (docs only; no code changed in T-04c). These are
**not** cleared by T-04c and must be picked up by the next slice that touches `:core:imaging`:

1. **`mogs::jni::throwJava` must return early if `env->ExceptionCheck()` is true**, so a pending
   Java exception is never clobbered (CheckJNI would abort the process).
2. **`computeOutputSize` must validate `measured_width`/`measured_height` as doubles against the
   output-side limit BEFORE `pythonRound`/`static_cast<int>`** — the cast is undefined behaviour for
   out-of-range values.
3. **Add a maximum point count per edge (suggest 64)** in validation, in Python and C++, with tests.
4. **Move test/diagnostic-only JNI entry points** (`nativeMeshInterpolationError`, and review
   `nativeSampleMap`/`nativeSampleBoundary`) **behind a debug-only build flag or source set**, per
   the rule that test code does not ship in `src/main`.
5. **Cache the coarse mesh inside `Map` so it is built once** — the constructor's fold check and
   `dewarpStrips` both build it.
6. **Review the Kotlin `DewarpSession` for thread-safe close**: guard the handle with an atomic/lock
   so no native call can use a freed handle.
7. **Improve the fold-over error message** to mention possibly mirrored or swapped top/bottom edges,
   since a negative area can also mean mirrored input.
