# ADR 003 — Trimmed static OpenCV 4.14.0 for Android

- Date: 2026-12-03
- Slice: T-02b
- Status: Accepted (approved for development on 2026-12-03; one release-gate condition, see
  "Deviation: release ABI coverage")

## Context

Spec 2.1 picks "OpenCV via NDK, custom-built with only core, imgproc, imgcodecs; static, `-Os`,
LTO", because the stock Android SDK/AAR is tens of MB per ABI while a trimmed build should land
around 4-6 MB per ABI. T-02a shipped the native scaffold with a stand-in `Mat` holder and no
OpenCV. T-02b has to get the real library in without committing binaries and without turning the
build into something only one machine can reproduce.

Constraints inherited from ADR 002: NDK 30.0.16248370, CMake 4.1.2, C++17, `c++_shared`, dev ABIs
`arm64-v8a` + `x86_64`, 16 KB-aligned `.so` files, sanitizer test targets, and a short CMake
staging path on Windows (`C:/b/mogs`) because the repo path is 50 characters long and contains a
space.

## Decision

### Pinned source

| Item | Value |
|---|---|
| Version | **4.14.0** (latest stable 4.x release; 5.x exists but the spec pins 4.x) |
| Tag commit | `0654a42e19215ef25b1d367d822f3c630447e7c7` (from `GET /repos/opencv/opencv/tags`) |
| Archive | `https://github.com/opencv/opencv/archive/refs/tags/4.14.0.zip` |
| Archive bytes | 101,246,139 (96.6 MB) |
| SHA-256 | `831375584ff7a680cbb4efbb242cf949d14a37a3c37cb029c503672fe035abb6` |

**Why the digest is pinned by us rather than by OpenCV.** OpenCV's GitHub releases publish
binaries (Android SDK, docs, iOS framework, Windows installers) with GitHub-provided digests, but
they do **not** publish a checksum or signature for the auto-generated source archive, and the
`/tags` and `/releases` API responses carry no digest for it either. The archive is therefore
trusted on first download and **pinned from then on**: `OPENCV_ARCHIVE_SHA256` in
`tools/build_opencv.py` is compared on every run, so any later substitution, corruption, or change
to the archive fails before a single file is compiled. The tag commit SHA above is the published
identity anchor for the content the archive is supposed to contain.

`--record-checksum` exists only to bootstrap that pin and prints the digest without verifying it;
it is not used by CI.

### Build configuration

`tools/build_opencv.py` is the single source of truth (cross-platform, Python 3.10+, no shell
assumptions). It downloads and verifies, extracts, configures, builds, installs, and normalises
the output:

* Toolchain: the SDK's NDK `android.toolchain.cmake`, `ANDROID_ABI=<abi>`,
  `ANDROID_PLATFORM=android-26`, `ANDROID_STL=c++_shared`, generator Ninja.
* `CMAKE_BUILD_TYPE=Release`, `BUILD_SHARED_LIBS=OFF` (static), `BUILD_LIST=core,imgproc,imgcodecs`.
* Optimisation: `-Os -g0 -DNDEBUG -ffunction-sections -fdata-sections -fvisibility=hidden` plus
  **`-flto`**.
* Everything not needed is off: tests, perf tests, examples, docs, apps, Java/Python/JS bindings,
  Android projects/examples, IPP, OpenCL, ITT, ADE, Quirc, FFmpeg, GStreamer, OpenEXR, TIFF, WebP,
  Jasper, precompiled headers, debug info. JPEG and PNG stay on because `imgcodecs` needs them
  for the scanner's own format; both are the bundled third-party copies.
* Output: `third_party/opencv-android/4.14.0/<abi>/{include,lib,opencv-build.json}`.

**LTO is passed explicitly, not through `CMAKE_INTERPROCEDURAL_OPTIMIZATION`.** OpenCV's
`cmake_minimum_required(VERSION 3.5.1)` leaves `CMP0069` at its OLD setting, and under OLD
behaviour CMake added **no** `-flto` flags at all — verified by inspecting `build.ninja` (0 `-flto`
occurrences). After switching to explicit flags, the same file contains 469 `-flto` occurrences.
Left as-is, the spec's "LTO" requirement would have been silently unmet while the build reported
success.

**CMake 4.x policy errors did not occur.** Configure succeeds on CMake 4.1.2 with only deprecation
warnings (`Compatibility with CMake < 3.10 will be removed ...`) and `CMP0177`/`CMP0069` policy
warnings. `-DCMAKE_POLICY_VERSION_MINIMUM=3.5` is therefore **not** required, but the script
exposes it as `--policy-minimum` (recorded in `opencv-build.json` when used) so the documented
workaround stays one flag away if a future OpenCV or CMake bump reintroduces the error.

### Artifacts are never committed

`third_party/opencv-android/` is git-ignored. Binaries, headers, the downloaded archive, and the
per-ABI `opencv-build.json` metadata are all outputs of the script. CI restores them with
`actions/cache`, keyed on the pinned OpenCV version plus `hashFiles('tools/build_opencv.py')`, and
runs the build **only on a cache miss**; the CI build stages its CMake tree in `$RUNNER_TEMP` so
the multi-GB intermediate tree is not cached.

Locally, the Windows build stages in `C:/b/mogs/opencv-build/4.14.0`, consistent with ADR 002's
short-path decision.

### Integration

* `core/imaging/src/main/cpp/CMakeLists.txt` imports the static archives from
  `third_party/opencv-android/<version>/<abi>/lib`, adds `<abi>/include` to the include path, and
  links them into `libmogs_imaging.so` with `--start-group`/`--end-group` (static link order) and
  `-flto` (the OpenCV archives are LLVM bitcode). Every ABI in the build must have a matching
  OpenCV directory; a missing one is a `FATAL_ERROR` naming the script to run.
* `MatHolder` now owns a real `cv::Mat` (allocated as `CV_8UC<channels>`), keeps the same RAII
  and move semantics, and keeps `liveAllocations()` as the counter the leak test asserts on.
* `NativeImaging.nativeOpenCvVersion()` returns `cv::getVersionString()` — the linked library's
  own string, not the `CV_VERSION` header macro — so the instrumented test fails if the packaged
  `.so` is stale or built against a different OpenCV.

## Deviation: release ABI coverage

ADR 002 says release builds all four ABIs (`armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`). This
slice builds OpenCV for `arm64-v8a` and `x86_64` only, as instructed, and a 32-bit ABI cannot link
a library that does not exist for it. `:core:imaging`'s **release** `abiFilters` are therefore
temporarily limited to the two ABIs OpenCV covers; a four-ABI release would fail at link.

This is a deliberate, visible narrowing — not a silent one — and it is the only way T-02b can
produce a release APK at all. Options when the deviation is reviewed:

1. Accept it until the OpenCV matrix grows (cheapest; release APK covers 64-bit devices only).
2. Build OpenCV for all four ABIs now (roughly doubles build time and cache size; requires the
   32-bit 16 KB alignment question in ADR 002 to be settled first).
3. Keep four ABIs in release but ship a stub for 32-bit (rejected: that is a fake result).

**Approved for development on 2026-12-03**, with one condition: before public release, 32-bit
`armeabi-v7a` support must be decided (the target market includes low-end devices); if it is kept,
OpenCV gets built for `armeabi-v7a` and the ABI is re-enabled in release `abiFilters`. The gate is
tracked in `docs/PROGRESS.md` ("Release gates") and `docs/HUMAN_QUEUE.md` ("Release gates").

## Consequences

* `assembleDebug` and `assembleRelease` both require a populated `third_party/opencv-android/`;
  the failure message tells you to run `tools/build_opencv.py`.
* A fresh checkout spends tens of minutes on the first OpenCV build (two ABIs). CI avoids this
  with the cache, so a cache hit is the normal path.
* The shipped `libmogs_imaging.so` now contains OpenCV code, so the 16 KB alignment check and the
  ASan run cover OpenCV's code paths too, which is the point of doing the check after this slice.
* `imgproc` and `imgcodecs` are built and on the link line, but this slice's only native call
  sites are `cv::Mat` (core) and `cv::getVersionString()` (core). Their first real uses arrive
  with dewarp (T-04) and filter/encode work (T-11), so a defect inside those two archives would
  not be caught by this slice's tests.
* Per-ABI sizes are recorded in `docs/PROGRESS.md` (T-02b entry) and in each ABI's
  `opencv-build.json`.
