# ADR 005 â€” Dewarp geometry: centripetal Catmull-Rom boundaries, arc-length Coons patch, strip remap

- Date: 2026-12-03
- Slice: T-04 (HIGH-RISK per AGENT_RULES 11 â€” this note is written **before** any code)
- Status: Accepted (design and math); measured results are recorded in `docs/PROGRESS.md`

## Context

T-04 must turn a `PageContour` (spec 3.1) into a flattened page at a chosen output size, in two
independent implementations that must agree:

1. a Python reference under `tools/dewarp_ref/` for evaluation against the T-03 synthetic set and
   its 4-corner homography baseline;
2. a native C++ implementation in `:core:imaging`, with JNI, a Kotlin API, strip-wise remapping,
   and instrumented parity tests.

The geometry is the subtle part: an "almost right" Coons patch still looks plausible. This ADR
fixes every convention that the two implementations must share, so that parity is a property of
the design rather than of careful copy-editing. It also fixes the evaluation metric before any
number is produced, so the T-04 result cannot be tuned after the fact.

## Decision

### 1. Coordinate conventions

- A contour point stores **normalized image coordinates** `(nx, ny) in [0,1]`, relative to the
  EXIF-corrected original. The same convention as the T-03 GT (`warp.py::_normalised`).
- Pixel coordinates used inside the algorithm are `(nx * W, ny * H)`, **not** `(nx * (W-1), ...)`.
  This matches the GT generator and the T-03 metrics (`metrics.py::contour_polygon`). It means
  `nx = 1` is one pixel past the last column, which is harmless: real page contours never touch the
  frame border, and the evaluation is defined against the same convention.
- `top` and `bottom` run left to right; `left` and `right` run top to bottom (as emitted by T-03,
  `warp.py::contour`). `top[0] = left[0] = P00`, `top[-1] = right[0] = P10`,
  `bottom[0] = left[-1] = P01`, `bottom[-1] = right[-1] = P11`.
- All geometry is computed in `double`; only the per-pixel map is `float32` (the type
  `cv::remap` needs).

### 2. Interpolating edge curves: centripetal Catmull-Rom

For edge points `p0..p(n-1)` (`n >= 4`):

- Phantom endpoints `p(-1) = 2*p0 - p1`, `p(n) = 2*p(n-1) - p(n-2)`. This gives a natural
  end tangent without inventing a parameter.
- Segment `i` (from `p(i)` to `p(i+1)`) uses `(p(i-1), p(i), p(i+1), p(i+2))` and chordal knots
  with `alpha = 0.5`:

  ```
  t0 = 0
  t1 = t0 + |p1 - p0|^0.5
  t2 = t1 + |p2 - p1|^0.5
  t3 = t2 + |p3 - p2|^0.5
  ```

  A zero chord is replaced by `1e-9` before the power (validation rejects duplicate points, so this
  is only a numerical guard).
- Barryâ€“Goldman form at `t in [t1, t2]`:

  ```
  A1 = ((t1-t)p0 + (t-t0)p1) / (t1-t0)
  A2 = ((t2-t)p1 + (t-t1)p2) / (t2-t1)
  A3 = ((t3-t)p2 + (t-t2)p3) / (t3-t2)
  B1 = ((t2-t)A1 + (t-t0)A2) / (t2-t0)
  B2 = ((t3-t)A2 + (t-t1)A3) / (t3-t1)
  C  = ((t2-t)B1 + (t-t1)B2) / (t2-t1)
  ```

- Global curve parameter `xi` is segment-uniform: `i = floor(xi*(n-1))`, `s = xi*(n-1) - i`
  (clamped at the ends), `t = t1 + s*(t2-t1)`. Segment-uniform (not chord-length) because the next
  step reparameterizes the whole curve by arc length anyway.

Why centripetal: interpolating (handles stay on the visible edge), no cusps or self-intersections
for uneven point spacing, no tension parameter to expose. `Interp.CENTRIPETAL_CATMULL_ROM` is the
only interpolation in this slice; any other enum value is rejected.

### 3. Arc-length reparameterization (all four boundaries)

For each boundary `C` (top, bottom, left, right):

- Dense sample count `N = 32*(n-1) + 1` at `xi_k = k/(N-1)`. (With the GT's 9 points that is 257
  samples per edge; with the minimum 4 points it is 97.)
- `s_k = sum_{j<k} |C(xi_{j+1}) - C(xi_j)|`, `L = s_{N-1}`. Segment lengths are true chords, so `L`
  is a slight under-estimate of arc length; it is the same under-estimate in both implementations
  and in the final map, so it cannot bias parity.
- Inverse table: for target `lambda in [0, L]`, binary search `k` with `s_k <= lambda <= s_{k+1}`,
  then linearly interpolate `xi(lambda) = xi_k + (lambda - s_k)/(s_{k+1} - s_k) * (xi_{k+1} - xi_k)`.
- The reparameterized curve is `C'(u) = C(xi(u*L))`, with `u in [0,1]`, endpoints preserved
  (`xi(0)=0`, `xi(L)=1`), so the Coons corner-consistency condition still holds.

Uniform boundary spacing is a **unit test**, not an assumption: sampling `C'` at 129 uniform `u`
and taking chord distances must give a coefficient of variation below 1%. The table density above
is what makes that true for the curls in the synthetic set; a test uses a half-circle to make the
error visible rather than hidden by a nearly straight edge.

### 4. Coons patch and ruled-only mode

With `T'(u)`, `B'(u)`, `L'(v)`, `R'(v)` arc-length parameterized and corners
`P00=T'(0)=L'(0)`, `P10=T'(1)=R'(0)`, `P01=B'(0)=L'(1)`, `P11=B'(1)=R'(1)`:

```
S(u,v) = (1-v)T'(u) + vB'(u) + (1-u)L'(v) + uR'(v)
       - [(1-u)(1-v)P00 + u(1-v)P10 + (1-u)v P01 + u v P11]
```

Boundary check: `S(u,0)=T'(u)`, `S(u,1)=B'(u)`, `S(0,v)=L'(v)`, `S(1,v)=R'(v)`.

**Ruled-only mode** (no side points): `S(u,v) = (1-v)T'(u) + vB'(u)`. This is exactly the Coons
formula when `L'`/`R'` are the straight corner-to-corner segments, because a straight line's
arc-length reparameterization is linear, so `(1-u)L'(v)+uR'(v)` equals the corner bilinear term
identically. The identity is a unit test on the map (`max |S_coons - S_ruled| < 1e-9 px`), not an
approximation.

This is a **developable/ruled-surface model**: it assumes the page bends like a generalized
cylinder and that straight rulings stay straight under perspective. It does not model radial or
shear distortion, which is why heavy gutter curl keeps a residual (spec 3.1 "honest limits").

### 5. Output size

Lengths are measured on the reparameterized image-space boundaries: `L_T, L_B, L_L, L_R` (pixels).
For a straight/no-side contour `L_L`/`L_R` are the corner-to-corner segment lengths.

- `W0 = round(max(L_T, L_B)) + 1`, `H0 = round(mean(L_L, L_R)) + 1`.
  The `+1` makes an undistorted rectangular page land on an exact pixel grid: with contour
  `x in [x0, x1]`, `L_T = x1 - x0`, and evaluating `u = x/(W0-1)` at integer output columns
  returns the integer source column `x0 + x` (needed for the "flat page unchanged" test).
- The rule above is `Aspect.AUTO` and `Aspect.ORIGINAL` (the measured lengths define the aspect).
- Paper overrides `A4` (210x297 mm), `LETTER` (215.9x279.4 mm), `A5` (148x210 mm) keep the measured
  long/short orientation, preserve `W0` as the short-side pixel count, and set
  `H0 = round(W0 * long_mm/short_mm)` for a portrait measurement (swap when the measurement is
  landscape). This is a display aspect choice, not a claim about physical size.
- When `targetDpi > 0` **and** a paper aspect is selected, the output is the paper's physical size
  at that DPI (`round(mm/25.4*dpi)`), i.e. A4@200 = **1654x2339**. `AUTO`/`ORIGINAL` ignore
  `targetDpi` (there is no physical size to scale to without camera intrinsics, which this offline
  prototype does not have; spec 3.1's homography/intrinsics estimate is a camera-slice concern).
- Guard rails: output width and height are clamped to `[2, 20000]` and the total pixel count to at
  most 80 MP; anything larger is rejected rather than allowed to allocate.

### 6. Coarse mesh, strips, remap

- Coarse mesh: **40 columns x 56 rows** (i.e. 40 nodes across `u`, 56 across `v`; u is the
  horizontal/flat-x axis). Spec 3.3 says "e.g. 40x56 nodes"; this ADR fixes the orientation so the
  Python and C++ meshes are the same array.
- Per-pixel map for output pixel `(x,y)`: `u = x/(W-1)`, `v = y/(H-1)`. The map is the **bilinear
  interpolation of the coarse mesh** at that `(u,v)`, not a fresh Coons evaluation per pixel. The
  spec prescribes this and it is what makes strips cheap; the parity test therefore compares the
  coarse mesh nodes directly (exact Coons evaluation) and the rendered image separately.
- Strip height: `stripRows` in `[64, 1024]`, default `256`, clamped so the last strip is the
  remainder. Per strip: allocate `CV_32FC2` `stripRows x W`, fill from the coarse mesh, `cv::remap`
  the source into a `stripRows x W` destination, copy into the output `cv::Mat`.
- Interpolation: `cv::INTER_LINEAR` by default (preview), `cv::INTER_CUBIC` optional (export).
  Border: `BORDER_REPLICATE` â€” a page edge sampled a fraction of a pixel outside the frame should
  repeat the edge pixel, not turn black. (The T-03 baseline uses `BORDER_CONSTANT` for the
  homography, but that is a different output shape; this is documented so parity tests agree.)
- At most one full-resolution source `cv::Mat` and one full-resolution output `cv::Mat` are alive;
  the strip map and strip destination are the only per-strip allocations and are freed at the end
  of each iteration. No `release()` on a throwing path: every buffer is a scoped `cv::Mat` and the
  strip workspace lives inside the loop body.

### 7. Memory budget (declared before measuring)

For 12 MP input (3000x4000, `CV_8UC3` = 36.0 MB) -> A4@200 DPI (1654x2339 output = 11.6 MB):

| buffer | bytes |
|---|---:|
| source `cv::Mat` | 36,000,000 |
| output `cv::Mat` | 11,607,858 |
| coarse map (`40*56*2*4`) | 17,920 |
| strip map, 256 rows (`256*1654*8`) | 3,387,392 |
| strip destination, 256 rows (`256*1654*3`) | 1,270,272 |
| **declared peak, buffers only** | **~52.3 MB** |

Budget: **<= 64 MiB** for tracked native buffers (the source and output are measured; allocator
and OpenCV overhead are reported separately). If the measured number exceeds it, the budget is not
edited to fit: the result is reported as a miss and the cause is recorded. Strips exist precisely
so the per-pixel `CV_32FC2` map is never full-page (a 1654x2339 map would be 31 MB alone).

### 8. Evaluation protocol (fixed before measuring)

Reuses the T-03 dataset and its GT mesh (`flat_to_image`), and the same text-line sampling as the
harness: for every GT text line with `x1-x0 >= 40`, sample 25 points across the flat line, map
them to image pixels with the bilinear GT mesh, then:

1. **Dewarp path:** invert the dewarp map `S` (2D Newton, numerical Jacobian, 20 iterations,
   damped half-step; initial guess from the nearest coarse-mesh node; residual must be `< 1e-6`
   image px or the sample is reported as a failure), obtaining `(u,v)`. The Jacobian is a central
   difference, with a one-sided difference at `u/v = 0` or `1`: the edge curves clamp their
   parameter, so a forward difference on the boundary would be identically zero and strand Newton
   there (see `docs/DEBUG_LOG.md`, T-04). Scale
   `(u*(flat_w-1), v*(flat_h-1))` -> flat-page pixels.
2. **Straightness:** RMS perpendicular distance of those 25 flat points from their total-least-
   squares line (`metrics.straightness_rms_px`), mean over lines, mean over images in the tier.
   This is exactly the T-03 baseline's metric and units, so the two tables are comparable.
3. **Scale note:** the metric measures the geometry map, not the resampled pixels. Resampling error
   is excluded deliberately: the baseline is also pure geometry, and a remap at 800x1000 would
   only add interpolation noise. The strip/remap pipeline is verified separately (flat page
   unchanged, parity with Python).

The evaluation runs twice per sample:

- **clean:** the GT contour points exactly as emitted;
- **jittered:** every point of all four edges moved by independent Gaussian noise, `sigma = 1.5`
  image px, i.e. `(1.5/W, 1.5/H)` in normalized units, from
  `numpy.random.Generator(PCG64(seed))` with `seed = int(SHA-256("dewarp-jitter:" + id)[:8], 16)`.
  No clamping, no smoothing, no retry. This models detector jitter, not a different page. The four
  corners are one physical point each: each corner is jittered once and the same value is used for
  its occurrence in both touching edges, so the Coons corner-consistency condition survives. Every
  other edge point is jittered independently.

The metric, the line filter, the tier aggregation, and the jitter model are frozen here. If the
numbers miss the targets, they are reported as they are; the only permitted follow-up is a new ADR
that explains the change and re-runs both baselines.

### 9. Native surface, RAII, and validation

`mogs::dewarp` (C++17, no new dependency, OpenCV core/imgproc only):

```cpp
enum class Aspect { kAuto, kA4, kLetter, kA5, kOriginal };
enum class Interp { kCentripetalCatmullRom };       // only value accepted
enum class Edge { kTop, kBottom, kLeft, kRight };

struct Point2d { double x, y; };
struct Contour {
  std::vector<Point2d> top, bottom;
  std::vector<Point2d> left, right;                 // empty => ruled-only (or straight sides)
};
struct ImageSize { int width, height; };
struct OutputSize { int width, height; };

// Throws std::invalid_argument on <4 top/bottom points, non-monotonic or duplicate points,
// empty side list when side points are supplied, or an output size outside the guard rails.
class Map {
 public:
  Map(const Contour&, ImageSize, Aspect, int target_dpi);
  Point2d eval(double u, double v) const;           // Coons, doubles
  Point2d evalCoarse(int col, int row) const;       // col in [0,40), row in [0,56)
  OutputSize output() const;
  Point2d boundarySample(Edge, double u) const;     // arc-length parameterized curve
  const Contour& contour() const;
};

// Converts normalized contour points once; owned map only by the caller (RAII).
std::unique_ptr<Map> makeMap(const Contour& normalized, ImageSize, Aspect, int target_dpi);

// Source and destination are caller-owned RAII Mats; no allocation escapes.
void dewarpStrips(const cv::Mat& source_bgr, cv::Mat& dest_bgr, const Map&, int strip_rows,
                  int interpolation);
```

- Validation is part of the map constructor so every entry point (JNI, native tests, benchmark)
  shares it. `left`/`right` may be absent (ruled-only) but may not be present-and-empty-as-a-mistake;
  when supplied they must each have `>= 2` points and be monotonic in `y`.
- Monotonic ordering: top/bottom strictly increasing in `x`; left/right strictly increasing in `y`;
  consecutive spacing `>= 1e-6` normalized. This is the spec 3.1 "enforce monotonic ordering"
  requirement, enforced at construction rather than during drag (drag-time enforcement is the
  editor's job, T-10).
- JNI surface is narrow: create/free handle, output size, sample boundary (test), sample map
  (test), dewarp file -> file. Pixels never cross JNI: the file path in, file path out form keeps
  the source and destination in native `cv::Mat`s and uses `cv::imread`/`cv::imwrite`. `Bitmap`
  hand-off for the editor arrives with T-10's preview path, not here.
- Kotlin API in `:core:imaging`: `DewarpEngine.create(...) -> DewarpSession` (`AutoCloseable`,
  `close()` frees the native handle exactly once; double close is a no-op). `PageContour` is added
  to `:core:model` exactly as spec 3.1 defines it, so detection/editor code can share it later;
  this slice only reads it.

### 10. Parity fixtures and tolerance

Python and C++ are independent implementations of this ADR. On-device parity is checked against
fixtures generated by the Python reference from five T-03 samples (mild, moderate, heavy, plus two
jittered). To keep the androidTest assets small, the fixture image is the sample downscaled to
320x400 (normalized contour unchanged); reference output and map are computed at that size.

- **Map parity:** `S(u,v)` sampled on a 33x45 grid (u,v uniform). Tolerance **1e-3 image px**
  maximum absolute difference. It should be far tighter (both use double and the same formulas);
  the tolerance covers only arc-length table accumulation order.
- **Image parity:** the full native output vs the decoded reference PNG at the same size: mean
  absolute difference **<= 1.0 grey level** and 99.9th percentile **<= 8** grey levels, with at
  most 0.05% of pixels above 8. (Exact equality is not required: `cv::remap` in the two OpenCV
  builds may differ in SIMD tails.)
- If the tolerance must be loosened, this ADR is amended with the measured distribution and the
  reason, before the test is changed.

### 11. Honest limits (to be confirmed by the numbers)

- Arc-length correspondence between top and bottom is exact only for an ideal cylinder viewed
  without perspective foreshortening; the measured residual on the moderate/heavy tiers is the
  T-13b decision input, not a bug to hide.
- Linear `v` interpolation under-corrects gutter curl that changes curvature across the page
  height. Higher-order `v` blending is out of MVP scope (spec 3.1, 3.5).
- The model cannot recover content folded behind the gutter or hidden by fingers.
- Timings and memory are emulator numbers (x86_64 Android 36 emulator), explicitly not device
  numbers; the spec's targets (30-60 ms / ~0.6-1 s) remain to be validated on a Helio G-class
  device.

## Consequences

- Two implementations exist for one slice. That is deliberate: the Python one is the oracle for
  the C++ one, and the C++ one is what ships. Any future change to the math must change both and
  keep the parity fixtures green.
- The evaluation is geometry-only. A future end-to-end metric that dewars the actual pixels and
  measures OCR lives in T-13b where the decision gate already needs it.
- The paper/DPI overrides are display/size plumbing, not a claim of metric accuracy; `AUTO` is
  what the synthetic evaluation exercises.
- Output sizes depend on the contour, so a jittered contour produces a slightly different output
  size than the clean one. That is correct behaviour (the page estimate changed) and is why the
  metric is computed in normalized flat coordinates, not in output pixels.

## Amendment 2026-12-03 â€” measured parity, memory, and timing (T-04)

Measured on the attached `emulator-5554` (Android 36, x86_64) and the 200-sample T-03 set. All
numbers are emulator numbers; no physical device was attached. Full tables are in
`docs/PROGRESS.md`.

- **Inversion**: maximum Newton residual over all 200 clean and 200 jittered samples **9.1e-13
  px**. The first run had 4.6 px on two heavy-tier points because of a boundary-degenerate
  Jacobian; the one-sided-difference fix is recorded in `docs/DEBUG_LOG.md`.
- **Parity, five fixtures** (`mild_clean`, `moderate_clean`, `heavy_clean`, `moderate_jitter`,
  `heavy_jitter`): map max absolute difference **2.6e-5 px** (limit 1e-3); output image mean
  absolute difference **<= 8.6e-5 grey levels**, 99.9th percentile **0**, no channel above 1 grey
  level (limits 1.0 / 8 / 0.05%). The tolerances in section 10 were not loosened; they have more
  than an order of magnitude of headroom.
- **Memory, 12 MP (3000x4000) -> A4@200 (1654x2339)**: tracked buffer total 49.09 MiB (source
  34.33, output 11.07, strip map 3.23, coarse map 0.02); process peak RSS delta **49.91 MiB**;
  bionic heap in-use returns to **0.01 MiB** after source/output are freed. Budget 64 MiB: met
  with ~14 MiB headroom.
- **Timing**: preview (1000x1333 -> 899x1095, AUTO, 5 strips) **105.9 ms/page**, 19.5 ms mean per
  strip; full (12 MP -> A4@200, 10 strips) **420.9 ms/page**, 41.0 ms mean per strip (min 7.2,
  max 67.8). These are emulator numbers and are **not** evidence for the spec 3.3 device targets.
- **ASan**: `mogs_dewarp_bench_asan` built and ran on the emulator with no report, exit 0. Leak
  evidence here is the heap returning to baseline; Android ASan did not print an LSan summary, so
  this ADR does not claim a LeakSanitizer result for the new code.
