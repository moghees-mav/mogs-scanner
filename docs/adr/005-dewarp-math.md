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

- Coarse mesh: **80 columns x 112 rows** (i.e. 80 nodes across `u`, 112 across `v`; u is the
  horizontal/flat-x axis). Spec 3.3's "e.g. 40x56 nodes" is a floor, not a ceiling. Raised 2x per
  axis from 40x56 by the B1 decision in the 2026-12-04 amendment, after the mesh-interpolation
  target missed at 40x56; this ADR fixes the orientation so the Python and C++ meshes are the same
  array.
- Per-pixel map for output pixel `(x,y)`: `u = x/(W-1)`, `v = y/(H-1)`. The map is the **bilinear
  interpolation of the coarse mesh** at that `(u,v)`, not a fresh Coons evaluation per pixel. The
  spec prescribes this and it is what makes strips cheap. The parity test therefore samples the
  exact Coons map `S(u,v)` on the fixture's 33x45 `(u,v)` grid (not the 80x112 coarse nodes, and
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
| coarse map (`80*112*2*8`, one double per axis) | 143,360 |
| strip map, 256 rows (`256*1654*8`) | 3,387,392 |
| strip destination, 256 rows (`256*1654*3`) | 1,270,272 |
| **declared peak, buffers only** | **~52.4 MB** |

The original table counted 8 bytes per coarse node (`2*4`); both implementations keep two
doubles per node (numpy `float64` / `cv::Vec2d`, 16 bytes), so the row and total are corrected
here. The correction is 0.12 MB and does not change the 64 MiB budget conclusion.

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
  produced. The T-03 generator, the T-03 metric, and the T-03 baselines are **not** changed. The
  default 40x56 coarse mesh was **not** changed by the frozen protocol; it was changed afterwards
  by the separate, human-approved B1 decision recorded below, on the measured miss of the target.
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

The shipped renderer draws from a bilinear interpolation of the coarse mesh (40x56 when this
protocol was frozen), while the existing parity test compares the exact `Map::eval`. Measure that
difference directly.

Protocol:

- For every output pixel `(x, y)` of the map's own output size, with `u = x/(W-1)` and
  `v = y/(H-1)`: `exact = Map::eval(u, v)`, `bilinear` = the value the strip renderer writes into
  its `CV_32FC2` map from the same coarse node array, and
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
   then-default 40x56 nodes; 79x111 at the current 80x112 after the B1 decision). Throw
   `DewarpError` if any cell has non-positive area; all cells must keep the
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
  33x45 `(u,v)` grid stored in the fixture (`sampleMap`), not the coarse nodes. Section 6 is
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

The numbers below were re-run at the shipped 80x112 mesh after the B1 decision: the straightness
and A1 tables reproduce to the printed precision (200 samples, 0 failures), which is expected
because A1 uses the exact `S` and exact-grid Newton seeds, and the straightness nearest-node seed
only changes the starting point of a converged inversion.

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

**This was a STOP on the mesh target**, escalated for a decision; the human approved option 1 at
2x density and it is implemented under the B1 decision below. The default 40x56 mesh is not left
in place. Options that were presented, with cost:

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

### B1 decision (approved 2026-12-04): default coarse mesh 80 x 112

The human approved option 1 with a specific starting density: **2x the current density in each
axis**, i.e. **80 columns x 112 rows** (columns across `u`/flat-x, rows across `v`/flat-y; the
orientation convention of section 6 is unchanged). This replaces the 40x56 default in both
implementations. There is **one shared pair of constants per implementation** -
`COARSE_COLS`/`COARSE_ROWS` in `tools/dewarp_ref/reference_dewarp.py` and
`kCoarseCols`/`kCoarseRows` in `core/imaging/src/main/cpp/mogs/dewarp.h` - and every mesh build,
strip-map index, fold-check cell, test shape and bench memory line derives from them. No other
geometry constant changes.

Rationale:

- B1 measured p99.9 **0.5742 px** on the full-resolution heavy sample against the **0.25 px**
  target; the five small fixtures passed. The target is a per-pixel geometric error and is **not
  loosened**.
- Bilinear interpolation error of a smooth map scales roughly with the square of the cell size,
  `h^2`. Halving `h` in both axes should cut the error by about 4x, i.e. 0.5742 -> ~0.14 px, which
  meets the target with roughly 1.8x headroom. This is an estimate, not a result; the re-measured
  numbers below are authoritative.
- Cost is small and bounded: nodes 2,240 -> 8,960 (4x); coarse map 35,840 -> 143,360 bytes at
  16 bytes/node (+107,520 B, ~0.10 MiB, negligible against the 64 MiB budget in section 7); 8,960
  exact Coons evaluations per map instead of 2,240. Strip-map fill, per-pixel map memory, remap
  work and output sizes are unchanged.
- 2x is the smallest density the `h^2` estimate says should clear the target; 3x would add 2.25x
  more nodes for headroom the estimate does not require.

Escalation rule, fixed before re-measuring: if the 80x112 numbers still report p99.9 >= 0.25 px on
any row, the density is raised **once** to **120 x 168 (3x)** and re-measured. If that still
misses, work stops and the numbers are reported; no further increase and no target change happen
without a new approval.

Fixture consequence: the fixtures' **map** samples are unaffected because they store exact
`S(u,v)` on the 33x45 grid; the reference **rendered PNG** goes through the coarse-mesh strip map,
so its pixels change by the interpolation delta. Regeneration is decided by measuring that delta
against the section 10 tolerances, and the decision is recorded with the diff statistics.

Results of the 80x112 re-measurement, the bench, memory and parity are in the "B1 re-measurement"
subsection below and in `docs/PROGRESS.md`.

### B1 re-measurement at 80 x 112 (2026-12-04, after the decision)

Protocol unchanged: `tools/dewarp_ref/measure_mesh_error.py`, every output pixel, per-pixel
`||bilinear coarse-mesh map - exact Map::eval||` in source px, 30 rows (5 fixtures at AUTO and
A4@200, 10 heavy dataset samples at AUTO and A4@200), nearest-rank p99.9, 1e-4 px histogram bins.
The target is still **p99.9 < 0.25 px** and was not changed.

Summary, before -> after (p99.9 ranges over the rows in each group):

| configuration | before 40x56 p99.9 | after 80x112 p99.9 | before worst max | after worst max |
|---|---|---|---|---|
| 5 fixtures, AUTO | 0.0044 - 0.1071 | **0.0012 - 0.0263** | 0.1230 | **0.0309** |
| 5 fixtures, A4@200 | 0.0044 - 0.1068 | **0.0012 - 0.0258** | 0.1230 | **0.0328** |
| 10 heavy samples, AUTO | 0.0881 - 0.5742 | **0.0233 - 0.1359** | 0.6617 | **0.1625** |
| 10 heavy samples, A4@200 | 0.0881 - 0.5742 | **0.0234 - 0.1356** | 0.6616 | **0.1640** |

**Result: 0 of 30 rows fail at 80x112.** Worst row is `0138_heavy`: p99.9 0.5742 -> **0.1359**
(AUTO) / 0.1356 (A4@200), a 4.22x reduction (the `h^2` estimate predicted ~4x); its max is
0.6617 -> 0.1640, a 4.03x reduction. The target now has 1.84x headroom at the worst row. No 3x
escalation is needed, so the default stays **80x112**.

Per-sample p99.9 / max, after (px):

| fixture | AUTO p99.9 | AUTO max | A4@200 p99.9 | A4@200 max |
|---|---:|---:|---:|---:|
| mild_clean | 0.0012 | 0.0015 | 0.0012 | 0.0015 |
| moderate_clean | 0.0032 | 0.0040 | 0.0032 | 0.0042 |
| heavy_clean | 0.0263 | 0.0309 | 0.0258 | 0.0328 |
| moderate_jitter | 0.0095 | 0.0105 | 0.0096 | 0.0112 |
| heavy_jitter | 0.0201 | 0.0222 | 0.0204 | 0.0242 |

| heavy sample | AUTO p99.9 | AUTO max | A4@200 p99.9 | A4@200 max |
|---|---:|---:|---:|---:|
| 0133_heavy | 0.0640 | 0.0821 | 0.0645 | 0.0820 |
| 0134_heavy | 0.0584 | 0.0718 | 0.0582 | 0.0722 |
| 0135_heavy | 0.0320 | 0.0368 | 0.0319 | 0.0374 |
| 0136_heavy | 0.0512 | 0.0586 | 0.0513 | 0.0592 |
| 0137_heavy | 0.0758 | 0.0832 | 0.0757 | 0.0843 |
| 0138_heavy | 0.1359 | 0.1625 | 0.1356 | 0.1640 |
| 0139_heavy | 0.0694 | 0.0780 | 0.0693 | 0.0783 |
| 0140_heavy | 0.0607 | 0.0720 | 0.0604 | 0.0720 |
| 0141_heavy | 0.0233 | 0.0264 | 0.0234 | 0.0263 |
| 0142_heavy | 0.0418 | 0.0533 | 0.0428 | 0.0547 |

Native agreement: the instrumented B1 test (5 fixtures AUTO, `heavy_clean`/`heavy_jitter` at
A4@200) reports `heavy_clean` **0.0262** AUTO / **0.0257** A4@200 and `heavy_jitter` **0.0200** /
**0.0203**, i.e. within one 1e-4 px histogram bin of the Python values above. The pre-change
native run reported `heavy_clean` 0.1071 / 0.1068, matching the pre-change Python table.

Fixture regeneration: **done, and required in the sense that the oracle must match the shipped
mesh**. The fixture *map* samples (exact `S(u,v)` on the 33x45 grid) are unchanged -
`make_fixtures` regenerated only the five `*_expected.png` files and the PNG byte sizes in
`manifest.json`; no `*.json` map/contour value changed. Measured reference-output change at 80x112
vs the committed 40x56 PNGs: mean abs difference 0.0054 - 0.0545 grey levels, p99.9 2 - 4, max
4 - 15, fraction of channel samples above 8 grey levels 0 - 0.0062%. Those are inside the
section 10 tolerances, so the old fixtures would also have passed; they were regenerated so the
oracle is not silently a different mesh from the code under test.

Bench after the change (x86_64 emulator, idle, 3 repeats, min/median/max):

| measurement | preview 1000x1333 -> 899x1095 | full 3000x4000 -> A4@200 |
|---|---:|---:|
| page ms | 72.45 / 73.25 / 76.61 | 246.48 / 256.70 / 263.53 |
| mean strip ms | 11.52 / 11.68 / 12.26 | 22.76 / 23.89 / 24.09 |
| strip min-max ms | 3.37-3.62 / 14.38-15.45 | 3.10-4.22 / 27.90-29.92 |

Declared buffers **49.21 MiB** (source 34.33, output 11.07, strip map 3.23, last strip 0.44,
coarse mesh 0.14), process peak RSS delta **50.05 - 50.25 MiB**, bionic heap returns to
**0.01 MiB**. Budget 64 MiB: met with ~14.8 MiB headroom. These are emulator numbers, not device
numbers.

The 40x56 baseline re-run in the same session (before the change, same binary) was preview
54.41 / 93.40 / 98.16 ms and full 210.70 / 332.16 / 336.99 ms; see the bench-delta note at the end
of this amendment - the emulator's run-to-run spread is larger than the mesh change, so the two
sets are not a clean A/B.

### C1/D1/E1/F1 verification

- **C1 chord-projection validation:** Python tests accept 60- and 90-degree rectangles and reject
  a self-looping edge; the C++ instrumented tests do the same through JNI.
- **C1 fold-over / min cell area:** the 200-sample evaluation constructed 400 maps (clean and
  jittered) with **0 fold rejections** at 40x56, and the same check was re-run at the shipped
  **80x112** density: 400 maps, **0 fold rejections**. Smallest `minCellAreaRatio` at 80x112:
  **0.1185** (`0155_heavy`, jittered); heavy 0.1480 clean / 0.1185 jittered, moderate 0.6702 /
  0.6952, mild 0.9004 / 0.8920 (40x56 gave 0.126 / 0.671 / 0.893, so the denser mesh exposes no
  new fold and a similar near-degenerate minimum). The deliberately folded contour is rejected in
  both Python and C++.
- **C1 side endpoints:** within 1e-3 snaps and the map equals the corner; beyond 1e-3 throws in
  both implementations. The frozen jitter model now assigns the shared top/bottom corner value to
  the touching side endpoints before validation (same RNG draws and the same effective contour as
  the old silent snap). Evidence that the effective jitter did not change: the straightness table
  above reproduces the T-04 numbers exactly, and at that point the five committed fixtures still
  reproduced without regeneration (the Python fixture test passed). They were regenerated later
  **only** because the B1 mesh decision changes the reference render; only the `*_expected.png`
  files changed and the map JSON is byte-identical.
- **D1 JNI exception safety:** every entry point in `dewarp_jni.cpp` and `mogs_jni.cpp` now uses
  the shared `mogs/jni_util.h` translation. Instrumented tests pass invalid contours (too few,
  looping, folded, non-finite, bad image size), a bad aspect, a closed/null handle, an invalid
  `MatHolder` size, and a `std::length_error` from an absurd map sample; each throws the expected
  Kotlin exception and a following native call still succeeds. No C++ exception crosses the JVM.
- **E1:** no code change, for the reasons recorded above; the exact flat-page crop test still
  guards the convention.
- **F1:** the two parity descriptions now agree (exact `S` on a 33x45 `(u,v)` grid; rendered image
  separately), and the editor references are T-07. The mesh descriptions in section 6, the
  `reference_dewarp.py`/`dewarp.h` comments, `tools/dewarp_ref/README.md`, the B1 script docstring
  and the section 7 memory row now all state 80x112 and count coarse nodes at 16 bytes (two
  doubles), matching what the code allocates.

### Gates measured for T-04b

```
Python dewarp tests: 36/36 OK
Python B1 re-measurement: 30/30 rows pass at 80x112 (worst p99.9 0.1359 px, limit 0.25)
Gradle assembleDebug: OK | lint: 0 errors, 6 pre-existing version warnings | test: 1 JVM test OK
Instrumented :core:imaging: 20/20 OK (6 DewarpEngine + 10 hardening + 4 NativeImaging)
ASan bench: mogs_dewarp_bench_asan small exited 0 with no ASan report
16 KB check: 16/16 packaged .so files, ELF64 PT_LOAD alignment 0x4000
Bench (x86_64 emulator, idle, 3 repeats min/median/max):
  preview 72.45 / 73.25 / 76.61 ms/page; full 246.48 / 256.70 / 263.53 ms/page
  declared buffers 49.21 MiB; RSS delta 50.05-50.25 MiB; heap end 0.01 MiB
```

Bench-delta investigation (T-04 vs the first T-04b record), reported plainly:

| measurement | preview ms/page | full ms/page | declared / RSS |
|---|---:|---:|---|
| T-04 record (40x56) | 105.9 | 420.9 | 49.09 / 49.91 MiB |
| first T-04b record (40x56) | 235.7-271.1 | 1029-1091 | 49.09 / 49.9-50.2 MiB |
| same 40x56 binary re-run 3x now | 54.41 / 93.40 / 98.16 | 210.70 / 332.16 / 336.99 | 49.09 / 50.08-50.45 MiB |
| 80x112 final, 3x now | 72.45 / 73.25 / 76.61 | 246.48 / 256.70 / 263.53 | 49.21 / 50.05-50.25 MiB |

The same unmodified 40x56 binary now measures **faster than the T-04 record** in its best run
(and ~4-5x faster than the first T-04b record), with identical memory, so the 2.5x delta is not a
property of the code. The only timed-path code difference is hoisting two 1,654-entry column caches
out of the strip loop; recomputing them per strip costs about 16.5k divisions per page, well under
0.5 ms of a 300 ms page. Two deliberately started emulator CPU hogs produced 291.78 ms (still
inside the range), so 1 s is not plain CPU contention either. The emulator is a 2 GB
`Medium_Phone_API_36.1` instance reporting ~1.09 GB of swap in use with ~136 MB free; host/emulator
performance state is the consistent explanation. Conclusion: the 1029-1091 ms figure is an
unreproducible environment outlier, not a regression; T-04 and T-04b timings must not be compared
across emulator sessions. No code was changed to chase it. Detail in `docs/DEBUG_LOG.md`.
