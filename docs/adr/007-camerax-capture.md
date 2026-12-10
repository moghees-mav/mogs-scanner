# ADR 007 — CameraX capture: dependency record and coordinate mapping

Status: accepted for T-05 (slice `slice/T-05-camera-capture`). Written before the code, as
AGENT_RULES 3.2/11 require for coordinate mapping.

## 1. Context

T-05 adds capture only: `Preview` + `ImageAnalysis` + `ImageCapture` in one `UseCaseGroup` with one
shared `ViewPort`, a 12 MP-capped JPEG stored untouched in `filesDir`, an EXIF-orientation reader,
and one `CoordinateMapper` that converts points between the analysis frame, the preview/ViewPort
frame, and the EXIF-normalized full-resolution frame (spec 2.4). Downstream slices (T-07 editor,
T-10 detection, T-11 filters) must never re-derive rotation or crop math themselves.

## 2. Dependencies (the approved addition)

| Artifact | Version | License | Why |
|---|---|---|---|
| `androidx.camera:camera-core` | 1.7.0 | Apache-2.0 | Use cases, `ViewPort`, `ImageProxy`, `ResolutionSelector` |
| `androidx.camera:camera-camera2` | 1.7.0 | Apache-2.0 | Camera2 backend (the implementation CameraX needs on device) |
| `androidx.camera:camera-lifecycle` | 1.7.0 | Apache-2.0 | `ProcessCameraProvider`, lifecycle binding |
| `androidx.camera:camera-view` | 1.7.0 | Apache-2.0 | `PreviewView`: the only maintained surface provider that applies the `ViewPort` transform, the `FILL_CENTER` crop and front-camera mirroring, and that exposes `getMeteringPointFactory()`/`getViewPort()` for tap-to-focus |
| `androidx.concurrent:concurrent-futures` | 1.3.0 | Apache-2.0 | Futures API CameraX returns; declared explicitly instead of relying on a transitive runtime scope |

Versions are the latest **stable** releases on `dl.google.com` at the time of writing:
`camera-core` metadata lists `1.7.0` as `release` (published 2026-11-18), and
`androidx.concurrent:concurrent-futures` lists `1.3.0` as the newest non-beta.

Transitive weight worth knowing (not a new direct dependency): `camera-view` depends on
`camera-video`, which pulls `com.google.guava:guava:32.0.1-android` (~2.6 MB jar, Apache-2.0) and
`com.google.guava:listenablefuture` resolves to the empty `9999.0…` marker because Guava supplies
the classes. `camera-core`'s POM declares `com.google.guava:listenablefuture:1.0` at compile scope,
so `com.google.common.util.concurrent.ListenableFuture` is on our compile classpath through Guava.
Alternatives considered: (a) dropping `camera-view` and hand-rolling a `Preview.SurfaceProvider`
plus `SurfaceOrientedMeteringPointFactory` — saves Guava but loses `PreviewView`'s ViewPort-correct
transform and mirroring, which is exactly the fragmentation risk in spec 7; (b) excluding
`camera-video` — leaves Guava classes referenced by `PreviewView`/`CameraController` missing at
runtime. Chosen: keep `camera-view`; the release-gate size impact is measurable later and is
queued as an open question rather than decided here.

No storage permission is added, and no other dependency enters the build (AGENT_RULES 7).

## 3. Coordinate spaces

All spaces are pixels, doubles, origin top-left, y down.

| Space | Definition | Source of its size |
|---|---|---|
| **Buffer** | the pixel grid of an `ImageProxy` or of the stored JPEG file, *before* rotation | `ImageProxy.getWidth()/getHeight()`, JPEG SOF |
| **Analysis** | buffer cropped to `ImageProxy.getCropRect()` | `ImageProxy.getCropRect()` (read at runtime) |
| **Display-normalized** | the upright picture as the user sees it, `[0,1]²`, x right, y down. This is the contour convention of `:core:model` (spec 3.1) | derived |
| **View** (preview/ViewPort) | the `PreviewView` bounds in view pixels | `PreviewView.width/height` |
| **Full-res** | the stored JPEG **after** EXIF orientation is applied, i.e. what `cv::imread` returns | derived from the JPEG SOF + `ExifOrientation` |

`Display-normalized` is the bridge: every other space maps to it and back, so a page corner stored
once as `(u,v)` means the same physical point at every resolution and rotation.

### 3.1 Crop

```
analysis = (bufferX - crop.left, bufferY - crop.top)          # crop is in buffer pixels
n        = (analysis.x / crop.width, analysis.y / crop.height) # crop-normalized [0,1]
```

### 3.2 Rotation (`ImageInfo.rotationDegrees`, clockwise, 0/90/180/270)

Applied in normalized form, which makes it resolution-free and exactly invertible:

| θ | display-normalized from crop-normalized |
|---|---|
| 0 | `(u, v)` |
| 90 | `(1 - v, u)` |
| 180 | `(1 - u, 1 - v)` |
| 270 | `(v, 1 - u)` |

Check for θ=90: the crop's top-left `(0,0)` lands at `(1,0)`, the top-right of the upright image —
correct for a clockwise quarter turn. The upright aspect is `crop.width/crop.height` for θ∈{0,180}
and its reciprocal for θ∈{90,270}; storing only the normalized form avoids an off-by-one that a
pixel-space `(H-1-y, x)` formula introduces.

### 3.3 Mirroring

Front-camera preview is mirrored horizontally by `PreviewView`. In display-normalized space:

```
mirror(u, v) = (1 - u, v)
```

applied **after** rotation. Back-camera capture (the scanner's mode) sets `mirrored = false`; the
flag exists so the mapper is correct if a front camera is ever used, and so the mirrored cases are
tested rather than assumed impossible.

### 3.4 Aspect mismatch (analysis crop vs. view vs. full-res)

The mapper never assumes equal aspect ratios. `PreviewView` defaults to `FILL_CENTER`, which is a
uniform *cover* scale plus a centered crop of the overflowing axis:

```
content  = (uprightW, uprightH)          # from the analysis crop, after rotation
scale    = max(viewW / content.w, viewH / content.h)
offsetX  = (content.w * scale - viewW) / 2
offsetY  = (content.h * scale - viewH) / 2
view     = (u * content.w * scale - offsetX, v * content.h * scale - offsetY)
```

A 4:3 analysis crop in a 9:16 view is therefore cropped top/bottom, not stretched; a 16:9 capture
mapping into a 4:3 crop is a pure normalized stretch, which is what the normalized-contour model
assumes anyway.

### 3.5 `sensorToBufferTransformMatrix`

Verified in the pinned sources (`camera-core-1.7.0`, `ImageInfo.java`): the matrix maps
`SENSOR_INFO_ACTIVE_ARRAY_SIZE` to `(0, 0, width, height)` of *that* image, and the documented
cross-use-case form is

```
analysisToCapture = inverse(analysisImageInfo.sensorToBuffer) * captureImageInfo.sensorToBuffer
```

The mapper therefore (a) exposes `analysisToFullResViaSensor` built exactly like that, and (b) uses
the matrix to report `analysisCropInSensor` (the sensor-space region the analysis frame actually
covers — the number that proves two use cases share a field of view) and
`sensorToBufferHasReflection` (negative determinant). The analytic chain of 3.1-3.4 stays
independent of it: the matrix maps *pixels*, and the normalized spaces are what everything else
uses. With the usual scale-only matrix the two routes agree to floating-point error, which is
asserted by a unit test instead of by comment.

## 4. Invariants the tests must hold

1. Round-trip identity for every pair of spaces, every rotation, cropped and uncropped, mirrored
   and not, within 1e-6 (the mapper is analytic, so the real error is ~1e-13).
2. Rotation 0/90/180/270 maps the four crop corners to the four expected display-normalized corners.
3. Crop differences move the same buffer pixel by exactly the crop translation.
4. Aspect mismatch: the cover scale is `max(...)`, the content stays centered, and the mapped
   content rectangle contains the view rectangle.
5. Mirroring is its own inverse and composes with rotation.
6. `sensorToBuffer` cross-use-case mapping agrees with the analytic mapping for scale-only matrices
   with different buffer sizes (640x480 analysis vs 4000x3000 capture).
7. `ExifOrientation` + mapper agree with `cv::imread`, instrumented: dimension swap for orientation
   6/8, and a marker pixel lands where the mapper predicts for orientations 6, 3 and 8. Disagreement
   is a stop condition (task instruction), not a test to relax.

## 5. Consequences and open questions

- `CoordinateMapper` has no Android type in its API (`Point2`, `SizePx`, `RectD`, `Mat3`), so it is
  JVM-tested; the CameraX adapters convert `android.graphics.Rect`/`Matrix` at the boundary, one
  small function each.
- Actual resolutions are read from `Preview.getResolutionInfo()`, `ImageAnalysis.getResolutionInfo()`
  and `ImageCapture.getResolutionInfo()` after binding (all three exist in 1.7.0), plus the live
  `ImageProxy` crop and the JPEG's own SOF/EXIF. Requested sizes are logged next to them in debug
  only.
- Assumption to verify on device (queued in `docs/HUMAN_QUEUE.md`): the analysis crop and the
  capture frame cover the same field of view. The mapper is correct per-frame regardless, but a
  shared FOV is what makes "a point in the analysis overlay is the same point in the capture".
- `camera-view`'s transitive Guava is the only size concern; flagged for the release gate.

## 6. Amendment 2026-12-04 — the shared `ViewPort` aspect follows the display orientation

Status: decided by the human before this amendment was written and before any code changed
(the resolution of T-05 open issue 1). Section 3.4 above describes the mapper and is unchanged;
this amendment changes only how the one shared `ViewPort` is configured.

### 6.1 Decision

The shared `ViewPort` aspect is **display-relative**:

| Display rotation (`Surface.*`) | ViewPort aspect (width:height) | Upright frame |
|---|---|---|
| `ROTATION_0` (portrait), `ROTATION_180` | **3:4** | portrait |
| `ROTATION_90`, `ROTATION_270` (landscape) | **4:3** | landscape |

So an upright portrait phone produces an upright portrait-shaped preview **and** capture, and a
landscape phone produces a landscape one. Everything else stays as T-05 shipped it:

- `ResolutionSelector` still requests the 4:3 sensor aspect for all three use cases, still capped at
  ~12 MP with `FALLBACK_RULE_CLOSEST_LOWER` for capture (and the 960x720 analysis bound with
  `CLOSEST_LOWER_THEN_HIGHER`). Only the *crop* orientation changes, not the requested buffers.
- One `ViewPort` is still shared by `Preview`, `ImageAnalysis` and `ImageCapture`.
- `FILL_CENTER` is unchanged.

The requirement is the same sensor area in both orientations: the full 4:3 sensor aspect, with only
its orientation changed. Section 6.3 shows that this is exactly what happens, and why the old 4:3
constant did *not* do that on a portrait phone.

### 6.2 Why the old constant was wrong, verified in the pinned sources

`ViewPort.GetAspectRatio()` is documented as being relative to the ViewPort rotation, and the
pinned `camera-core-1.7.0` implements it that way, but the mechanism is one step more subtle than
"the crop is the display aspect". Verified by decompiling the resolved AAR
(`javap -p -c` on `camera-core-1.7.0.aar`, classes `androidx.camera.core.internal.ViewPorts` and
`androidx.camera.core.internal.CameraUseCaseAdapter`):

```
CameraUseCaseAdapter:
  ViewPorts.calculateViewPortRects(
      sensorRect,
      isFrontCamera,
      viewPort.getAspectRatio(),
      cameraInfo.getSensorRotationDegrees(viewPort.getRotation()),   // <- buffer->display rotation
      viewPort.getScaleType(), viewPort.getLayoutDirection(), streamSpecs)

ViewPorts.calculateViewPortRects:
  rotatedAspect = ImageUtil.getRotatedAspectRatio(rotationDegrees, displayAspect)
  cropInSensor  = getScaledRect(intersectionOfBufferRects, rotatedAspect, scaleType, ...)
  // then each buffer rect = inverse(that use case's sensor->buffer matrix) * cropInSensor

ImageUtil.getRotatedAspectRatio: 1/aspect when rotation is 90 or 270, else aspect.
```

So with `R` = the rotation CameraX computes from the ViewPort rotation (the same value
`ImageInfo.getRotationDegrees()` and `ResolutionInfo.getRotationDegrees()` report):

```
buffer crop aspect = R in {90,270} ? 1/displayAspect : displayAspect
```

That is correct geometry - a rect with display aspect `A` that has been rotated by 90 degrees has
buffer aspect `1/A` - and it is why the old constant `4:3` at `ROTATION_0` produced a **3:4 buffer
crop**, whose upright image is 4:3 *landscape*. On the phone that was
`1836x2448` stored, EXIF 6 -> `2448x1836` upright: a landscape page composed on a portrait screen.

### 6.3 Sensor-area arithmetic (before -> after)

"Full 4:3 output" is the `ImageCapture` buffer CameraX resolves for the 12 MP-capped 4:3 selector
(the crop is taken from that buffer). Both target devices have a 90-degree sensor mount, so in
portrait `R = 90` and in landscape `R = 0`.

Xiaomi M2101K7BG (sensor 90 deg), full 4:3 capture buffer **3264x2448 = 7,990,272 px = 7.99 MP**:

| Display | R | Before: aspect 4:3 | Before: buffer crop | Before: MP / share | After: aspect 3:4 (portrait) | After: buffer crop | After: MP / share |
|---|---:|---|---|---:|---|---|---:|
| portrait (`ROTATION_0`) | 90 | 4:3 -> buffer 3:4 | `1836x2448`: full height h=2448, w=h*3/4=**1836** | 4,494,816 = **4.49 MP (56.25%)** | 3:4 -> buffer 4:3 | full buffer `3264x2448` | 7,990,272 = **7.99 MP (100%)** |
| landscape (`ROTATION_90`) | 0 | 4:3 -> buffer 4:3 | full buffer `3264x2448` | 7.99 MP (100%) | 4:3 (unchanged) | full buffer `3264x2448` | 7.99 MP (100%) |

Emulator `Medium_Phone_API_36.1` (sensor 90 deg), full 4:3 capture buffer **1280x960 = 1,228,800 px
= 1.23 MP**:

| Display | R | Before: buffer crop | Before: MP / share | After: buffer crop | After: MP / share |
|---|---:|---|---:|---|---:|
| portrait | 90 | `720x960`: full height h=960, w=h*3/4=**720** | 691,200 = **0.69 MP (56.25%)** | full `1280x960` | **1.23 MP (100%)** |
| landscape | 0 | full `1280x960` | 1.23 MP (100%) | full `1280x960` | 1.23 MP (100%) |

The share is `crop width / buffer width` in the portrait cases: `1836/3264 = 720/960 = 0.5625`,
because a 3:4 rect inside a 4:3 buffer keeps the full height and loses 25% of the width. In the
new portrait configuration the buffer crop is exactly the buffer (4:3), so the whole sensor frame -
the same 4:3 sensor area as landscape - is captured and merely presented upright. The upright size
is portrait on both devices: phone `2448x3264`, emulator `960x1280`.

The analysis and preview streams follow the same rule on their own buffers (analysis requested
4:3 <= 960x720; preview 4:3 at the device default): their crops used to be 3:4-in-buffer
(56.25% of the analysis buffer, the `360x480` / `540x720` and `900x1200` crops recorded in
`docs/PROGRESS.md`) and are now the full 4:3 buffers, upright 3:4. This also removes the old
"crop ratio 1:2 of the capture stream" observation: analysis, preview and capture now share the
full 4:3 field of view.

### 6.4 Consequences

1. **Capture resolution is unchanged, crop is not.** The selector still resolves the same 4:3
   buffer (phone `3264x2448`, emulator `1280x960`); the stored JPEG is now that full buffer instead
   of a 3:4 slice of it, and its EXIF orientation (6 on both devices in portrait) is unchanged. So
   "capture megapixels" rises from 4.49 to 7.99 MP on the phone and 0.69 to 1.23 MP on the emulator
   in portrait, with the same 12 MP cap and no resampling - the pixels are the sensor's own.
2. **Rotation must rebind.** `ViewPort` rotation is fixed at bind time, so the aspect is computed
   from the target rotation inside `bindUseCases()`; a rotation change already called
   `updateTargetRotation()` -> `rebind()`, and with the aspect derived there the new bind uses the
   new aspect. The screen additionally tracks `DisplayManager.DisplayListener.onDisplayChanged` so
   a rotation that does not recreate the activity still rebinds.
3. **Rounding.** The crop rect is integer pixels (`RectF.round`), so an upright crop may miss
   `w*aspectHeight - h*aspectWidth == 0` by at most one pixel per dimension. The framing check
   therefore allows `aspectWidth + aspectHeight` units (= 7 for 3:4), which is exactly one pixel of
   rounding on each side, and no more. The tolerance is *not* loosened for aspect mismatch: the
   same check is used by the debug overlay text and by the instrumented test.
4. **Thumbnail.** With the upright capture now portrait, the thumbnail must show the page the same
   way up as the preview. `PageThumbnails` applies `ExifOrientation` (rotate and, for mirrored
   values, flip) to the **already downsampled** bitmap only - never a full-resolution decode
   (AGENT_RULES 7) - and the thumbnail frame takes the upright capture's aspect instead of a square.
   This is the same requirement as the preview: what the user sees is the upright page.
5. **No coordinate-mapping change.** `CoordinateMapper` already derives the upright content from
   the crop rect and `rotationDegrees`; only its test fixtures/expectations that modelled a
   landscape-shaped upright frame in a portrait view change, with the arithmetic shown
   (`CoordinateMapperTest.coverFitCropsTheWiderAxisAndKeepsTheCentreCentred`).
6. **Landscape is unchanged** on both devices (4:3 upright -> 4:3), so the old landscape numbers
   stay comparable in `docs/PROGRESS.md`.

### 6.5 Alternatives rejected

- **A separate portrait-only `ViewPort` without rotation awareness.** `ViewPort` rotation is fixed
  at bind time, so a fixed 3:4 aspect would be a 3:4 *display* frame in landscape too - a portrait
  frame on a landscape phone, exactly the bug being fixed, mirrored.
- **Requesting 3:4 resolutions instead of 4:3.** The cameras' 3:4 modes are the same buffers
  reported as portrait sizes; on several OEMs they are absent or differ from the 4:3 list. The spec,
  the 12 MP cap and the resolution selector stay 4:3 so the crop is a pure orientation choice.
- **Cropping in the mapper instead of in the `ViewPort`.** Cropping after capture would either
  throw away sensor rows (worse area use, more resampling) or keep a landscape JPEG and let every
  downstream slice rotate it. The `ViewPort` is the one place CameraX applies the same crop to all
  three use cases.
- **A second `ViewPort` per orientation.** Would break the shared-crop guarantee that the analysis
  overlay and the capture describe the same field of view.

## 7. Amendment 2026-12-09 — capture-screen layout and its test toolchain (T-06b)

Phone bug: after the first capture the shutter disappeared (root cause and measurements in
`docs/DEBUG_LOG.md`, 2026-12-09). This amendment records the two decisions that go beyond the
original capture record: the test-toolchain bump needed to test the fix, and the layout rules the
screen now follows.

### 7.1 Test toolchain: `espresso-core` 3.5.1 -> 3.7.0 (own commit)

The regression tests are Compose UI tests and `AndroidComposeTestRule` synchronises through Espresso.
With the pinned `androidx.test.espresso:espresso-core` **3.5.1** every test aborted before its body on
the API 36 emulator:

```
java.lang.RuntimeException: java.util.concurrent.ExecutionException:
    java.lang.RuntimeException: java.lang.NoSuchMethodException:
        android.hardware.input.InputManager.getInstance []
    at androidx.test.espresso.Espresso.onIdle(Espresso.java:18)
    at androidx.compose.ui.test.EspressoLink.runUntilIdle(EspressoLink.android.kt:82)
```

`InputManager.getInstance()` was removed in Android 16. Espresso **3.7.0** (stable, 2025-07-30)
replaces that reflective call with `getSystemService` (release note: "use getSystemService instead of
reflective InputManager.getInstance"). Decisions:

- `gradle/libs.versions.toml` -> `espressoCore = "3.7.0"`. Test-only, **Apache-2.0** (same group and
  license as before; no new artifact enters the app). `:app` androidTest already declared it;
  `:feature:camera` androidTest now declares the same alias explicitly because
  `androidx.compose.ui:ui-test` 1.10.4 still pulls espresso-core 3.5.0 transitively.
- **No Compose test artifact changed version.** `ui-test-junit4` / `ui-test-manifest` 1.10.4 come from
  the already-pinned Compose BOM 2026.02.01; only the transitive Espresso needed the override.
- The shipped APK is unaffected (`androidTestImplementation` only, no `implementation` edge).
- This also clears one of the six pre-existing `NewerVersionAvailable` lint advisories.
- The Android 16 / API 36 break is why the bump is not optional for this slice's tests; the full
  instrumented suites (`:feature:camera`, `:feature:pages`, `:data`, `:app`) were re-run after it,
  not just the new class.

### 7.2 Layout rules for the capture screen (the 2026-12-09 phone-bug fix)

Decision:

1. **The shutter has its own fixed container.** A ring-and-dot graphic (80 dp, drawn with `Canvas`,
   no text so it cannot wrap), `contentDescription = "Capture photo"`, in a bottom-centre `Box` of
   fixed height (`shutterBarHeight` = 80 dp + 2 x 12 dp). Nothing else is ever laid out in that box,
   so its position depends only on the window height and the navigation-bar inset.
2. **The thumbnail is a fixed 56 dp slot** in the bottom-start corner. It is the same size before
   and after a capture; the capture's status/path lines are no longer attached to it. This supersedes
   amendment 6.4's "the frame takes the upright capture's aspect": the image keeps its own aspect
   inside the fixed slot (`ContentScale.Fit`), so the page still reads upright, but the slot itself no
   longer changes size when a capture arrives.
3. **Status/path lines live only in the debug overlay**, which is debug-builds-only, collapsed by
   default, opened by a small "Debug" button in the top row, capped at 240 dp and vertically
   scrollable, and not composed at all while collapsed (so it cannot intercept a preview tap or the
   tap-to-focus gesture).
4. **One safe-drawing inset container.** The preview stays full-bleed; a sibling
   `Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing))` holds every control.
   The top row therefore sits below the status bar and the bottom controls above the navigation bar,
   in both orientations, and a side navigation bar in landscape is handled by the same modifier.
5. **Torch control**: the visible label and the `contentDescription` both read "Torch: on" or
   "Torch: off"; the displayed state still comes from `CameraInfo.getTorchState()` through
   `CameraSession.setTorch`, so the behaviour is unchanged.
6. **Landscape: the shutter stays bottom-centre** (the task allowed "right edge or bottom per your
   design"). Rejected alternative: a full-height right-edge column, which needs a second set of inset
   rules (right instead of bottom), a second set of bounds to test, and would cover part of the 4:3
   landscape viewfinder. The bottom bar already sits above the gesture/navigation bar in both
   orientations with no extra code, and the layout tests assert the same invariant in landscape
   against the real system insets.

Measured on `emulator-5554` (1080x2400, 420 dpi, insets 63 top / 63 bottom), debug build:

| state | shutter bounds (px) | inside the safe area (y 63..2337)? |
|---|---|---|
| before the fix, before capture | `[440,2158][640,2358]` | no (21 px into the navigation bar) |
| before the fix, after one capture | `[0,0][0,0]` | node gone (width starved) |
| after the fix, before capture | `[435,2096][645,2305]` | yes, 32 px above the navigation bar |
| after the fix, after one capture | `[435,2096][645,2305]` | yes (identical bounds) |
| after the fix, after two captures | `[435,2096][645,2305]` | yes (identical bounds) |

"Pages" moved from `[893,22][1059,148]` (41 px inside the status bar) to `[64,111][166,164]`
(48 px below it). Thumbnail slot `[32,2158][179,2305]` (147 x 147 px = 56 dp). Expanded overlay:
top y = 227 (below the top row, which ends at 190), 240 dp tall at most, scrollable.

The regression tests in `:feature/camera` (`CameraControlsLayoutTest`) assert this contract
(displayed, enabled, >= 72 dp and fully inside the system-bar-safe area) in the initial state, after
a simulated capture with the long status lines, with the overlay expanded, after a second capture,
and in portrait and landscape.
