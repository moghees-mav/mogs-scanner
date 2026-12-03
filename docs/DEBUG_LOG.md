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

