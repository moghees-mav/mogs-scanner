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
  spec prescribes this and it is what makes strips cheap. The parity test therefore samples the
  exact Coons map `S(u,v)` on the fixture's 33x45 `(u,v)` grid (not the 40x56 coarse nodes, and
  not the bilinear per-pixel map) and compares the rendered image separately; the coarse-mesh
  interpolation error itself is measured by the T-04b hardening test (amendment 2026-12-04, B1).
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
  editor's job, T-07).
- JNI surface is narrow: create/free handle, output size, sample boundary (test), sample map
  (test), dewarp file -> file. Pixels never cross JNI: the file path in, file path out form keeps
  the source and destination in native `cv::Mat`s and uses `cv::imread`/`cv::imwrite`. `Bitmap`
  hand-off for the editor preview arrives with T-07/T-08, not here.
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

## Amendment 2026-12-04 - T-04b dewarp hardening (protocols frozen before measurement)

- Slice: T-04b (`slice/T-04b-dewarp-hardening`), an independent review of this ADR and
  `dewarp.cpp`.
- Status: accepted. The protocols in sections A1/B1 below are fixed before any new number is
  produced. The T-03 generator, the T-03 metric, and the T-03 baselines are **not** changed; the
  default 40x56 coarse mesh is **not** changed by this slice.
- Scope guard: no detection, filter, or UI code is touched. This is dewarp math, validation, JNI
  safety, and measurement only.

### A1. Geometric-fidelity metric (new primary diagnostic; frozen here)

Straightness is invariant to anisotropic scaling. A page stretched or compressed along one axis
still has straight text lines, so the old metric cannot see the failure that arc-length
reparameterization exists to prevent. Add a fidelity metric that compares predicted flat
coordinates against the known flat grid.

Protocol, per sample:

1. Take the GT backward mesh `flat_to_image` on its 65x65 grid. The GT flat coordinates are the
   known grid `g_ij = (j*(flat_w-1)/64, i*(flat_h-1)/64)`; the GT image points are
   `M_ij = flat_to_image[i, j]`.
2. Invert the dewarp map at every `M_ij` with the existing Newton inversion (20 iterations,
   central differences with one-sided differences on the clamped boundary). The initial guess is
   the exact grid coordinate of the point, `(u, v) = (j/64, i/64)`, not the nearest-node search
   used by the straightness path. Predicted flat coordinates are
   `p_ij = (u*(flat_w-1), v*(flat_h-1))`. Interior points must reach `< 1e-6` image px. A GT
   boundary point can sit outside the spline patch (the 9-point spline boundary is not the
   analytic GT border, and jitter moves it); such a point is kept at its clamped best fit rather
   than dropped, because dropping it would change the metric. The measured maximum residual is
   reported with the results so the clamp cannot be mistaken for exact inversion.
3. Fit the best global anisotropic scale plus translation, separately per axis:
   `p ~ (sx*gx + tx, sy*gy + ty)` by ordinary least squares. Report:
   - RMS residual `sqrt(mean(|p - (sx*gx+tx, sy*gy+ty)|^2))`, in flat px;
   - fitted aspect ratio `sx/sy` (ideal 1.0);
   - the coefficient of variation of the local horizontal scale: for each mesh cell
     `r_ij = (p_x[i,j+1] - p_x[i,j]) / (g_x[j+1] - g_x[j])` (the GT horizontal step is uniform),
     `CV = std(r)/mean(r)` over all 65x64 horizontal cell edges (ideal 0).
4. Run the same three numbers for the 4-corner homography baseline on the same `M_ij`: the GT
   homography for clean input, and the homography rebuilt from the jittered corners for jittered
   input (the same fair-baseline rule as section 8 of this ADR).
5. Run for clean and jittered contours on all 200 samples and report per tier and overall.

Interpretation rule: the heavy-tier fidelity results are reported plainly with numbers, including
any strong compression near the gutter. They are an input to the T-13b decision, not a target to
tune. Nothing in the generator, metric, or baseline is adjusted after seeing them.

### B1. Mesh-interpolation error (frozen here)

The shipped renderer draws from a bilinear interpolation of the 40x56 coarse mesh, while the
existing parity test compares the exact `Map::eval`. Measure that difference directly.

Protocol:

- For every output pixel `(x, y)` of the map's own output size, with `u = x/(W-1)` and
  `v = y/(H-1)`: `exact = Map::eval(u, v)`, `bilinear` = the value the strip renderer writes into
  its `CV_32FC2` map from the same 40x56 node array, and
  `d = ||bilinear - exact||` in source px.
- Report max and p99.9 (nearest-rank at 99.9%, 1e-4 px histogram bins).
- Configurations: the five parity fixtures at AUTO; the five fixtures at A4@200; and a sample of
  ten heavy-tier contours (dataset sample ids) at AUTO and A4@200 in the Python reference. The
  native instrumented test covers the five fixtures at AUTO and the heavy fixtures at A4@200.
- Target: p99.9 **< 0.25 px**. If exceeded, STOP and report the numbers with options (denser mesh,
  adaptive density) and their time/memory cost. Do not change the default mesh without approval.

### C1. Validation changes (tests first)

1. **Chord-projection monotonicity.** Replace "strictly increasing in x" (top/bottom) and "in y"
   (left/right) with "strictly increasing when projected onto the edge's chord direction, first
   point to last point". This accepts pages rotated beyond 45 degrees. The 1e-6 duplicate guard
   stays: consecutive projected spacing must be `>= 1e-6` normalized.
2. **Fold-over check.** Compute the signed area of every coarse-mesh cell (39x55 cells from the
   40x56 nodes). Throw `DewarpError` if any cell has non-positive area; all cells must keep the
   same (positive) orientation. Expose `minCellAreaRatio()` = minimum cell area / mean cell area,
   so the editor (T-07) can warn on near-degenerate shapes without rejecting them.
3. **Side endpoints are never silently overwritten.** A supplied `left`/`right` endpoint must be
   within **1e-3 normalized** of its matching top/bottom corner; inside that tolerance it is
   snapped to the corner (the Coons corner-consistency condition), outside it `DewarpError` is
   thrown. This applies to `left[0]`/`top[0]`, `left[-1]`/`bottom[0]`, `right[0]`/`top[-1]`,
   `right[-1]`/`bottom[-1]`.

Tests: a contour rotated 60 degrees and one rotated 90 degrees are accepted; a self-looping edge
is rejected; a deliberately folded contour is rejected by the cell-area check; side endpoints
within and outside tolerance are both tested. Python and C++ must agree. The committed parity
fixtures are regenerated only if one of these changes alters a valid fixture's map.

### D1. JNI exception mapping (frozen here)

Every JNI entry point in `:core:imaging` (`dewarp_jni.cpp` and `mogs_jni.cpp`) catches:

- `DewarpError` / `std::invalid_argument` -> `java.lang.IllegalArgumentException`;
- any other `std::exception` -> `java.lang.RuntimeException`;
- `...` -> `java.lang.RuntimeException`.

No C++ exception may cross into the JVM. Null handles keep the existing
`IllegalStateException` contract. Instrumented tests pass invalid contours (too few points,
non-monotonic/looping, folded, non-finite coordinates, bad image size) and assert a Kotlin
exception is thrown and a subsequent native call still succeeds.

### E1. Pixel-centre convention: analysis result (no change)

The review proposed that `x_px = nx * W` is edge-based (pixel `i` spans `[i, i+1)`) while
`cv::remap` uses index coordinates (pixel `i`'s centre at `i`), which would be a systematic
half-pixel shift. That premise does not hold for this codebase, and the fix is deliberately **not**
applied:

- T-03 defines the normalized contour by dividing the generator's projected **index** coordinate
  by `W` (`warp.py::_normalised`: `u / image_width`). So `nx * W` recovers that index coordinate
  exactly; it is not an edge coordinate. The GT mesh is likewise built on index grids
  (`linspace(0, flat_width-1, 65)` and `linspace(0, flat_height-1, 65)`) and projects flat pixel
  centres to image pixel centres.
- `cv2.remap` in the generator consumes those same index coordinates (`warp.py::invert_map` builds
  `map_x/map_y` from `np.arange(w)` and `np.arange(h)`). Reference and native therefore sample the
  same index coordinate that the GT calls `nx*W`.
- The output side is index-based too: output pixel `x` uses `u = x/(W-1)`, so the first and last
  output pixels map to the first and last contour positions. This is what makes the flat-page test
  an exact integer crop (`DewarpMap` with `x in [10, 190]` yields `181 = 190-10+1` columns and
  output pixel `x` reads source pixel `10+x`).
- Applying `nx*W - 0.5` would therefore introduce a real half-pixel shift relative to the GT and
  would break the exact flat-page crop; it would not remove one.

Consequence: Python and C++ keep `nx*W`; the fixtures are not regenerated for this item; the
existing flat-page exact-crop tests stay as the guard for the convention. This section is the
precise "why" record the review asked for.

### F1. Documentation reconciliation

- Section 6 of this ADR said the parity test compares "the coarse mesh nodes directly"; section 10
  said the map is sampled on a 33x45 grid of `S`. The tests sample the exact `S(u,v)` on the
  33x45 `(u,v)` grid stored in the fixture (`sampleMap`), not the 40x56 coarse nodes. Section 6 is
  corrected to say that.
- The manual editor is **T-07** (spec 6, M1); this ADR's section 9 referred to T-10. Corrected.

### Protocol provenance (recorded for honesty)

A1/B1 were written before the first run. Two implementation clarifications were made after the
first A1 run and **before interpreting its numbers**: (a) boundary-ring points that cannot be
inverted exactly are kept at their clamped prediction instead of being declared sample failures
(dropping them would change the metric; the residual is reported), and (b) converged Newton
points are dropped from the active set for runtime, with the aggregate numbers reproducing the
full-iteration run to better than 1e-9. Neither changes the metric definition, the fit, or the B1
measurement. The numbers below are the re-run after these clarifications; the pre-clarification
aggregate table was identical at the reported precision.

### A1 measured results (200 samples, clean and jittered)

Straightness is unchanged from the T-04 record (clean 0.029 / 0.150 / 0.558 / 0.247, jittered
0.819 / 0.882 / 1.218 / 0.973), as expected: this amendment adds a diagnostic, it does not tune
the old metric. The A1 numbers are new and are reported as measured. `rms` is flat px; `asp` is
`sx/sy`; `hcv` is the local horizontal-scale coefficient of variation.

Clean contour:

| tier | n | dewarp rms | asp | hcv | homography rms | asp | hcv |
|---|---:|---:|---:|---:|---:|---:|---:|
| mild | 66 | 6.817 | 1.0062 | 0.0649 | 3.398 | 0.9978 | 0.0368 |
| moderate | 67 | 15.673 | 1.0116 | 0.1501 | 10.267 | 0.9965 | 0.1064 |
| heavy | 67 | 29.626 | 1.0193 | 0.2998 | 29.442 | 0.9966 | 0.2904 |
| overall | 200 | 17.425 | 1.0124 | 0.1721 | 14.424 | 0.9970 | 0.1451 |

Jittered contour (same sigma 1.5 px model):

| tier | n | dewarp rms | asp | hcv | homography rms | asp | hcv |
|---|---:|---:|---:|---:|---:|---:|---:|
| mild | 66 | 6.990 | 1.0059 | 0.0680 | 3.512 | 0.9976 | 0.0368 |
| moderate | 67 | 15.730 | 1.0117 | 0.1527 | 10.344 | 0.9970 | 0.1067 |
| heavy | 67 | 29.708 | 1.0189 | 0.3039 | 29.473 | 0.9958 | 0.2904 |
| overall | 200 | 17.529 | 1.0122 | 0.1754 | 14.498 | 0.9968 | 0.1452 |

Inversion residual, reported because all GT mesh points are used: every non-converged point is on
the **boundary ring** of the 65x65 GT mesh. Interior points invert to 8.1e-13 px in the worst
sample; the clean worst boundary residual is 9.81 px (`0150_heavy`) and the jittered worst is
19.17 px (`0171_heavy`, bottom edge). That is expected: the dewarp boundary is the 9-point spline
through the contour, while the GT mesh border is the analytic projection (and the jittered contour
is moved by up to a few px). Those boundary points are kept at their clamped prediction rather
than dropped, so the A1 RMS in the tables above includes the boundary ring; no point was removed
and no threshold was relaxed to improve the table. The interior stretch signal (the thing A1 was
added for) is unaffected by the clamp.

Runtime note: the inversion keeps the 20-iteration cap but drops points that have converged
(`< 1e-9` image px) from the active set; boundary points keep the full budget. This is a runtime
optimization only: the A1 aggregate numbers reproduce the original 20-iteration-for-all run to
better than 1e-9, and it keeps the full 200-sample evaluation practical in CI (~12 min
single-process here, down from ~100 min).

Honest reading, not tuned: the dewarp is **worse than the 4-corner homography on geometric
fidelity** in every tier (overall 17.4 vs 14.4 flat px clean), and on heavy it is at parity
(29.6 vs 29.4) while being dramatically better on straightness (0.558 vs 8.044). The fitted aspect
is close to 1 but systematically above it (heavy 1.0193 clean), i.e. a ~2% horizontal stretch in
the flat prediction, and the local horizontal scale is strongly non-uniform on heavy
(hcv 0.2998). This is the failure mode the old metric cannot see: text lines are straight, but the
flat-coordinate mapping is compressed/stretched across the page. These numbers are the T-13b input
the review asked for; no generator, metric, or baseline was adjusted. The straightness wins in
section 8 remain true, but they must not be read as geometric fidelity.

### B1 measured results (target p99.9 < 0.25 px)

Python reference measurement (`tools/dewarp_ref/measure_mesh_error.py`, 30 rows: 5 fixtures at
AUTO and A4@200, 10 heavy dataset samples at AUTO and A4@200). The five committed fixtures **pass**
both configurations; the full-resolution heavy sample **does not**:

| configuration | range of p99.9 px | worst row |
|---|---:|---|
| 5 fixtures, AUTO | 0.0044 - 0.1071 | heavy_clean 0.1071 |
| 5 fixtures, A4@200 | 0.0044 - 0.1068 | heavy_clean 0.1068 |
| 10 heavy samples, AUTO | 0.0881 - 0.5742 | 0138_heavy 0.5742 |
| 10 heavy samples, A4@200 | 0.0881 - 0.5742 | 0138_heavy 0.5742 |

Failing rows (8 of 30; each failing sample fails at both AUTO and A4@200): `0133_heavy`
(p99.9 0.2675 / 0.2671), `0137_heavy` (0.2801), `0138_heavy` (0.5742), `0139_heavy`
(0.2619 / 0.2617). `0140_heavy` is just under the target at 0.2400 / 0.2401. Max values reach
0.6617 px (`0138_heavy`). The native instrumented test covers the five fixtures at AUTO and the
two heavy fixtures at A4@200; it passes (`heavy_clean` 0.107 px).

**This is a STOP on the mesh target.** The default 40x56 mesh is not changed. Options, with cost:

1. **Denser fixed mesh, e.g. 64x90 nodes.** Node count 2,240 -> 5,760 (2.57x); coarse-map memory
   17,920 -> 46,080 bytes (+28,160 bytes, negligible against the 64 MiB budget); mesh build
   2,240 -> 5,760 exact Coons evaluations (still far below one strip's remap cost); strip-map fill
   and per-pixel memory are unchanged. Bilinear error scales ~h^2, so the worst 0.574 px is
   expected to fall to roughly 0.22 px; that is an estimate, not a measured result. It also
   changes the rendered pixels slightly, so the five parity fixtures would be regenerated.
2. **Adaptive density.** Refine only high-curvature/gutter cells (e.g. 40x56 base plus extra rows
   near the gutter). Node count and memory between the current and option 1, but it needs a
   per-map refinement pass and new mesh tests; no implementation or measured number exists yet.
3. Keep 40x56 and accept up to ~0.57 px on the heaviest contours. This is a product decision, not
   a code change.

No option is applied in T-04b; approval is required before changing the default mesh.

### C1/D1/E1/F1 verification

- **C1 chord-projection validation:** Python tests accept 60- and 90-degree rectangles and reject
  a self-looping edge; the C++ instrumented tests do the same through JNI.
- **C1 fold-over / min cell area:** the 200-sample evaluation constructed 400 maps (clean and
  jittered) with **0 fold rejections**. The smallest measured `minCellAreaRatio` was 0.126
  (`0171_heavy`, jittered); heavy-tier minimum 0.126, moderate 0.671, mild 0.893. The deliberately
  folded contour is rejected in both Python and C++.
- **C1 side endpoints:** within 1e-3 snaps and the map equals the corner; beyond 1e-3 throws in
  both implementations. The frozen jitter model now assigns the shared top/bottom corner value to
  the touching side endpoints before validation (same RNG draws and the same effective contour as
  the old silent snap). Evidence that the effective jitter did not change: the straightness table
  above reproduces the T-04 numbers exactly, and the five committed fixtures still reproduce
  without regeneration (the Python fixture test passes).
- **D1 JNI exception safety:** every entry point in `dewarp_jni.cpp` and `mogs_jni.cpp` now uses
  the shared `mogs/jni_util.h` translation. Instrumented tests pass invalid contours (too few,
  looping, folded, non-finite, bad image size), a bad aspect, a closed/null handle, an invalid
  `MatHolder` size, and a `std::length_error` from an absurd map sample; each throws the expected
  Kotlin exception and a following native call still succeeds. No C++ exception crosses the JVM.
- **E1:** no code change, for the reasons recorded above; the exact flat-page crop test still
  guards the convention.
- **F1:** the two parity descriptions now agree (exact `S` on a 33x45 `(u,v)` grid; rendered image
  separately), and the editor references are T-07.

### Gates measured for T-04b

```
Python dewarp tests: 36/36 OK
Gradle assembleDebug: OK | lint: 0 errors, 6 pre-existing version warnings | test: 1 JVM test OK
Instrumented :core:imaging: 20/20 OK (6 DewarpEngine + 10 hardening + 4 NativeImaging)
ASan bench: mogs_dewarp_bench_asan small exited 0 with no ASan report
16 KB check: 16/16 packaged .so files, ELF64 PT_LOAD alignment 0x4000
Bench (x86_64 emulator, idle): preview 235.7-271.1 ms/page, full 1029-1091 ms/page;
  declared buffers 49.09 MiB, RSS delta 49.9-50.2 MiB, heap end 0.01 MiB
```

Bench note, reported plainly: the T-04 record was preview 105.9 ms and full 420.9 ms per page on
this emulator; T-04b measures about 2.5x that with **unchanged memory**. The strip-map helper was
refactored to expose the exact per-pixel map for the B1 measurement, but its arithmetic is the same
and the per-strip column-cache recomputation is small; the cause of the timing delta is **not
established** (host/emulator state is a candidate). It is recorded as an open issue rather than
explained away, and no timing claim is made for a physical device.
