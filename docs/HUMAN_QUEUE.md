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

# Review follow-ups for the next C++ slice — Status: 1-3 CLOSED in T-07a, 4-7 OPEN

Recorded from the ADR 005 / `dewarp.cpp` review (docs only; no code changed in T-04c). Items 1-3
were implemented with tests in T-07a (`12e7b66`, `aecbcc6`); items 4-7 must be picked up by the next
slice that touches `:core:imaging`:

1. ~~**`mogs::jni::throwJava` must return early if `env->ExceptionCheck()` is true**~~ — **CLOSED
   T-07a**: early return added; debug-only JNI probe + `NormalizeEngineTest` proves the original
   pending exception survives.
2. ~~**`computeOutputSize` must validate `measured_width`/`measured_height` as doubles against the
   output-side limit BEFORE `pythonRound`/`static_cast<int>`**~~ — **CLOSED T-07a**: finite and
   <= `kMaxOutputSide - 1` checks before any integer conversion in C++, same guard in Python, with
   tests (including NaN/Inf and >20000).
3. ~~**Add a maximum point count per edge (suggest 64)**~~ — **CLOSED T-07a**: 64 maximum in Python,
   C++ and the JSON codec, plus the editor; tests accept 64 and reject 65.
4. **Move test/diagnostic-only JNI entry points** (`nativeMeshInterpolationError`, and review
   `nativeSampleMap`/`nativeSampleBoundary`) **behind a debug-only build flag or source set**, per
   the rule that test code does not ship in `src/main`.
5. **Cache the coarse mesh inside `Map` so it is built once** — the constructor's fold check and
   `dewarpStrips` both build it.
6. **Review the Kotlin `DewarpSession` for thread-safe close**: guard the handle with an atomic/lock
   so no native call can use a freed handle.
7. **Improve the fold-over error message** to mention possibly mirrored or swapped top/bottom edges,
   since a negative area can also mean mirrored input.
## T-05 — commits 421e7f1 (feature) + 5af0965 (instrumented) + 87ca2bd (portrait framing) — Status: OPEN

Automatable AC are green (55 feature:camera JVM tests, 7/7 instrumented on the emulator, lint clean,
16 KB alignment 24/24) and the portrait framing is measured on the phone in both display rotations.
The items below are the camera behaviour that can only be judged on real hardware with a real page.
**Do not clear them from logcat alone.**

1. **Permission rationale, first launch.** Fresh install, launch the app.
   Expected: a full-screen explanation ("Camera access is needed to scan pages") with one
   "Allow camera access" button; tapping it shows the system dialog; allowing it shows the live
   preview with no restart.
2. **Denied state.** Uninstall/reinstall, launch, tap "Allow camera access", then **Deny** in the
   system dialog. Then launch again and deny a second time (so Android stops prompting).
   Expected: after the denial the screen explains the app needs the camera and, once prompts are
   suppressed, shows "Camera access is off. Enable it in Settings > Apps > MOGS > Permissions >
   Camera" plus an "Open app settings" button that opens the MOGS app settings page. Granting the
   camera there and returning to the app shows the preview without reinstalling (the screen
   re-checks on resume).
3. **Preview orientation, portrait and landscape.** Hold the phone upright; then rotate to
   landscape; then back.
   Expected: the preview stays upright (no 90 degrees rotation, no upside-down image) in both
   orientations and keeps streaming after each rotation. The debug text starts with
   `viewport 3:4 at display rotation 0 (portrait frame)` when upright and
   `viewport 4:3 at display rotation 90 (landscape frame)` when sideways. There may be a brief
   rebuild flash: the session rebinds because the `ViewPort` aspect and rotation are fixed at bind
   time (ADR 007 amendment 6).
4. **Photograph a real book page held upright (new).** With the phone upright (portrait), photograph
   a real book page held upright so it fills the frame, then confirm the thumbnail is upright and
   fills the frame sensibly.
   Expected: the preview is portrait-shaped and the page appears upright with no stretching; the
   debug text shows `viewport 3:4 at display rotation 0 (portrait frame)` and `matches` for
   Preview, ImageAnalysis and ImageCapture; after the shutter the thumbnail is **upright** and its
   frame is portrait-shaped (taller than wide), and it **fills the frame sensibly** (the page edges
   are inside the thumbnail, not letterboxed into a sliver or stretched).
5. **Sideways holding, real page (new).** Turn the phone to landscape, hold it with the page still
   upright in front of you (both landscape directions), and photograph the page once.
   Expected: the preview and the thumbnail follow the rotation; the page still appears upright (not
   rotated, not upside down) and nothing looks stretched; the debug text shows
   `viewport 4:3 at display rotation 90 (landscape frame)` and `matches` for all three use cases.
   Rotating back to portrait returns the 3:4 viewport. If the page appears sideways, or a crop looks
   stretched in one orientation only, record the debug text and stop.
6. **Stored capture for the new portrait framing (the one number still unmeasured).** With the
   phone upright, take one capture and read the debug text under the thumbnail.
   Expected: `capture stored 3264x2448, EXIF 6 -> 2448x3264 upright portrait` (the whole 4:3 sensor
   frame; the 12 MP cap and the requested 4:3 buffer are unchanged). Before this change the stored
   result was `1836x2448 -> 2448x1836`, i.e. 56.25% of the buffer. Then confirm on the host:
   `adb shell run-as com.mogs.scanner ls files/pages` lists one UUID directory containing
   `original.jpg`, and `adb shell run-as com.mogs.scanner du -h files/pages/<uuid>/original.jpg` is a
   plausible size (~2-3 MB for 8 MP).
7. **Tap-to-focus.** Tap the preview twice: once on high-contrast text, once on a blank wall.
   Expected: a white ring appears at the tap point, then turns green when the camera reports focus
   success and red when it fails; exposure visibly settles. Tapping again while focus is running
   moves the ring.
8. **Torch.** Tap "Torch on", then "Torch off".
   Expected: the LED lights and goes out, the button label follows the actual state (it is driven by
   `CameraInfo.getTorchState()`, not by the tap), and the preview exposure adapts. On a device with
   no flash the button is absent.
9. **Background and return.** With the preview live, press Home for ~10 s, then reopen the app;
   then open recents and swipe the app away.
   Expected: the camera is released when the app leaves the foreground (the indicator turns off),
   reopens working, and swiping away does not leave a stuck camera or a crash in
   `adb logcat -s AndroidRuntime:E`.
10. **Process death.** With the preview live, enable Developer options > "Don't keep activities",
    press Home, reopen.
    Expected: no crash; the preview rebinds (the state intentionally does not persist a capture in
    progress, and the last thumbnail is not restored).
11. **OEM coverage (spec 7, still open).** Repeat items 3, 4, 5, 7 and 9 on at least one Samsung,
    one OPPO/Realme and one Transsion device if they are available.
    Expected: same results, with the reported resolutions recorded per device; any OEM that ignores
    4:3, the 12 MP cap or the viewport aspect will show up in the on-screen requested-vs-actual text
    and should be reported with that line.

**Removed 2026-12-04:** the old "framing question" item (a 4:3 landscape frame on a portrait phone,
needing a 3:4 or 4:3 decision). Resolved by ADR 007 amendment 6 and verified on the phone: the
viewport is 3:4 in portrait and 4:3 in landscape.

## T-06 — commit 71af497 — Status: OPEN

The storage rules are verified automatically (84 JVM tests, 21/21 `:data` instrumented tests, 7/7
`:feature:camera`, and a real force-stop/relaunch process-death check). The pages screen was also
driven on the emulator: "3 pages" grid → long-press "Delete page 1?" → Delete → "2 pages" → app
restart → still "2 pages" with only the two remaining page directories. The items below are the
phone checks the spec requires on real captures.

1. **CI**: push `slice/T-06-page-storage` and open the `build and test` job.
   Expected: green; detekt reports no issues; lint reports 0 errors and the 9 `NewerVersionAvailable`
   advisories only (the 6 pre-existing plus the serialization/coroutines pins documented in ADR 008);
   the `synthgen` job is unchanged and green. The Room KSP step (`:data:kspDebugKotlin`) must run.
2. **Take 3 real photos, open the pages screen, force-close, reopen.** Install the slice build,
   grant the camera, photograph three real pages (one at a time), then tap **Pages**.
   Expected: header shows "3 pages"; three upright thumbnails in capture order, each recognisably
   its page (no sideways or stretched images); tapping **Back** returns to the camera.
   Force-close the app (swipe it from Recents, or Settings > Apps > MOGS > Force stop), reopen it,
   tap **Pages** again.
   Expected: the same 3 pages, same order and thumbnails, with no "Loading pages..." hang (a few
   seconds on a cold start is fine). The editor does not exist yet, so the contour values are not
   visible on screen; their restoration is covered by the automated process-death test.
3. **Delete one page, restart, confirm it stays gone.** Long-press the middle thumbnail.
   Expected: a dialog "Delete page 2?" with Cancel and Delete. Tap **Delete**.
   Expected: header changes to "2 pages" and the page disappears immediately. Force-close and reopen,
   go to **Pages**.
   Expected: still 2 pages, and the deleted page is not back.
   Optional host check (debug build): `adb shell run-as com.mogs.scanner ls files/pages` lists one
   directory per remaining page, and `du -h` on each `original.jpg` is a plausible photo size.
4. **No-regression spot check (unchanged from T-05):** one shutter tap still stores a JPEG and the
   debug line now also says `page <uuid> saved at revision 1`. A page-save failure (disk full,
   permission problem) shows `Page not saved: ...` in red instead of silently dropping the page.

## T-07a — commits 12e7b66 (import), aecbcc6 (editor), c28b154 (message fix) — Status: OPEN

Automatable AC are green (115 JVM tests, 67 module instrumented tests, the process-death edit/restore
phases, detekt 0, lint 0 errors, OpenCV and 16 KB checks). The editor UI, import path and
process-death restore were not driven on the phone. **Do not clear this from emulator results
alone.** Xiaomi blocks `adb input`, so the steps below are manual.

1. **Import real photos.** Put 5 photos in `Pictures/MOGS-test` (a mix of JPEGs, at least one
   portrait phone photo and one >12 MP if available), then open **Pages** and tap **Import**. Select
   all 5.
   Expected: no storage-permission dialog; progress reads "Importing n of 5" with the current file;
   the grid gains 5 upright thumbnails. If one file is HEIC/WebP it is listed in the summary as
   "not supported: HEIC/WebP in this version"; a text/corrupt file is "unreadable". No full-resolution
   decode, no crash.
2. **Unsupported file.** Import a HEIC/WebP (or a `.txt` renamed to `.jpg` if no HEIC exists).
   Expected: it is rejected with the exact per-file message above and the other selected photos still
   import.
3. **Open and drag corners.** Tap a page in the grid. Drag all four corner handles towards the page
   corners. Expected: the top/bottom curves follow, the point under the finger follows without
   jumping, handles stay the same screen size, and the shape chip settles to "Shape OK" (or "shape is
   very tight" for a deliberately tight page).
4. **Insert and delete.** Tap once on the top edge curve away from a handle: a new point appears.
   Long-press an interior point: it disappears. Repeat deletion down to 4 points.
   Expected: insertion adds one point; deletion works, and at 4 points another long-press does
   nothing (no crash, no invalid contour).
5. **Undo/redo/reset.** Drag one point, then tap **Undo**; tap **Redo**; tap **Reset**.
   Expected: undo/redo restore the exact prior contours (one step per completed drag, not per frame);
   reset returns the 8% inset 5-point outline.
6. **Pair lock and copy outline.** Toggle **Pair lock: on**, drag an interior top point sideways.
   Expected: the matching bottom point moves horizontally with it. On page 2 or later, tap
   **Copy outline**; expected: the contour changes to the previous page's shape as one undoable step.
7. **Zoom, pan, page arrows.** Pinch to zoom and drag with two fingers; tap **+**, **-**, **Zoom to
   fit**. Then tap **Next** and **Prev**.
   Expected: handles stay 48 dp on screen at every zoom; pan is clamped; zoom-to-fit resets; next/prev
   move through pages and each page shows its own contour.
8. **Fully close and reopen.** After editing page 2, open another app or swipe MOGS from Recents,
   reopen it and go to **Pages** → page 2.
   Expected: the edited contour is restored exactly, no "Loading pages..." hang, and no page is
   duplicated.
9. **Fold warning (optional destructive check).** Drag the middle top point below the bottom edge.
   Expected: the chip turns red and reads "outline folds over; move a point"; the app does not crash,
   and moving the point back recovers to a valid shape/OK.

## T-06b — commit be7834b (fix + tests), c63c5c6 (espresso toolchain) — Status: OPEN

The capture screen no longer loses the shutter: 6 instrumented Compose tests pass on the emulator in
portrait and landscape, and an emulator dump shows identical shutter bounds before, after one capture
and after two (`docs/DEBUG_LOG.md`, 2026-12-09). The fixed debug build is installed on the phone
(DAFYWCWGINK78DCA); `build/ui-check/phone-after-fix.png` (landscape) and
`phone-after-fix-portrait.png` show the top row below the status bar and the round shutter above the
gesture bar. MIUI blocks `adb shell input tap` (`INJECT_EVENTS`), so the run below cannot be scripted
from the host.

1. **Three upright photos in a row.** Portrait, hold the phone upright and photograph three real pages
   one after another without leaving the screen.
   Expected: after every shutter tap the round shutter button stays in exactly the same place above
   the gesture bar and stays tappable for the next photo; the thumbnail updates in the bottom-left
   square slot; no debug text appears over the preview; nothing overlaps the status bar. (Before the
   fix the button vanished after the first capture until rotation or a restart.)
2. **Status bar.** Look at the top row: "Pages" on the left, "Debug" and "Torch: off" on the right.
   Expected: all three sit fully below the status bar (clock, battery, signal) with no part clipped,
   in portrait and in landscape.
3. **Pages screen.** After the three photos, tap "Pages".
   Expected: the header shows the current page count, the three new pages appear as upright
   thumbnails in capture order; Back returns to the camera with the shutter still in place.
4. **Landscape.** Rotate to landscape with the preview live, take one photo, rotate back.
   Expected: the shutter stays bottom-centre above the gesture bar in landscape (deliberate choice,
   ADR 007 amendment 7.2), the top row stays below the status bar, the preview keeps streaming after
   the rebind, and the shutter does not move after the capture.
5. **Debug overlay toggle.** Tap "Debug" at the top right.
   Expected: a box appears below the top row with the resolution, analysis and capture lines
   (including the page path). It is at most about a quarter of the screen tall and scrolls; the
   shutter stays visible and usable. Tap "Debug" again: the box disappears and the preview is fully
   touchable - tap the preview to focus and the focus ring must appear where you tapped.
6. **Torch.** Tap "Torch: off".
   Expected: the LED turns on and the label changes to "Torch: on" (driven by the camera's actual
   state); tapping again turns it off. On a device without a flash the control is absent.
