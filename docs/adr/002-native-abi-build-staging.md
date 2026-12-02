# ADR 002 — Native ABI policy, short CMake staging, and sanitizer targets

- Date: 2026-12-03
- Slice: T-02a
- Status: accepted

## Context

T-02a introduces the first native code in `:core:imaging` (CMake + NDK, a JNI smoke function, an
RAII `MatHolder`, and native sanitizer tests). Three constraints shape the build:

1. **Developer cycle time.** Building and packaging four ABIs for every debug install is wasted
   work: the attached emulator is `x86_64`, and modern physical test devices are `arm64-v8a`.
2. **Release coverage.** Release artifacts must still cover every ABI the app supports, because
   `minSdk` is 26 and the Play deliverable is an AAB with per-ABI splits.
3. **Windows path length.** The repo path is
   `C:\Users\MAV-LAPTOP\Downloads\ANDROID APP DEV\mogs` (50 characters, with a space). CMake/Ninja
   object paths add depth and can approach `MAX_PATH`; the NDK and CMake installations add their own
   long prefixes.

The spec (2.4, 7) also requires every shipped `.so` to be 16 KB page-aligned, and a native test
target that builds with ASan/HWASan, including a leak test for the RAII `Mat` holder.

## Decision

### ABIs

- **Debug/development builds** of `:core:imaging` build only `arm64-v8a` and `x86_64`.
- **Release builds** build all supported ABIs: `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`.
- The filter lives in the module's build types, not in a global property, so other modules can
  choose their own policy when they gain native code.

This keeps day-to-day `assembleDebug` to two ABIs while release keeps full device coverage. The
release AAB is expected to use ABI splits (T-01 already relies on that Play behavior); the config
itself does not enable APK splits yet.

### Short CMake staging on Windows

`externalNativeBuild.cmake.buildStagingDirectory` is set to `C:/b/mogs` on Windows only. On Linux
(CI) and macOS the default staging directory is kept, because the path-length problem does not
exist there. The path is outside the repo on purpose: build output and caches must not be committed
or cleaned by `git clean`, and a short root is what actually solves `MAX_PATH`.

### Toolchain

- NDK **30.0.16248370** (r30) and CMake **4.1.2**, both already installed in the SDK.
- C++17, `c++_shared`.
- `-Wl,-z,max-page-size=16384` is set on the shared library for every ABI, so the 16 KB requirement
  does not depend on the linker's default. A Python ELF check walks the packaged `.so` files and
  fails CI if any 64-bit `PT_LOAD` segment has `p_align < 16384`.
- The check requires only 4 KB from 32-bit ELF files. 16 KB-page Android devices are 64-bit-only,
  and NDK 30's own 32-bit `libc++_shared.so` is 4 KB-aligned; requiring 16 KB of a 32-bit runtime
  would fail a valid release. The app's own 32-bit libraries still receive the 16 KB link flag.

### Sanitizer targets

- `mogs_mat_leak_test_asan` is built for both development ABIs when
  `-PmogsSanitizerTests=true`.
- `mogs_mat_leak_test_hwasan` is built for `arm64-v8a` only, because HWASan is an arm64 feature.
- The targets are test executables, not shipped libraries; they are opt-in so normal builds stay
  fast. Running them still requires a device/emulator and the sanitizer runtime, which is a human
  step in `docs/HUMAN_QUEUE.md` until it is automated.

## Consequences

- `assembleDebug` produces two per-ABI `.so` files; `assembleRelease` produces four.
- Windows native builds write CMake/Ninja state to `C:/b/mogs`; that directory is disposable and is
  not tracked. CI's Linux builds keep the default staging directory.
- The 16 KB check is mandatory in CI and must also be run locally after native changes
  (`python tools/check_16kb_alignment.py --require-any app/build/intermediates/merged_native_libs`).
- T-02a contains **no OpenCV**. `MatHolder` owns a plain heap buffer as a stand-in; T-02b replaces
  it with a `cv::Mat` holder while keeping the same RAII/leak-test shape. No OpenCV dependency is
  added to `libs.versions.toml` in this slice.
