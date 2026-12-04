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
