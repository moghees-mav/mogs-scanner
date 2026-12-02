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

## Cleared

- **T-01** (commit `ea83dab`): remote created; CI green on `41f587e`; app launched on an emulator and
  verified by the human. Cleared 2026-12-03.
