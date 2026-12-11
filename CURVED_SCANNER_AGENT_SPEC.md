# Curved-Page Scanner for Android: Agent Implementation Spec

> **Audience:** an autonomous CLI coding agent (Claude Code or similar) working in a fresh Android repo.
> **Goal:** build an Android app that scans physical pages (especially curved book pages) into PDFs, with 8+ point boundary control, dewarping, filters, an ad-gated export, and (Phase 2) on-device PDF split/merge/reorganize.

---

## 0. How to Use This Document (Agent Instructions)

1. Read the whole file once. Then work **milestone by milestone** (Section 9). Do not start a milestone until the previous one's acceptance criteria pass.
2. Every task has an ID (`T-xx`) and **acceptance criteria (AC)**. A task is done only when its AC is verified by a test, benchmark, or documented manual check. Record results in `docs/PROGRESS.md`.
3. Prefer **small, compiling commits**. Run `./gradlew build` and the unit tests before every commit.
4. Where this spec says "validate on-device", write a benchmark or test harness, and record numbers. Do not assume the targets are met.
5. If a decision here conflicts with reality (a library is unavailable, an API is deprecated), choose the closest alternative, write an ADR in `docs/adr/NNN-title.md`, and continue. Do not stop.
6. Do **not** write placeholder or fake implementations of the core algorithms (dewarp, detection, PDF writer). Fakes are allowed only for ads (`FakeAdGate`) and test fixtures.
7. Do not generate large boilerplate for its own sake. Keep the code focused and covered by tests.

### Non-negotiable constraints

- Min SDK 26, target the current Play-required API level. Kotlin + Jetpack Compose.
- **Never** modify original captures. All edits are non-destructive (contour, filter, rotation stored as metadata).
- **Never** hold more than one full-resolution page in memory. Full-res image data lives in native `Mat`s, not Java `Bitmap`s.
- Every export/ad/PDF path must reach a **terminal state in bounded time**. No deadlocks.
- No AGPL dependencies (iText, MuPDF).
- Shipped `.so` files must be **16 KB page-aligned**.
- All native resources (`cv::Mat`, file descriptors, JNI refs) are owned by **RAII wrappers**. No raw `release()` calls on paths that can early-return or throw.
- CI must not depend on external image assets. Test data comes from the **synthetic generator** (T-03).

---

## 1. Decisions Summary

| Decision | Choice | Reason |
|---|---|---|
| Scanning SDK | **Custom pipeline** (CameraX + native OpenCV). Not ML Kit Document Scanner or Drive's scanner. | Those are closed 4-corner UIs and cannot be extended to 8+ points. |
| Dewarp model | **Control-point ruled surface / Coons patch with arc-length reparameterization**, evaluated as a coarse mesh and remapped in strips | Matches the 8-point UX, is fast, and uses bounded memory. Deep dewarping is an optional beta. |
| PDF writer (scans) | **Small custom streaming writer** embedding JPEG bytes directly (`DCTDecode`) | `android.graphics.PdfDocument` bloats image-heavy files, iText is AGPL, and the custom writer has constant memory. |
| PDF tools (Phase 2) | **PDFium (prebuilt `.so` + thin JNI)** using page import. PdfBox-Android is the fallback. | Cheap on large files. Merge, split, and reorder map onto its page-import API. |
| Ads | **Rewarded ad with explicit opt-in**, running in parallel with rendering. Reward state belongs to the export job, not the ad object. | Policy-safe, never deadlocks, survives process death. |
| Min SDK | 26. MediaStore on API 29+; SAF (`ACTION_CREATE_DOCUMENT`) on 26-28, with no legacy storage permission. | Broad reach and modern APIs. |

**On "~30 seconds":** AdMob does not let you choose creative length. Rewarded video is typically 15-30 s, set by the advertiser. Design for "an ad of unknown length up to ~30 s" and never assume timing.

---

## 2. System Architecture & Tech Stack

### 2.1 Stack

| Concern | Choice | Trade-off |
|---|---|---|
| UI | Kotlin, Jetpack Compose (Material 3), Navigation, Hilt | Compose Canvas suits the overlay and loupe work. |
| Camera | **CameraX** with `Preview` + `ImageAnalysis` + `ImageCapture` in one `UseCaseGroup` with a shared `ViewPort` | Camera2 gives more control but costs far more OEM-quirk work. A shared ViewPort keeps the overlay's field of view identical across preview, analysis, and capture. |
| CV core | **OpenCV via NDK**, custom-built with only core, imgproc, imgcodecs; static, `-Os`, LTO | Stock AAR is tens of MB per ABI. A trimmed build is about 4-6 MB per ABI, and ABI splits via AAB keep installs small. Pure-Kotlin remap would be several times slower. |
| Page segmentation (M4) | Small int8 U-Net / MobileNetV3-style model (~1-3 MB) on LiteRT/TFLite with GPU delegate | Beats classical detection on cluttered or low-contrast desks. Classical ships first. |
| Storage | Room (projects, pages, export jobs) + files in `filesDir` | Non-destructive editing. |
| Background work | WorkManager (expedited, with foreground-service fallback) | Survives Activity death. |
| Ads | AdMob + UMP consent SDK behind an `AdGate` interface, with `FakeAdGate` for tests | Mediation can be added later without touching export code. |
| Native libs | NDK r28+, 16 KB page-aligned `.so` | Required for current Play targets. Verify prebuilt pdfium and OpenCV binaries are aligned. |

**Native vs JVM:** put detection, remap, filters, and JPEG encode in C++ with a narrow JNI surface. Pass `Bitmap` via `AndroidBitmap_lockPixels` or file paths. Pass native `Mat` handles as `long`. Never shuttle pixels through `ByteArray` (doubles memory).

### 2.2 Module layout

```
:app                    navigation, DI, theming
:core:model             PageContour, FilterSpec, ExportJob (pure Kotlin)
:core:imaging           JNI + C++: detect(), buildMesh(), dewarpStrips(), filters
:core:pdfwriter         pure Kotlin streaming image-PDF writer
:core:pdftools          PDFium JNI: import/merge/split/rotate/save (Phase 2)
:data                   Room, file store, MediaStore/SAF gateways
:ads                    AdGate interface, AdMob impl (Fake impl lives only in debug/test source sets)
:feature:camera         CameraX, live overlay, auto-capture
:feature:editor         contour editor, loupe, live dewarp preview
:feature:pages          multi-page strip, reorder, per-page filter
:feature:export         export sheet, ad-gate state machine, progress
:feature:pdftools       split / merge / reorganize UI
```

### 2.3 Data flow

```
CameraX capture (<= 12 MP JPEG)
  -> PageStore (original.jpg, EXIF-normalized orientation)
  -> Detect on 1600px proxy -> PageContour (normalized coordinates)
  -> Editor (user adjusts) -> contour persisted + revision++
  -> Preview: mesh dewarp @ ~1 MP + filter (cached by revision)
  -> Export (per page, sequential): full-res strip dewarp -> filter -> JPEG
  -> PdfWriter (streams to temp file) -> atomic rename -> MediaStore/SAF
```

### 2.4 Memory rules (real bottlenecks)

- **Cap capture at about 12 MP.** 50-200 MP sensors would OOM and add nothing for A4 at 200-300 DPI. Use `ResolutionSelector` with closest-lower fallback and a 4:3 aspect.
- Decode full-res only into **native Mats**. A 12 MP RGBA Bitmap is 48 MB of Java heap. Use `inSampleSize` or `BitmapRegionDecoder` for UI proxies.
- Edit on a **1600-2400 px proxy**. Store contour points in **normalized [0,1] coordinates relative to the EXIF-corrected original**, so every resolution maps identically.
- Process **one page at a time** and reuse buffers. Do full-res dewarp in **horizontal strips** (see 3.3).
- `ImageAnalysis`: `STRATEGY_KEEP_ONLY_LATEST`, **4:3** (640x480 or 960x720) to match capture aspect, read the **Y plane only**. Always `close()` the `ImageProxy`, or the pipeline stalls.
- **Coordinate mapping.** Implement one `CoordinateMapper` converting points between (a) analysis-frame space, (b) preview/ViewPort space, and (c) EXIF-normalized full-res space. It must account for `ImageInfo.rotationDegrees`, `ImageInfo.sensorToBufferTransformMatrix`, the crop rect, and any aspect mismatch. OEMs sometimes ignore `ResolutionSelector` preferences, so never trust the requested size: read the actual `ImageProxy` width/height/crop and the `ImageCapture` result size at runtime, and log them.
- **Native lifetime.** Strips and maps are owned by scoped C++ wrappers (`std::unique_ptr`/RAII `Mat` holder) so exceptions and early returns cannot leak. Never let two full-res pages or overlapping strips coexist. Tests assert native heap return-to-baseline after each export (`dumpsys meminfo`/`mallinfo`), and native tests run under ASan/HWASan.
- `android:largeHeap` only as a last resort.

### 2.5 Persistence model

`Page(id, originalPath, contourJson, filterSpec, rotation, order, revision)`.
Derived artifacts are keyed by `(pageId, revision, filterHash)` and cached on disk: thumbnail and ~1 MP preview dewarp (export intermediates are intentionally **not** cached; see 4.2). Autosave on every edit. Drafts survive process death.

---

## 3. Curved Scanning & Dewarping Deep Dive

### 3.1 Geometry model

**Contour data structure**

```kotlin
data class PageContour(
  val top: List<PointF>,      // >=4, left->right, normalized
  val bottom: List<PointF>,   // >=4, left->right
  val left: List<PointF>? = null,   // optional interior side points
  val right: List<PointF>? = null,
  val interp: Interp = Interp.CENTRIPETAL_CATMULL_ROM
)
```

`top[0]`/`bottom[0]` are the left corners; `top.last()`/`bottom.last()` are the right corners. Lists are extensible to any N >= 4 per edge. 8 points is the minimum, not a cap.

**Edge curves.** Use an **interpolating** spline so handles sit on the visible edge and dragging feels direct: centripetal Catmull-Rom or chord-length natural cubic spline. Bezier would put handles off the curve. Enforce monotonic ordering along the edge tangent and a minimum spacing during drags to prevent loops.

**Surface.** Bound-book pages are approximately developable (generalized cylinders). Rulings (straight lines on the surface) stay straight under perspective projection, so connecting `T(u)` to `B(u)` with a straight segment is geometrically justified:

```
S(u,v) = (1-v)*T(u) + v*B(u)                          (ruled surface)
```

With side curves `L(v)`, `R(v)`, use the bilinear Coons patch:

```
S(u,v) = (1-v)T(u) + vB(u) + (1-u)L(v) + uR(v)
         - [(1-u)(1-v)P00 + u(1-v)P10 + (1-u)v*P01 + u*v*P11]
```

**Arc-length reparameterization (critical).** If output x is linear in the spline parameter, text near the gutter looks stretched or squashed. Reparameterize **all four boundary curves**, not just top and bottom:
1. Sample each edge densely and build cumulative arc-length tables for `T`, `B`, `L`, `R` (lengths `L_T`, `L_B`, `L_L`, `L_R`).
2. Define arc-length-parameterized curves: `T'(u) = T(s_T^-1(u*L_T))`, `B'(u) = B(s_B^-1(u*L_B))`, `L'(v) = L(s_L^-1(v*L_L))`, `R'(v) = R(s_R^-1(v*L_R))`. Endpoints are preserved, so the corner-consistency condition of the Coons patch still holds.
3. Evaluate the Coons patch using the primed curves: `S(u,v) = (1-v)T'(u) + vB'(u) + (1-u)L'(v) + uR'(v) - [corner terms]`.
4. **Ruled-only mode** (no side points supplied, `L`/`R` are the straight corner-to-corner segments): the patch reduces to `S(u,v) = (1-v)T'(u) + vB'(u)`, with `u = x/(W-1)` and `v = y/(H-1)`.

Arc-length is exact along the boundaries only; the interior is a blend. That is acceptable for MVP, and a unit test must verify boundary sample spacing is uniform to within 1%.

**Output size.** `W ~ max(L_T, L_B)`, `H ~ mean(L_L, L_R)`, scaled to target DPI. Image-space lengths are perspective-foreshortened, so estimate aspect ratio from the corner homography using camera intrinsics (`LENS_INTRINSIC_CALIBRATION` or EXIF focal length, principal point at center). Offer an aspect override: Auto, A4, Letter, A5, Original.

**Honest limits.** Equal arc-length correspondence between top and bottom is exact only for ideal cylinders. Heavy gutter curl produces non-uniform radial/shear distortion that linear `v` interpolation under-corrects, so residual text-line bowing remains.

**MVP scope decision.** MVP ships **without** text-line refinement (3.5). In-MVP mitigations: more than 4 points per edge, optional `left`/`right` side points, and the live flattened preview with guide lines so users can see and fix bowing. An **M2 decision gate** (T-13b) measures residual straightness error on the synthetic heavy-curl tier. If it exceeds the agreed threshold, text-line refinement is promoted into Phase 1.

### 3.2 Auto-detection

**Live path (ImageAnalysis, ~8-15 fps, <= ~60-80 ms/frame on a mid-range chip; validate on device):**
1. Y plane downscaled to ~480 px long side, Gaussian blur.
2. Foreground mask from the segmentation model (M4) or classical (median-based Canny + morphological close, with a brightness/low-saturation prior).
3. Largest component covering 20-98% of the frame. Extract its boundary.
4. **Corners from fitted edges, not polygon vertices.** Get an initial 4-corner guess (`approxPolyDP` with epsilon search or hull extremes) only to split the boundary into top/right/bottom/left chains. **Exclude a 5-8% margin near each corner**, where rounded corners, fingers, and shadows corrupt the data. Fit a robust curve (RANSAC/Huber cubic) to each chain, extrapolate, and **intersect adjacent fits** to get the final corners. These may lie outside the visible region if a corner is occluded.
5. **Point count guarantee.** Sample each of top and bottom at uniform arc length with **N = 5 by default (both corners + 3 interior)**; the minimum is 4, and the data model enforces `require(top.size >= 4 && bottom.size >= 4)`. Side chains are sampled only if the user enables side points.
6. Temporal smoothing (EMA or per-point Kalman) plus hysteresis so the overlay doesn't jitter.

**Post-capture path (accurate, ~150-300 ms):** rerun on a 1600 px proxy, then **snap each point** by searching +/-6 px along the edge normal for peak gradient. Smooth with the spline.

**Confidence score** from: area ratio, fraction of boundary with gradient support, aspect plausibility, spline monotonicity. Below threshold: **fall back to a default 8-point inset contour** at ~8% margins, open the editor, and mark uncertain points orange.

**Thick-book note:** target the top surface of the page, not the page-stack side. Hands, fingers, and bindings need the segmentation model. Manual editing is the safety net.

**Auto-capture (book mode):** stable contour for ~600 ms, sharpness check (Laplacian variance in page ROI), motion check (gyro or frame diff), page-change detection to arm the next shot.

**Spread mode (bonus):** treat two facing pages as one contour with a gutter vertex in the top and bottom lists, then split into two output pages at the gutter after dewarp.

### 3.3 Dewarp implementation and performance

1. Evaluate `S(u,v)` on a **coarse mesh** (e.g., 40x56 nodes). Costs microseconds.
2. For each strip of ~256-512 output rows, bilinearly upsample that part of the mesh to a per-pixel `CV_32FC2` map, then `cv::remap` (INTER_LINEAR for preview; INTER_CUBIC at export).
3. Free the strip, move to the next.

Why strips: a full A4@300 DPI map (8.7 MP x 8 bytes ~ 70 MB) is a gratuitous peak. Strips keep peak to tens of MB.

| Step | Target (validate on Helio G / Snapdragon 6-series) |
|---|---|
| Preview dewarp @ ~1 MP | 30-60 ms |
| Full export page, 12 MP -> A4@200 DPI | ~0.6-1 s (remap + filter + JPEG) |

**GPU live preview in the editor** (avoid CPU re-remap per drag event): `Canvas.drawVertices` with a `BitmapShader` paint. Vertices are the flat output grid; texture coordinates are the curved source positions. Verify on API 26-28. Fallbacks: a minimal `GLSurfaceView` mesh renderer, or CPU remap at ~0.3 MP with debounce.

### 3.4 Interactive editor UX

- **Overlay:** Compose `Canvas` draws the spline through ~64 samples per edge. Corner handles are large squares, mid handles circles. Touch targets >= 48 dp.
- **Zoom/pan:** a transformable state. Handles are stored normalized, so no drift on zoom.
- **Loupe:** on touch-down show a ~3x magnifier circle offset above the finger, flipped sideways near the top edge so the finger never covers the point. Source from a 2400 px proxy or a throttled `BitmapRegionDecoder` tile for full-res crispness. Add a crosshair and a haptic tick on edge-snap.
- **Edge snap assist:** while dragging, snap to the strongest gradient within ~12 px; toggle to disable.
- **Editing:** tap an edge to insert a point, long-press to delete (minimum 4 per edge), "pair-lock" toggle that moves matching top/bottom points horizontally together. Undo/redo, reset-to-auto, +/-1 px nudge buttons (also TalkBack custom actions).
- **Dewarp inset:** live flattened preview with optional horizontal guide lines. Visible straightness of text lines is the best accuracy cue.
- **Carry-forward:** when detection confidence is low, initialize from the previous page's contour (works well for consecutive book pages).

### 3.5 Beyond the ruled surface (fast-follow; promotable via the M2 decision gate)

- **Text-line refinement:** after first dewarp, binarize, dilate horizontally, extract text-line baselines, measure residual curvature and skew, fit a correction, remap once more. Apply a final small-angle deskew.
- **ML dewarp beta (UVDoc/DocTr class):** heavy (multi-million params, ~1-3 s on mid-range with GPU delegates) and low-res output. Predict the backward map at low resolution, upsample the map, and `remap` the full-res image so text stays sharp. Can also seed control points.

---

## 4. Image Filters, PDF Export, and Ad-Gated State Machine

### 4.1 Filters

Use **one CPU/OpenCV implementation** for both preview and export (no GPU/CPU divergence). Preview runs on a ~1 MP proxy with the background map cached per page revision.

| Filter | Algorithm |
|---|---|
| Original | Dewarped output only. |
| Magic Color | Flat-field: estimate background on a 1/8 downscale (large-kernel morphological close, upscale, blur). Divide `src/bg*255`, apply 1-99 percentile levels stretch, mild saturation boost, light unsharp mask. |
| B&W / Scan | Grayscale, flat-field, then **Sauvola** thresholding (integral-image based, window ~1.5% of width, k ~0.2-0.34). Handles uneven lighting far better than Otsu. Optional soft "contrast curve" variant for anti-aliased text. |
| Grayscale | Gray, flat-field, levels. |
| Shadow/Gutter removal | Flat-field with a larger illumination window, gain clamped to <= ~4x so noise near the spine isn't amplified. Follow with CLAHE for low-contrast gutter text. |

For strip-wise export: compute the background map **once** from the whole downscaled page. Give Sauvola strips a **halo of half the window** in rows to avoid seams. Expose sliders (brightness/contrast/strength) as cheap uniform changes on cached intermediates.

**Levels consistency.** Compute percentile levels and gains **once per page** from the downscaled whole page, never per strip or per preview frame (avoids banding and flicker). Clamp the white point to a fixed range (e.g., 235-255) so flat-fielded paper lands near white across pages. Offer a "consistent across pages" mode that reuses the first page's parameters for the whole batch.

### 4.2 PDF layout, compression, and writer

**Page size.** Snap to A4/Letter when aspect is within ~3%, otherwise custom MediaBox. Image fills the page; content stream is `q W 0 0 H 0 0 cm /Im0 Do Q`.

**Presets**

| Preset | Color | B&W / Gray |
|---|---|---|
| Small | ~150 DPI, JPEG q~65 | ~200 DPI, q~60 |
| Balanced | ~200 DPI, q~75 | ~250-300 DPI, q~65 |
| High | ~300 DPI, q~85 | 300 DPI, q~75 |

Rough sizes: A4 color at Balanced ~300-600 KB/page; gray ~150-300 KB/page. **Hard size cap:** before the main pass, calibrate on up to 3 representative pages at 3 JPEG qualities and choose the quality predicted to fit. During the pass, track the running total and adapt quality for the remaining pages. If the final file is still over budget, **re-run the pipeline from the original** at a lower quality (deterministic, ~1 s/page). Do **not** cache export intermediates: a JPEG intermediate adds generation loss, and a lossless full-res intermediate is ~11-12 MB per A4@200 DPI RGB page (over 1 GB for 100 pages).

**Custom writer.** Image-only PDFs need only Catalog, Pages, Page, Image XObject, content stream, xref. Stream to disk with constant memory, embed JPEG bytes **as-is** (no recompression), and leave room for an invisible OCR text layer later (render mode 3). Fallback: PdfBox-Android with `JPEGFactory.createFromStream`. Optional later: 1-bit B&W with CCITT G4.

**Output:** write `name.pdf.part` in cache, then rename and deliver:
- **API 29+:** `MediaStore.Downloads` (`RELATIVE_PATH=Documents/<App>`, `IS_PENDING=1` while writing, then 0). **Query for `DISPLAY_NAME` collisions first** and append ` (n)` yourself rather than relying on provider behavior. On any failure, delete the pending row. At app start, sweep this app's stale `IS_PENDING=1` rows.
- **API 26-28:** `ACTION_CREATE_DOCUMENT` (SAF). Request **no** storage permissions. Fallback: keep the file app-private and share it.
- Share via `FileProvider`.

### 4.3 Ad-during-export state machine

**Principles**
1. **Render and ad run in parallel.** Neither waits on the other except at the final delivery gate.
2. **The export job is not owned by the Activity.** It is an expedited WorkManager job with a persisted Room record `(jobId, pageSnapshot, renderState, rewardGranted, adAttempts)`.
3. **Reward is a property of the job**, not the ad object, so retries never re-show an ad.
4. **The PDF is never lost.** It sits in app-private storage until delivered.

**UX:** tapping Export opens a sheet ("Watch a short ad to export free", "Remove ads"). This is the opt-in AdMob's rewarded policy expects. **Copy must not state an ad duration** (it varies), and must say that if no ad is available the PDF still exports.

**"Remove ads" entitlement:** Play Billing, one-time non-consumable (or subscription; see open decision O-2). On launch call `queryPurchasesAsync`, cache the entitlement locally with a last-verified timestamp so offline launches honor it for a bounded grace period, restore after reinstall via `queryPurchasesAsync`, acknowledge purchases within the required window, and handle pending purchases. `AdGate` returns `Unavailable(Entitled)` for entitled users, which flows through the same pass-through path. Confirming starts rendering immediately and shows the ad if `Ready`. If still `Loading`, wait up to ~3 s with a spinner while rendering proceeds. **Preload the ad when the user enters the page-review screen**, not at the export tap, and reload if stale (~1 hour expiry). Initialize the SDK off the main thread after UMP consent.

**Two orthogonal regions joined by a gate**

```kotlin
sealed interface RenderState {
  object Queued; data class Rendering(val done: Int, val total: Int)
  data class Done(val file: String); data class Failed(val cause: Throwable); object Cancelled
}
sealed interface AdState {
  object Idle; object Loading; object Ready; object Showing
  object Earned                       // reward callback fired, not yet dismissed
  data class Closed(val earned: Boolean)
  data class Unavailable(val reason: String)  // load fail, show fail, timeout
}
fun gate(r: RenderState, a: AdState, job: Job): Gate = when {
  a is Showing || a is Earned              -> Gate.Waiting  // full-screen ad owns the screen: NEVER navigate
  r is Failed                              -> Gate.Error(keepReward = job.rewardGranted)
  r is Done && (job.rewardGranted || a is Unavailable) -> Gate.Open
  r is Done && a is Closed && !a.earned    -> Gate.RetryOrPass
  else                                     -> Gate.Waiting
}
```

Implement as a **pure reducer** `reduce(state, event)`. Events: `ExportTapped`, `AdLoaded`, `AdLoadFailed`, `AdShown`, `RewardEarned`, `AdDismissed`, `AdShowFailed`, `RenderProgress`, `RenderDone`, `RenderFailed`, `UserCancelled`, `WatchdogFired`, `ProcessRestored`. Being pure, it is unit-testable with virtual time.

**Showing-state rules:** `RenderDone`, `RenderFailed`, and `WatchdogFired` that arrive while `Showing`/`Earned` are **recorded but produce no navigation**; they are applied only after dismissal (`Closed`). The watchdog is **paused while `Showing`** and replaced by a hard cap (e.g., 3 minutes) that only takes effect once the app resumes. Tests must cover: render completes mid-ad, render fails mid-ad, watchdog fires mid-ad, and reward-then-process-death.

**Edge cases (each needs a test)**

| Case | Behavior |
|---|---|
| Ad fails to load / no fill | After <= ~4 s, `Unavailable` and **pass through**. Never punish the user. Log a metric. |
| `onAdFailedToShowFullScreenContent` | Same as above. |
| Network drops mid-ad | SDK decides. Treat as show-failed (pass) or closed-without-reward. |
| Closed early (no reward) | `RetryOrPass`: "Watch again" or, after `maxAttempts` (default 2), allow delivery. Product-policy setting. |
| Ad finishes before render | Show "Finishing your PDF..." with progress. Deliver on `RenderDone`. |
| Render finishes before ad | Hold in staging; show the ad if not yet shown. PDF is safe on disk. |
| Reward vs dismissal | `onUserEarnedReward` fires **before** dismissal. Record it, **navigate only on dismissal** (Activity not resumed yet). |
| Rotation / Activity recreation | Keep the ad object in an app-scoped `AdManager`. Pass the Activity only at `show()`. Clear `FullScreenContentCallback` after dismissal to avoid leaks. |
| Process death during ad | Job state in Room. On restore, restart rendering (idempotent: `.part` + atomic rename) and treat the ad as `Unavailable(ProcessDeath)` -> pass. |
| Back / cancel during render | Confirmation dialog, then cancel worker and delete `.part`. Pages untouched. If the ad is showing it can't be cancelled; rendering simply continues. |
| Render fails after reward | `rewardGranted` persists; "Retry" doesn't re-show an ad. |
| Double-tap / duplicate export | Idempotency key = hash(page revisions + settings) reuses the running job. |
| Low storage | Pre-check ~1.5x estimated size; fail early with `StorageFull`. |
| SDK never calls back | Watchdog opens the gate after N seconds. **Invariant: every path reaches a terminal state within bounded time.** |

**Policy compliance:** disclose clearly that an ad is shown, never encourage clicks, use test ad unit IDs in debug, keep a visible "Remove ads" purchase as a no-ad path. Interstitial instead of rewarded works with the same machine ("dismissed" counts as satisfied).

---

## 5. Phase 2: PDF Tools

### 5.1 Architecture

Everything is a **list of `PageRef(sourceDoc, srcIndex, rotationDelta)`**, a non-destructive edit decision list:
- **Merge** = concatenate lists across documents.
- **Split** = partition one list.
- **Reorder / duplicate / delete / rotate** = list edits. Undo/redo is trivial.
- **New scans** are another source. "Add from scan project" opens a project picker, renders that project through the Phase 1 pipeline at the chosen preset into a **cache temp PDF**, and registers it as a source document tagged `provenance = ScanProject(id, revisions)`. Scanned and existing PDF pages can be mixed freely in one session. Temp PDFs are deleted when the session ends; if the project's revision changes mid-session, warn that the source is stale and offer to re-render. Whether Phase 2 operations show ads is open decision O-1.

On **Apply**, a compiler walks the list, calls PDFium page-import into a new document, sets `/Rotate`, and saves through a streaming write callback.

### 5.2 Library choice

| Option | Verdict |
|---|---|
| **PDFium** (prebuilt pdfium-binaries `.so` + thin JNI) | **Recommended.** BSD-style license, ~4-6 MB per ABI, lazy object loading, native page import and streaming save. Expose: load via fd, create new doc, import pages by index/range, set rotation, save-as-copy to fd, delete/move pages. |
| PdfBox-Android | Apache 2.0, pure Java, decent merger API. Use scratch-file memory mode for large files. Slower and heavier, port has been quiet. **Fallback.** |
| `android.graphics.pdf.PdfRenderer` | **Rendering only.** Thumbnails, serialized under a `Mutex` (one page open at a time). |
| iText / MuPDF | Avoid (AGPL) unless commercial licenses are bought. |

**PDFium fallback trigger (timeboxed).** The PDFium prebuilt must, for all supported ABIs, (1) load on API 26 and the latest API, (2) pass the 16 KB alignment check, and (3) pass the T-22 round-trip tests. If it does not after **3 distinct attempts** (different prebuilt source/version, or rebuilding with correct linker flags) or roughly **one working day**, switch to PdfBox-Android behind the same `:core:pdftools` interface and write an ADR. Do **not** build PDFium from source in the NDK unless the prebuilt route and PdfBox are both unacceptable.

### 5.3 Large-PDF handling

- Open sources via a **seekable file descriptor** (custom `FPDF_FILEACCESS` read callback). Never load the whole file into a `ByteArray`.
- **Thumbnails:** render lazily only for visible grid cells at ~200 px wide, with an LRU memory cache plus disk cache, cancel on scroll.
- Run Apply in WorkManager with progress. Write to temp, **verify** by reopening and counting pages, then copy to the destination.
- Limit render size for pages with giant MediaBoxes (don't allocate 5000x5000 bitmaps).

### 5.4 SAF and storage

- **Input:** `ACTION_OPEN_DOCUMENT` with `EXTRA_ALLOW_MULTIPLE`, `application/pdf`.
- **Output:** `ACTION_CREATE_DOCUMENT` for a single file, `ACTION_OPEN_DOCUMENT_TREE` for many split outputs.
- Never request `MANAGE_EXTERNAL_STORAGE`.
- `takePersistableUriPermission` only for "recent files", with LRU release (per-app limit).
- `openFileDescriptor` is seekable for local providers but **may be a pipe for cloud providers** (e.g., Drive). Probe with `lseek`; if it fails, copy to cache after a free-space check.

### 5.5 Edge cases

- **Encrypted PDFs:** prompt for password or fail with a clear message.
- **Metadata loss:** outlines, named destinations, form fields, attachments may not survive page import. Warn the user. **Digital signatures are invalidated** by any modification.
- **Page-range parsing:** `1-3, 5, 8-` with validation, dedup, out-of-range errors.
- **Split modes:** ranges, every N pages, each page, approximate max size (iterative build-and-measure).
- **Shared resources:** splitting duplicates shared fonts/images across outputs. Tell the user.
- **Naming:** `name_p1-3.pdf` with collision handling.
- **Corrupt / "PDF in name only" files:** fail gracefully.
- **Source changes mid-edit:** if size or modified time changes, warn and re-validate.
- **Reorder UI:** `LazyVerticalGrid` with drag-reorder, multi-select, duplicate/rotate/delete actions.

---

## 6. Task Breakdown with Acceptance Criteria

### M0: Spike & infrastructure (weeks 0-2)

- **T-01 Repo + CI.** Multi-module Gradle project per 2.2, Hilt, Compose, ktlint/detekt, GitHub Actions (or equivalent) running build + unit tests.
  AC: `./gradlew build test` is green in CI; `.gitattributes`, `docs/ENVIRONMENT.md`, `docs/PROGRESS.md`, and `docs/KNOWN_WARNINGS.md` exist.
- **T-02 Native build.** CMake/NDK build of trimmed static OpenCV (core, imgproc, imgcodecs) and a JNI smoke function.
  AC: ABI splits produce per-ABI libs; a script verifies **16 KB alignment** of every `.so` and fails CI otherwise; a native test target builds with ASan/HWASan and an RAII `Mat` wrapper has leak tests.
- **T-03 Synthetic curved-page generator + metrics harness.** A seeded, deterministic generator (a Python tool under `tools/synthgen/`, never in `src/main` or any shipped source set) renders text lines, grids, and gradients on a flat page, then applies a **known forward warp** (cylindrical, gutter curl, perspective) plus lighting gradients, shadows, noise, blur, cluttered backgrounds, and occluding "finger" blobs. It emits the image, the **ground-truth contour points**, and the **ground-truth backward mesh**. Generate ~200 images across difficulty tiers (mild / moderate / heavy curl) from committed seed configs, not committed binaries. An optional `testdata/real/` folder accepts real photos for manual evaluation but is never required by CI. Harness computes: baseline straightness (RMS px after dewarp, primary metric), mask IoU, control-point error, and OCR character error rate (only if Tesseract is available; otherwise skipped).
  AC: CI generates the dataset deterministically (same seed gives an identical hash); `./gradlew :core:imaging:evalSynthetic` (or a Python script) prints a metrics table broken out by tier.
- **T-04 Offline dewarp prototype.** Implement 3.1 (contour -> arc-length mesh -> strip remap) in C++ with a desktop or instrumented test entry point.
  AC: on the synthetic set (all tiers), mean RMS baseline straightness improves versus 4-corner homography; boundary arc-length spacing is uniform within 1%; peak native memory for a 12 MP page stays under a documented budget.

### M1: Core loop (weeks 2-5)

- **T-05 CameraX capture.** `UseCaseGroup` with shared `ViewPort`, 12 MP cap, EXIF normalization, tap-to-focus, torch.
  AC: capture stored in `filesDir`; orientation correct on rotation; `ImageProxy` always closed (verified by test/StrictMode); `CoordinateMapper` unit tests cover `rotationDegrees` 0/90/180/270, crop-rect differences, and aspect mismatches, and a debug overlay logs actual vs requested resolutions.
- **T-06 Project/page storage.** Room schema from 2.5, derived-artifact cache keyed by `(pageId, revision, filterHash)`, autosave.
  AC: kill the process mid-edit; relaunch restores pages and contours.
- **T-07 Manual 8-point editor.** Compose overlay, spline rendering, drag, insert/delete points, loupe, zoom/pan, undo/redo, pair-lock. Import photos (permanent feature, system photo picker).
  AC: handle touch targets >= 48 dp; contour persisted in normalized coordinates; UI tests for insert/delete/min-4 rule.
- **T-08 Live dewarp preview.** `drawVertices` + `BitmapShader` path with CPU fallback.
  AC: dragging a handle updates the flattened preview with no visible stutter on a mid-range device (record frame times).
- **T-09 Custom PDF writer.** Streaming image-PDF writer (no ads yet).
  AC: output opens in Chrome, Adobe, and `pdfinfo`/`qpdf --check`; memory stays constant across a 100-page export; JPEG bytes embedded unmodified.

### M2: Auto-detection and polish (weeks 5-8)

- **T-10 Classical detection (live + post-capture)** per 3.2 incl. snapping, confidence score, temporal smoothing, 8-point fallback.
  AC: on the synthetic set (and real set if present), report mask IoU and point error; corners are computed by fitted-edge intersection (4); every produced contour satisfies >= 4 points on top and bottom; low-confidence frames route to the editor with orange points.
- **T-11 Filters** per 4.1 with proxy preview and cached background map.
  AC: all five filters render in <= ~100 ms on a 1 MP proxy (record numbers); strip-wise export shows no seams (test with a synthetic gradient page).
- **T-12 Multi-page management.** Page strip, reorder, delete, per-page filter/crop re-run, carry-forward contour.
  AC: UI tests cover reorder/delete; edits keep the original untouched.
- **T-13 Auto-capture (deferrable)** (stability, sharpness, motion, page-change arming).
  AC: manual test video of a 20-page book scan; false-trigger rate documented.

- **T-13b M2 decision gate: curvature scope.** Run the harness on the heavy-curl tier. Record median and p90 residual straightness error at 200 DPI. If the median exceeds the agreed threshold (default 2 px), pull text-line refinement (3.5) into M3 as a Phase 1 task; otherwise ship it as a fast-follow.
  AC: result and decision recorded in `docs/adr/`.

### M3: Monetization & export (weeks 8-10)

- **T-14 AdGate interface + AdMob impl + FakeAdGate + UMP consent.**
  AC: debug builds use test IDs only; SDK init off the main thread; "Remove ads" entitlement query/cache/restore works offline and after reinstall (instrumented test with Play Billing test mode).
- **T-15 Export reducer.** Pure `reduce(state, event)` per 4.3.
  AC: unit tests with virtual time covering **every row** of the edge-case table; **property test**: any event sequence reaches a terminal state within the watchdog bound.
- **T-16 WorkManager export job.** Expedited job, Room-persisted `ExportJob`, idempotency key, `.part` + atomic rename, low-storage pre-check.
  AC: process-death test (`am kill` mid-export) resumes correctly without re-showing a rewarded ad.
- **T-17 Delivery.** MediaStore (API 29+) with collision handling and stale-pending cleanup, SAF `CREATE_DOCUMENT` (26-28, no storage permission), `FileProvider` share.
  AC: PDF visible in Files app; works on API 26, 29, and the latest API.
- **T-18 Export UX.** Opt-in sheet, progress, "Remove ads" entry point, retry/pass flows.
  AC: manual test script from the ad failure injection list passes (Section 7).

### M4: Hardening and Phase 1 launch (weeks 10-14; T-19 is a non-blocking fast-follow)

- **T-19 Segmentation model (fast-follow; does not block Phase 1 release).** Train/convert int8 model, LiteRT + GPU delegate with CPU fallback, plugged into detection.
  AC: mask IoU on the golden set beats the classical baseline; model <= ~3 MB.
- **T-20 Perf/low-RAM tuning.** Macrobenchmark, Perfetto traces, tests on 2-3 GB devices.
  AC: a 50-page export completes without OOM on a low-RAM device; budgets documented per device tier.
- **T-21 Closed beta + crash/analytics** (consent-aware). Release checklist.

### M5-M6: Phase 2 PDF tools (weeks 14-19)

- **T-22 PDFium JNI** (~10 functions, wrapped behind `:core:pdftools`): load via fd, create doc, import pages, set rotation, save to fd, delete/move. Follow the **timeboxed fallback trigger in 5.2**.
  AC: round-trip tests on a corpus (incl. encrypted, corrupt, 1000+ page files).
- **T-23 SAF flows** with `lseek` probe and cache fallback.
  AC: tested with local, Downloads, and a cloud provider.
- **T-24 Merge and split** (ranges, every N, each page, max size) with page-range parser.
  AC: parser unit tests (`1-3, 5, 8-`, dedupe, out-of-range); output page counts verified by reopening.
- **T-25 Reorganize UI.** Thumbnail grid with lazy rendering, drag-reorder, multi-select, rotate/duplicate/delete, undo/redo, edit-decision-list compiler in WorkManager.
  AC: 500-page PDF reorganize stays within memory budget; verify-by-reopen before delivery.

---

## 7. Testing Strategy

- **Lighting:** warm 2700K, fluorescent flicker (banding), hard sun shadows, dim light with torch glare on glossy pages.
- **Geometry:** tilt 0-35 degrees, thick textbooks, 800-page manuals, magazines, spiral-bound, page-edge curl.
- **Backgrounds:** white page on white desk, patterned cloth, hands in frame.
- **Content:** text-only, images, tables, non-Latin and right-to-left scripts (Arabic/Urdu, CJK).
- **Quality metrics:** baseline straightness (RMS px), **OCR CER before/after**, mask IoU, control-point error.
- **Performance and memory:** Macrobenchmark, Perfetto, low-RAM devices (2-3 GB, Android Go), `adb shell am send-trim-memory`, "Don't keep activities", `am kill` for process death, LeakCanary, StrictMode, `dumpsys meminfo` during 50-page exports.
- **Camera fragmentation:** at least Samsung, Xiaomi/Redmi, OPPO/Realme, Transsion devices (close-focus behavior varies by OEM).
- **Ad failure injection (via `FakeAdGate`):** no fill, load timeout, show failure, early close, airplane-mode toggle mid-ad, rotation, process death mid-ad, render failure after reward.

---

## 8. Risks and Mitigations

| Risk | Mitigation |
|---|---|
| Auto-detection fails in clutter / low contrast | ML segmentation (M4), confidence gating, default 8-point fallback, editor always one tap away |
| Residual text bowing on heavy curvature / perspective | Text-line refinement, aspect override, optional ML dewarp beta |
| OOM and slowness on low-end devices | Native Mats, 12 MP cap, strip processing, sequential pages, budgets per device tier |
| CameraX and OEM focus quirks | Tap-to-focus, torch control, sharpness gate with "retake?" prompt, device test matrix |
| Ad policy, low fill, backlash in low-CPM regions | Explicit opt-in, no-punish pass-through, "Remove ads" IAP, mediation later |
| Process death and background limits | Persisted jobs, idempotent renders, expedited WorkManager with quota fallback |
| PDF library license or size | PDFium (BSD) + custom writer; avoid AGPL |
| SAF provider quirks (non-seekable cloud URIs) | `lseek` probe, cache-copy fallback with free-space check |
| 16 KB page-size and target-API compliance | NDK r28+, CI check that every shipped `.so` is aligned |
| PDFium JNI maintenance burden | Keep surface to ~10 functions, wrap behind `:core:pdftools`, PdfBox-Android as drop-in fallback |

---

## 9. Roadmap and Sequencing

Week counts assume 2-3 engineers. A **solo developer or autonomous agent should treat the order as binding, not the weeks** (expect longer). **Ship-first path:** M0, M1, M2 (classical detection only), M3, then the T-20/T-21 parts of M4 gives a releasable Phase 1. **Fast-follow, non-blocking:** T-19 segmentation model, text-line refinement (unless promoted by T-13b), ML dewarp beta, spread mode, auto-capture (T-13), and CCITT G4 output.

| Milestone | Weeks | Deliverable |
|---|---|---|
| **M0** Spike | 0-2 | Golden dataset, offline dewarp prototype, metrics harness, CI with native builds, 16 KB alignment check |
| **M1** Core loop | 2-5 | CameraX capture, storage, manual 8-point editor with mesh dewarp, custom PDF writer (no ads) |
| **M2** Auto + polish | 5-8 | Classical auto-detection with live overlay, filters, multi-page management, loupe polish |
| **M3** Monetization | 8-10 | Ad gate + state machine, WorkManager export, MediaStore/SAF delivery, Play internal test |
| **M4** Hardening | 10-12 | Segmentation model, perf/low-RAM tuning, closed beta, **Phase 1 launch ~weeks 12-14** |
| **M5** PDF core | 14-16 | PDFium JNI, SAF flows, merge and split |
| **M6** Reorganize | 16-19 | Thumbnail grid, large-file hardening, **Phase 2 release** |

---

## 10. Definition of Done (whole project)

- Phase 1: capture -> 8-point contour (auto or manual) -> dewarp -> filter -> multi-page PDF export with opt-in rewarded ad, verified against every ad edge case, with no OOM on a low-RAM test device.
- Phase 2: split, merge, and reorganize work on-device through SAF on large PDFs, verified by reopen.
- All ACs in Section 6 satisfied and logged in `docs/PROGRESS.md`; ADRs written for every deviation from this spec.
- CI enforces: build, unit tests, reducer property tests, 16 KB `.so` alignment, no AGPL dependencies.

## 11. Suggested First Prompt for the Agent

> Read `CURVED_SCANNER_AGENT_SPEC.md`. Start with milestone M0. Create the repo skeleton (T-01), then proceed through T-02 to T-04 in order. After each task, verify its acceptance criteria, update `docs/PROGRESS.md`, and commit. Write an ADR for any deviation. Do not begin M1 until all M0 acceptance criteria pass.

---

## 12. Open Product Decisions and Revision Log

### Open decisions (agent: implement behind a config flag, default shown, and flag in `docs/PROGRESS.md`)

- **O-1 Ads in Phase 2:** default = **no ads** for split/merge/reorganize; the rewarded flow applies to scan export only.
- **O-2 "Remove ads" model:** default = one-time non-consumable purchase.
- **O-3 Offline entitlement grace period:** default = 14 days since last successful verification.
- **O-4 Early-close policy:** default = `maxAttempts = 2`, then deliver the PDF.

### Revision log (v2)

- Coons patch now reparameterizes all four edges by arc length (ruled-only mode is a special case).
- MVP curvature scope made explicit, with an M2 decision gate for text-line refinement.
- Detection computes corners by fitted-edge intersection and guarantees >= 4 points on top and bottom.
- Levels computed once per page; size-cap loop uses up-front calibration and re-run from the original (no lossy or huge intermediates).
- `CoordinateMapper` and 4:3 analysis added for CameraX/OEM variance; RAII and ASan requirements added for native code.
- SAF `CREATE_DOCUMENT` on API 26-28 (no legacy permission); MediaStore collision and stale-pending handling.
- **Gate bug fixed:** the gate could open while the ad was still `Showing`/`Earned`; it now always waits, and watchdog/render events are deferred until dismissal.
- "Remove ads" entitlement lifecycle specified; ad copy must not state a duration.
- Phase 2 scan-project import and a timeboxed PDFium-to-PdfBox fallback trigger specified.
- Synthetic generator replaces the assumed 300-image real dataset; sequencing guidance added for solo/agent execution.
