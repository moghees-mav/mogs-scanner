# ADR 009 — Photo import and the manual contour editor (T-07a)

- Date: 2026-12-11
- Slice: `T-07a` (`slice/T-07a-import-editor`)
- Status: accepted; written before code as AGENT_RULES 3.2 requires
- Scope: permanent Photo Picker import; a new `:feature:editor` screen without loupe and without a
  live flattened preview (both T-07b); the three JNI review follow-ups approved for this slice.

## 1. Context

T-07 in the spec is "Manual 8-point editor": a Compose overlay, spline rendering, drag,
insert/delete, loupe, zoom/pan, undo/redo, pair-lock, with >= 48 dp touch targets, normalized
contours, and UI tests for insert/delete/min-4. The human split the slice so this part can be
verified first:

- **T-07a (this slice):** import photos (an approved permanent feature) + the editor with drag,
  insert/delete, zoom/pan, undo/redo, pair-lock, reset, carry-forward, page arrows, proxy display,
  autosave and native shape validation. No loupe and no live flattened preview.
- **T-07b (later):** the loupe, edge-snap assist and live dewarp preview (`drawVertices` /
  `BitmapShader`, CPU fallback), with its frame-time target.

The existing modules already provide the storage contract (`PageRepository`, `PageAutosave`), the
derived-artifact cache, the downsampled EXIF-correct thumbnail decode, and the native dewarp
boundary sampler and cell-area diagnostic.

## 2. Photo import

### 2.1 Picker and permissions

`PagesScreen` launches `ActivityResultContracts.PickMultipleVisualMedia` from a `rememberLauncher`.
The system Photo Picker returns content URIs and needs **no storage permission**; the app adds none
to any manifest. Multi-select is requested without an artificial limit. The activity-compose and
activity-result APIs are already present in the pinned Activity 1.8.0; no dependency version is
added.

### 2.2 Sequential pipeline, header sniffing, temporary files

For each URI, in order and in a ViewModel-scoped coroutine:

1. Copy the stream to `cacheDir/import-tmp/<uuid>.tmp` with `use {}`. This is the only place the
   original bytes are buffered on disk, and it lets the type reader work on a file without knowing
   the provider.
2. Read the first bytes of the **file** and decide the type from content, never from the display
   name or the provider MIME type:
   - JPEG: starts `FF D8 FF`; dimensions from a bounded SOF scan; EXIF orientation from the
     existing, tested `ExifOrientation` reader.
   - PNG: the 8-byte PNG signature; dimensions from IHDR.
   - HEIC/HEIF and WebP are recognised only to produce the exact product messages
     "not supported: HEIC/WebP in this version". Anything else, including a truncated JPEG whose
     SOF cannot be read, is "unreadable".
3. Decide:
   - JPEG with at most 12,000,000 pixels: move the temp file as-is into
     `filesDir/pages/<uuid>/original.jpg`. EXIF survives because the bytes are never decoded or
     re-encoded; the page rotation is the EXIF orientation.
   - JPEG over 12 MP, or PNG: call the new native normaliser to write the final
     `original.jpg` upright, orientation 1, quality 95, at most 12 MP, and create the page with
     rotation 0.
   - Anything else: delete the temp file and record a per-file rejection.
4. `addPage` creates the row (default 5-point contour, existing 8% inset behaviour). If that call
   fails after a page row with the same id already exists (the T-06 duplicate-path issue), the
   importer checks `getPage` and treats the existing row as success rather than inserting again or
   deleting the user's page. Any other failure deletes the new file and is reported.
5. The temp file is deleted in a `finally`; cancellation between files leaves already-created pages
   valid, and `finally` removes the in-flight temp.

The ViewModel owns an `ImportJob` with `cancel()`, exposes `Running(done, total, currentName)`, and
a terminal summary `Finished(added: Int, rejected: List<RejectedFile>)`. A cancel stops after the
current file, never rolls back successful pages.

### 2.3 Native normalisation

New C++ entry point in `:core:imaging` (`mogs::normalize` + JNI in `mogs_jni.cpp`):

```
normalizeFile(sourcePath, destinationPath, maxPixels, reducedFlag)
```

- `cv::imread` is called with `IMREAD_COLOR` and, for oversized JPEGs, the reduced-colour flag
  selected by the Kotlin caller from the **header-declared** size (2 for <= 24 MP, 4 for <= 96 MP,
  8 above). This keeps a 108 MP JPEG from ever allocating its full-res `cv::Mat`. `cv::imread`
  applies EXIF orientation, which is why the output is upright.
- After decode the image is resized down uniformly if it is still above `maxPixels`; the resize is
  skipped when the reduced decode already fits.
- The output is written with `cv::imwrite(..., {IMWRITE_JPEG_QUALITY, 95})`. OpenCV does not write
  an EXIF orientation tag, so the result is orientation 1 by construction; the test also checks it
  with the existing `ExifOrientation` reader.
- RAII only: `cv::Mat` values are scoped; no raw allocation and no path that can early-return past
  a release. The whole entry point is inside the shared `mogs::jni` try/catch.
- PNG uses the same function without a reduced flag. HEIC/WebP are rejected before this call (the
  trimmed OpenCV build deliberately has no WebP codec).

The 108 MP test generates a low-entropy JPEG in the test, so the file is small on disk while the
decoder still exercises the reduced path and the memory bound. A `Bitmap` is never used for it.

### 2.4 Startup temp sweep

`cacheDir/import-tmp/` is not user data. Startup storage maintenance clears the directory after the
existing orphan sweep. The cleaner is a `PageFileOps` operation, so tests can observe it with a fake
and the production root stays confined to `cacheDir`.

## 3. Editor module and screen

### 3.1 Module

`:feature:editor` gains Compose, lifecycle-viewmodel, `:data` (for `DerivedArtifactCache`; there is
no cache interface outside `:data` today) and keeps `:core:model` + `:core:imaging`. It has no Hilt
plugin: `:app` constructs the ViewModel with the existing Hilt entry points, exactly as it does for
Pages. No navigation library is added; the `:app` shell's `rememberSaveable` screen state gains an
`EDITOR` value carrying the selected page id.

### 3.2 Proxy

The editor's first frame is a ~2048 px long-side proxy. It is produced by the **existing**
`PageThumbnails.decode` path (bounds + `inSampleSize` + EXIF orientation), never by a full-res
decode, and then compressed to JPEG bytes and stored through `DerivedArtifactCache` as
`ArtifactKind.PROXY` with `filterHash = "original"` and the page's current revision.

- Cache hit: decode the cached file (still downsampled; it is already <= 2048).
- Cache miss or the file was deleted by the OS: the cache returns `null` / the decode fails, and
  the producer writes it again. A missing cache row is never an editor failure.
- Revision changes (a contour edit) invalidate older proxy rows through the existing cache
  invalidation. The proxy pixels do not depend on the contour, but `(pageId, revision)` is the
  requested key and keeping one revision's artifact per page is the cache's policy.
- Eviction under the 200 MB cap is the cache's LRU policy; a later open regenerates. Nothing in the
  editor holds a full-res bitmap.

### 3.3 Curves: one implementation, parity with the native sampler

The Canvas draws each top/bottom curve with a Kotlin implementation of ADR 005 section 2-3:

- phantom endpoints `p(-1) = 2p0 - p1`, `p(n) = 2p(n-1) - p(n-2)`;
- centripetal knots (`alpha = 0.5`), Barry-Goldman evaluation;
- dense sampling at `32*(n-1)+1` points, cumulative chord lengths, then the same linear inverse
  table used by `SplineCurve::eval`;
- 64 screen samples per edge, as spec 3.4 asks.

This is deliberately not a "visually close" Bezier. The instrumented parity test samples the Kotlin
curve at the same `u` values as `DewarpSession.sampleBoundary`, converts normalized points to proxy
pixels, and requires a maximum absolute difference **< 0.25 px** on the committed parity fixture
contours. The native sampler is used only as the oracle (test usage), never in the editor's draw
path. The JVM tests independently check the Kotlin spline's endpoints, arc-length spacing, and
handle interpolation, so a native/parity failure cannot be hidden by a shared mistake in the
fixture loader.

Straight left/right sides are drawn corner-to-corner; side interior points are not created by this
slice (the stored contour keeps `left`/`right` null, the existing ruled-only mode).

## 4. Pure editor logic

### 4.1 `EditorTransform`

Normalized screen space: the proxy image is fitted into the viewport with a uniform scale and
centred; `zoom` is in `[1, 8]`. The transform maps proxy pixels -> screen and back, and composes a
pan offset. Pan is clamped so the fitted image cannot be dragged entirely off-screen (at zoom 1 it
is immovable). The class has no Android/Compose type and is JVM-tested for round trips, zoom limits,
and pan clamping.

### 4.2 `ContourEditor`

State: `top`, `bottom` `List<PointF>`, selection, pair-lock, undo/redo stacks (max 50 entries).
Every point is normalized relative to the EXIF-corrected original and clamped to `[-0.10, 1.10]`.

- **One history step per completed gesture.** A drag snapshots once on down and commits on up; the
  per-frame moves do not push history. Insert, delete, reset and copy-outline each push one step.
- **Ordering and spacing during drag.** For top/bottom, the chord direction is first-to-last point.
  A moved point is projected onto that direction and clamped to the interval
  `[previous + 0.01*edgeLength, next - 0.01*edgeLength]`; this keeps strictly increasing order and
  >= 1% spacing without ever producing an invalid list or snapping after the fact. If the interval
  is empty the move is rejected (the point stays where it was).
- **Pair-lock.** The matching point is the same index on the other edge when both edges have the
  same count (the default, and the only state insert/delete maintain together); its x follows the
  dragged x and its y is unchanged. Its own ordering constraint is applied too; if both cannot be
  satisfied the drag is clamped to the tighter interval.
- **Corners.** The model keeps `left`/`right` null in this slice, so there is no side list to
  desynchronise. `top[0]`/`bottom[0]` and `top.last()`/`bottom.last()` remain the physical corners
  of their respective edges; pair-lock is what moves matching corners together.
- **Insert.** A tap is assigned to the nearest top/bottom edge polyline and inserted at the
  position that keeps chord order, with the same 1% spacing; rejected when > 64 points or when the
  tap is too close to an existing point.
- **Delete.** Long-press removes the point when the edge has more than the minimum 4; corners are
  deletable only down to 4 as well. Max is 64.
- **Undo/redo/reset.** Bounded at 50; reset restores the storage default 8% inset 5-point contour.
- **Copy outline from previous page** replaces the current contour with the previous page's
  contour, as one undoable step.

### 4.3 Persistence bounds (an ADR 008 amendment)

ADR 008 section 4.1 validated stored contour points inside `[0,1]`. T-07a allows a handle to be
dragged to `[-0.10, 1.10]`, so the stored-contour range is widened to those bounds (with the same
finite check and 256 KB parse cap). The default contour still uses 8% insets inside the real image,
and the reader/writer accept at most 64 points per edge, matching the new native/editor cap. This is
a data-format range change only, not a schema migration: the JSON version stays 1 and existing
points remain valid. Tests cover `-0.10` as accepted, `-0.11` as rejected, 64 as accepted and 65 as
rejected.

### 4.4 Validation after a gesture, not per frame

The ViewModel collects completed-gesture events, cancels the previous debounce job, waits 250 ms,
and runs `DewarpEngine.create` on `Dispatchers.Default` with the proxy dimensions. It closes the
session immediately. It never runs from a drag frame and never blocks the main thread. Results:

- `OK` — native map built, `minCellAreaRatio >= 0.1`;
- `TIGHT` — built but ratio `< 0.1`: "shape is very tight";
- `FOLDS` — `IllegalArgumentException` from native validation: "outline folds over; move a point".

Any other exception is reported as `FOLDS` with its message preserved in the ViewModel error state;
it is not swallowed. Each edit autosaves through the existing `PageAutosave` (debounced, flushed by
`MainActivity.onStop`), so the row's revision and contour are the persisted truth.

## 5. Interaction, accessibility, and rendering

- Handles are rendered at constant dp size on the Canvas, independent of zoom: corners squares,
  interior points circles. Each handle also has an invisible 48 dp touch/semantics target centred on
  its current screen position. The finger may be anywhere in that target; the drag moves the point
  by the drag delta from the grabbed position, so the point follows with the offset it was grabbed
  at.
- A one-finger drag on a handle edits; a one-finger tap on a curve inserts; a long-press on a handle
  deletes; two-finger `detectTransformGestures` pinch/pan updates `EditorTransform`. Zoom-to-fit
  resets it.
- Every handle target has a content description of the form "Top edge point 2 of 5", plus custom
  accessibility actions "Nudge left/right/up/down by 1 pixel". Nudges are one history step and are
  clamped by the same ordering rule. They use the proxy pixel size, which is the natural 1 px unit
  of the displayed image.
- Processing is disabled while an import is running only on the Pages screen (the picker cannot be
  launched twice); editor actions remain usable while validation is in flight because native calls
  are off the main thread.

## 6. Persistence and the T-06 duplicate-`addPage` issue

The editor loads the page once, then edits a `ContourEditor` snapshot. Completed gestures are
submitted to `PageAutosave`; `MainActivity.onStop` already flushes. Reopening the page (or process
death/relaunch) reads the row and restores the contour. The editor does not observe the row as the
source of truth while editing, so its own autosave cannot cause a feedback loop.

T-06 open issue 7: `addPage` aborts on a duplicate primary key for the same path. The import path
handles it explicitly by checking `getPage(pageId)` after such a failure and treating the existing
row as success. The editor never calls `addPage`; previous/next and copy-outline only read. This
does not change the repository's no-silent-overwrite contract.

## 7. JNI review follow-ups in scope (items 1-3 only)

1. `mogs::jni::throwJava` returns immediately if `env->ExceptionCheck()` is true, so it cannot
   clobber a pending Java exception. A debug-only JNI probe sets a pending exception and calls the
   helper, and the instrumented test asserts the original exception survives.
2. `computeOutputSize` validates `measured_width` / `measured_height` as doubles (finite,
   `<= kMaxOutputSide - 1`) **before** `pythonRound` or any `static_cast<int>`; invalid values throw
   `DewarpError` instead of invoking undefined behaviour. Python gets the same guard, with tests.
3. Maximum 64 points per edge (top/bottom and, when supplied, left/right) in C++ and Python
   validation, with tests at 64 and 65. Item 3 also caps the editor.

Items 4-7 (debug-only diagnostics, mesh caching, atomic session close, fold message wording) remain
in `docs/HUMAN_QUEUE.md` for a later C++ slice, as the human directed.

## 8. Verification plan

- JVM: sniffing/decision/summary, `EditorTransform`, `ContourEditor`, curve oracle; Python dewarp
  tests for the doubles guard and max points.
- Instrumented: native normalisation upright for EXIF 6/3/8; 108 MP synthetic no-OOM; picker
  registry with generated JPEG/PNG/garbage; curve parity on committed fixtures; Compose editor
  interactions (drag, insert/delete minimum, undo/redo, folded chip, constant handle size);
  process-death edit/restore.
- Gates: CI's `build test detekt lint --no-daemon --stacktrace`, OpenCV check, 16 KB check,
  instrumented suites with `ANDROID_SERIAL=emulator-5554`, emulator shut down afterwards.

## 9. Consequences and rejected alternatives

- Import is permanent product functionality, not a test harness; the picker is the only source of
  new pages besides capture.
- Rejected: decode-then-re-encode in Kotlin (would put a 12+ MP bitmap on the Java heap); trusting
  MIME/name for type detection (providers lie); copying over 12 MP JPEGs as-is (violates the memory
  cap and leaves non-upright orientation downstream); a second spline implementation for drawing
  that only "looks like" the native one (the parity test would be meaningless); holding the proxy as
  a full-res or unbounded bitmap (memory rules); running native validation per drag frame (jank and
  needless native work).
- Open: whether `:feature:editor` should gain a cache interface instead of depending on `:data`
  (deferred, not needed for this slice); T-07b's loupe and live preview.
