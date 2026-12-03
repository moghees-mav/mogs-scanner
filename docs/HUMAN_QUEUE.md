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
