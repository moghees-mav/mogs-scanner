# ADR 006 — Geometric-fidelity analysis, metric validation, and candidate dewarp models

- Date: 2026-12-04
- Slice: T-04c (`slice/T-04c-fidelity-analysis`)
- Status: Proposed (protocol and decision rule frozen in this file **before** any measurement)
- Scope guard: **Python analysis and design only.** No C++, JNI, or Kotlin change; no generator
  change; no dataset regeneration. A port is a separate slice and needs human approval.

## 1. Context

T-04b's A1 metric (ADR 005 amendment) showed that the shipped dewarp **C0** — centripetal
Catmull-Rom boundaries, image-space arc-length reparameterisation, Coons patch, strip remap — is
**not better than the 4-corner homography on geometric fidelity**:

| tier | C0 RMS (flat px) | homography RMS | C0 aspect | homography aspect | C0 hcv | homography hcv |
|---|---:|---:|---:|---:|---:|---:|
| mild | 6.817 | 3.398 | 1.0062 | 0.9978 | 0.0649 | 0.0368 |
| moderate | 15.673 | 10.267 | 1.0116 | 0.9965 | 0.1501 | 0.1064 |
| heavy | 29.626 | 29.442 | 1.0193 | 0.9966 | 0.2998 | 0.2904 |
| overall | 17.425 | 14.424 | 1.0124 | 0.9970 | 0.1721 | 0.1451 |

(clean contour, from ADR 005; straightness is far better for C0: 0.029 / 0.150 / 0.558 vs
0.342 / 1.972 / 8.044.)

**Hypothesis (unverified at the time of writing).** C0 measures arc length in **image** space and
blends vertically with a linearly interpolated `v` in **image** space. Under a pinhole camera:

1. a 1D projective map takes equal page intervals to unequal image intervals, so an image-space
   arc-length fraction `u` is not the page fraction; the far side of the page is compressed →
   horizontal-scale error and biased aspect;
2. along a single ruling (a straight 3D line), the page fraction is **projective** in the image,
   not affine, so the linear `v` blend mis-places interior rows → vertical-scale error;
3. the heavy tier adds out-of-plane curl, whose depth variation is not recoverable from the
   contour at all; it is expected to remain after any correction.

T-04b's A1 numbers already contain one artefact that must be separated before interpreting
anything: points on the **boundary ring** of the 65x65 GT mesh cannot always be inverted (they can
lie outside the spline patch) and are kept at their clamped prediction, so part of the RMS is a
boundary effect rather than a field error.

This ADR fixes, before any new number is produced:

- the **decision rule** for adopting a candidate (§3);
- the **metric validation controls** that must pass first (§4);
- the **error-decomposition** protocol (§5) and the three addenda protocols (§6);
- the **candidate models and their math** (§7; C1 is fixed here, C2/C3 are added here **before**
  they are run);
- the **visual** and **reporting** protocols (§8, §9).

## 2. Metric definitions (restated so they cannot drift)

All numbers are computed exactly as in ADR 005 amendment A1 unless a variant is named explicitly.

- **A1 fidelity**, per sample: take the GT backward mesh `flat_to_image` on its 65x65 grid
  (`g_ij = (j*(flat_w-1)/64, i*(flat_h-1)/64)`, `M_ij = flat_to_image[i, j]`), invert the map at
  every `M_ij` with the reference Newton inverter seeded at the exact grid coordinate, and
  `p_ij = (u*(flat_w-1), v*(flat_h-1))`. Fit `p ~ (sx*gx + tx, sy*gy + ty)` per axis by OLS.
  Report, in flat px:
  - `rms` = `sqrt(mean(|p - fit|^2))` over all 4,225 points;
  - `asp` = `sx/sy` (ideal 1.0);
  - `hcv` = coefficient of variation of the local horizontal scale
    `r_ij = (p_x[i,j+1]-p_x[i,j]) / (g_x[j+1]-g_x[j])` over all 65x64 horizontal cell edges
    (ideal 0).
- **Tier aggregation**: arithmetic mean over the samples of the tier, exactly as the A1 tables do
  (mean of per-sample RMS, mean of per-sample aspect, mean of per-sample hcv). `overall` = mean
  over all 200.
- **Straightness**: the T-03 metric (25 points per GT text line, total-least-squares perpendicular
  RMS in flat px, mean over lines, mean over samples in the tier), unchanged.
- **Ring split** (§5.1): the ring is every GT mesh point within 2% of the border, which on the
  65-point grid is exactly the indices `i in {0,1,63,64}` or `j in {0,1,63,64}` (index 1 is at
  `1/64 = 1.56% < 2%`, index 2 is at 3.1%). 504 of 4,225 points. The **fit is not refit** on the
  subset: `rms_ring`/`rms_interior` use the same global `(sx, sy, tx, ty)` as `rms`, so the
  comparison moves no degrees of freedom. `ring_share` = `sum_ring(r^2) / sum_all(r^2)`.
- **Ring-excluded hcv** (`hcv_int`, reported as a diagnostic only): the same local-scale CV but
  over the 63x62 cell edges whose four corners are all interior.
- **Jitter model**: unchanged (Gaussian `sigma = 1.5` image px, seed
  `sha256("dewarp-jitter:"+id)[:8]`, corners shared). Every candidate sees the *same* effective
  jittered contour C0 sees.

## 3. Decision rule (frozen here, before any candidate runs)

A candidate model is **adopted** only if all of the following hold, using the A1 definition of
§2 **including the boundary ring** (a candidate that only passes with the ring excluded does not
meet the rule):

1. **Fidelity RMS** on **both** the moderate and the heavy tier is strictly lower than both C0's
   and the 4-corner homography's, for **both** clean and jittered input (4 comparisons + 4);
2. **hcv** on **both** the moderate and the heavy tier is strictly lower than both C0's and the
   homography's, for **both** clean and jittered input (4 comparisons + 4);
3. **Straightness** is not worse than C0's by more than **0.1 px** on **any** of the mild,
   moderate, heavy tiers (and overall), for clean and jittered input;
4. all 200 samples evaluate without a failure in both contour modes, and a re-run reproduces the
   numbers to the printed precision.

If no candidate meets the rule, that is the reported result; the best partial result is reported
with its numbers and the rule is **not** loosened. The generator, the metric definitions, the
baselines, and the candidate definitions are not tuned after seeing results; the only permitted
change after a run is a bug proven by a failed §4 control, which is then documented as an amendment
and **all** previous fidelity tables (C0 and homography, 200 samples, clean and jittered) are
re-run with the fix before anything else is interpreted.

Adoption means "worth proposing for a C++ port", not "ported": the port is a separate slice after
human approval (§9).

## 4. Step 1 — metric validation controls (must pass before Step 2/3 numbers are interpreted)

Three controls, run first, with pass thresholds fixed here:

- **(a) Exact inverse of the GT mesh as a "perfect dewarp".** A map whose forward evaluation is the
  bilinear interpolation of the GT `flat_to_image` mesh (the same interpolation `metrics.mesh_sample`
  uses) is inverted with the *unmodified* `DewarpMap.invert` (called as an unbound method on the
  control object, so the algorithm under test is the shipped one, not a copy). Predicted flat then
  equals the GT flat grid up to the inverter tolerance.
  **Pass:** `rms <= 1e-3` flat px, `|asp-1| <= 1e-4`, `hcv <= 1e-4`.
  Second variant: the analytic generator map (`WarpModel.project` rebuilt from `gt["warp"]`) as the
  perfect map, inverted at the same GT mesh points. Same thresholds. This separates "the fit and
  scaling are right" from "the inverter is right".
- **(b) Synthetic page with uniform scale only.** GT mesh = `s * g + t` with `s = 1.25`,
  `t = (37, -21)` px, contour = the same transform applied to the GT page rectangle, aspect AUTO.
  A pure scale must score as a perfect page: `rms <= 1e-3`, `|asp-1| <= 1e-4`, `hcv <= 1e-4` for
  both C0 and the homography.
- **(c) Perspective-only sample (no bend).** `WarpParams(bend=0, gutter=0, ...)` — the generator
  can produce this with its existing `WarpParams.flat()` parameters and its existing `WarpModel`;
  nothing in `tools/synthgen/` is modified and no dataset file is touched. The GT mesh, GT contour
  and four corners come from that model exactly as `render.py` builds them.
  **Pass (homography):** `rms <= 1e-2` flat px, `|asp-1| <= 1e-4`, `hcv <= 1e-3` — a plane page
  under a pinhole camera *is* a homography, so the baseline must be exact. (Reported alongside, for
  interpretation only: C0 on the same sample, which must **not** be exact.)

If any control fails, the metric is wrong: fix it, record the fix as an amendment here, and re-run
**all** previous fidelity tables (C0 and homography, 200 samples, clean and jittered) before
interpreting anything in §5–§7.

## 5. Step 2 — error decomposition (moderate and heavy)

### 5.1 Boundary ring and boundary mismatch

- `rms`, `rms_ring`, `rms_interior`, `ring_share`, `asp`, `hcv`, `hcv_int` per tier, clean and
  jittered, for C0 and the homography.
- **Boundary mismatch**: for each edge, sample the dewarp's own boundary curve at 2,001 uniform
  arc-length parameters; for every GT mesh border point (65 per edge) take the distance to that
  polyline. Per sample: max and mean over the 260 border points. Per tier: mean of the per-sample
  max and mean of the per-sample mean, in image px. The **signed** value is also reported: positive
  means the GT border point lies **outside** the spline boundary (the spline underfits inward),
  measured along the outward normal of the page polygon. Clean and jittered contours.
- Statement, from those numbers: does the spline underfit the true edge on the heavy tiers?

### 5.2 Local scale maps

For three heavy samples — a GT-only, pre-registered selection: the three heavy samples with the
largest `bend * (0.35 + gutter)` from `gt["warp"]` (the peak curvature of the generator's
cross-section), tie-break by sample id — compute, on the 65x65 grid, the finite differences of the
predicted flat coordinates versus the GT flat grid:

```
sx[i,j] = (p_x[i,j+1] - p_x[i,j]) / (g_x[j+1] - g_x[j])     (64x65)
sy[i,j] = (p_y[i+1,j] - p_y[i,j]) / (g_y[i+1] - g_y[j])     (65x64)
```

Save `sx` and `sy` maps as PNGs (one panel per sample) under the git-ignored
`tools/dewarp_ref/out/`, plus per-sample quantiles (p1, p25, median, p75, p99) of `sx`/`sy` over
interior cells only. Report the same for the homography baseline.

### 5.3 Attribution (as far as the data supports)

- **Boundary effect**: `ring_share` and the boundary-mismatch table of §5.1.
- **Perspective foreshortening**: compare C0 with the candidates that remove perspective (C1, C2,
  C3) and with the pure-perspective control (c), where the error can only be perspective.
- **Curl**: the residual of the perspective-corrected candidates on heavy, and the correlation
  between the local horizontal-scale error `sx/mean(sx) - 1` and the GT's own local horizontal
  compression `d_gt[i,j] = (M_x[i,j+1]-M_x[i,j]) / mean_j(...) - 1`. A strong positive correlation
  says the remaining error tracks the page's real horizontal compression, i.e. it is curl/depth, not
  a mapping bug. Pearson r per sample, mean per tier.
- No attribution claim is made that the data does not support; a number that is ambiguous is
  reported as ambiguous.

## 6. Addendum 1 protocols (unchanged from the review request)

### 6.1 Boundary mismatch (§5.1 above) — per tier, max and mean image px, ring share

As specified in §5.1. Reported for clean and jittered C0.

### 6.2 "More control points" experiment

Re-run **C0 only** with the contour edges sampled at **5, 9, 13 and 17 points per edge**, from the
same GT border (the analytic border rebuilt from `gt["warp"]`, which §6.3 verifies against the
stored contour), image size unchanged, aspect AUTO. Clean and jittered.

- Jitter is the frozen model applied per count: a fresh
  `Generator(PCG64(sha256("dewarp-jitter:"+id)[:8]))`, drawing top, then bottom, then left, then
  right, `n` independent normal(0, 1.5) px per coordinate, then the shared-corner assignment of
  `evaluate_dewarp.jitter_contour`. For `n = 9` this reproduces the frozen jittered contour
  **exactly** (same draws, same order) — a built-in check. For other `n` the draw count differs, so
  the noise is not nested; it is the *same model*, not the same numbers, and this is stated in the
  results.
- Report per tier, per count, clean and jittered: straightness RMS, `rms`, `rms_interior`, `asp`,
  `hcv`, boundary mismatch (max/mean, image px).
- Purpose: inform the editor's default point count (T-07) and the T-13b decision. **No default is
  changed in this slice.**

### 6.3 Are the GT contour points on the analytic border?

For all 200 samples, rebuild `WarpModel` from `gt["warp"]` and compare (i) the stored 9-point
contour, and (ii) the 65-point GT mesh border, against the analytic border `project(...)`.
Report the max and mean distance in image px, per tier. The generator is **not** modified; if the
points are not exactly on the border, that is reported, with the size of the discrepancy.

## 7. Step 3 — candidate models (math fixed before running)

Notation: image px; corners `P00 = top(0)`, `P10 = top(1)`, `P11 = bottom(1)`, `P01 = bottom(0)`;
`L_T, L_B, L_L, L_R` are the C0 edge-curve arc lengths in image px; AUTO output size is
`Wr = round(max(L_T, L_B)) + 1`, `Hr = round((L_L + L_R)/2) + 1` (the ADR 005 §5 rule, the same
one C0 already applies).

### C1 — homography pre-rectification (required candidate)

1. `H` = the projective map with `H(P00) = (0,0)`, `H(P10) = (Wr-1, 0)`,
   `H(P11) = (Wr-1, Hr-1)`, `H(P01) = (0, Hr-1)`; i.e. the corners go to a rectangle whose size is
   the measured image-space boundary lengths of C0. `Wr`, `Hr` are computed by the existing
   `compute_output_size` on the original contour, so C1 and C0 differ in *where* the model is
   built, not in the size rule.
2. Warp every contour point through `H`, normalise by `(Wr, Hr)`, and construct the **existing**
   `DewarpMap` on that rectified contour with image size `(Wr, Hr)`. Call it `M_r`. Nothing in the
   spline, arc-length or Coons code changes: in rectified space C0 runs unmodified.
3. Compose: `M1(u,v) = H^{-1}(M_r(u,v))`; output size = `M_r.output_size`. The metric inverts
   `M1`, so the recovered `(u,v)` are the *rectified* page coordinates.
4. Rationale: for a plane page under a pinhole camera, `H` is exact and rectified space *is* the
   page plane, so both the `u` and `v` parameterisations become page fractions and the residual is
   the curl term only. Risk: `H` is a plane fit through four points that are not coplanar when the
   page is bent, so the correction is approximate on heavy pages; and a rectified-space Coons blend
   is not a straight-ruling surface.

### C2 — perspective-aware arc length (image-space patch, u corrected only)

Same `H` as C1. Keep C0's patch entirely in image space, but reparameterise each of the four
boundary curves by the arc length of its **rectified** image:

```
s_k = sum_{j<k} |H(X(xi_{j+1})) - H(X(xi_j))|,   u = s / L^H,   X2(u) = X(xi(u L^H))
```

with `X` the C0 centripetal Catmull-Rom edge curve, `xi_k` the existing 32-samples-per-segment
table, and `xi(lambda)` the same piecewise-linear inverse table; `S2` is the Coons patch of the four
`X2` curves exactly as C0. Output size uses the rectified lengths `L^H` in the same `round(...)+1`
rule.

Rationale: keep the developable straight-ruling structure (which is right for a bent page) and fix
only the parameterisation. For a plane page, rectified arc length is the page fraction, so `u` and
`v` become exact; the interior blend geometry is untouched. This is the minimal change that tests
cause 1 of the hypothesis, and it needs no inverse-homography composition.

### C3 — projective `v` along image-space rulings (v corrected only)

Keep C0's image-space arc length for `u` (cause 1 uncorrected) and correct the vertical
parameterisation using the developable model: the ruling at `u` is the straight image segment
`T(u) -> B(u)` (straight 3D lines project to straight lines), and the page fraction `v` along it is
the rectified-linear parameter:

```
S3(u,v) = H^{-1}( (1-v) * H(T(u)) + v * H(B(u)) )
```

`T`, `B` are C0's arc-length-parameterised image curves; the side curves are not used (the
ruled/developable model; for a plane page this reproduces the homography exactly on every ruling).
Output size = C0's. Rationale: isolates cause 2 (vertical perspective) and is the cheapest possible
correction to port (a 1D rational blend, no second map construction).

**Diagnostic-only rows (not candidates, not subject to the decision rule):** `C0r` = C0 with the
side points suppressed (ruled-only mode) so that C3's difference from `C0r` isolates the `v`
correction; and `C0` itself, re-measured in the same run so every table is internally consistent.

### 7.1 What is *not* allowed

No per-sample fitting, no use of the GT mesh or GT flat grid inside a candidate map (the metric may
use them; the map may not), no text-line analysis, no new dependency, no generator change. The only
inputs to a map are the contour points and the image size.

## 8. Step 4 — visual check protocol

Six heavy samples (the three of §5.2 plus the three with the largest clean C0 A1 RMS, deduplicated).
For each: a contact sheet row with (i) the GT flat page render, (ii) C0 output, (iii) the best
candidate output, each overlaid with the **same** GT grid: grid lines at flat-page fractions
`k/8` in x and y, mapped into each panel through the GT mesh and that panel's inverse map, drawn as
polylines. A correct dewarp shows straight, evenly spaced, axis-aligned lines. Saved as one PNG in
the git-ignored `tools/dewarp_ref/out/` (`.gitignore` gains `/tools/dewarp_ref/out/`).

## 9. Step 5 — recommendation, port, and reporting

The recommendation is written here with the measured numbers: adopt / do not adopt, the extra
complexity, the risks, the effect on aspect estimation (spec 3.1's camera-intrinsics point), and
what would be ported in a **separate** slice after human approval (files, functions, new tests,
parity requirements). This ADR is not a port decision.

## 10. Measurement environment (recorded for provenance)

- Host: Windows, PowerShell; Python 3.10.11 (`tools/synthgen/.venv`), numpy 2.2.6,
  opencv-python-headless 4.12.0; 8 logical processors.
- Dataset: `tools/synthgen/out/dataset`, 200 samples (66 mild / 67 moderate / 67 heavy), regenerated
  from the committed config and seed (T-03); no dataset file is created or modified by this slice.
- Baseline to reproduce before anything new: C0 clean overall RMS 17.425 / asp 1.0124 / hcv 0.1721
  and homography 14.424 / 0.9970 / 0.1451 (ADR 005 A1). A mismatch beyond the printed precision is
  a stop condition (§4 last paragraph).

---

# Results

(Everything below this line is appended after a run and is never used to change §3–§7.)
