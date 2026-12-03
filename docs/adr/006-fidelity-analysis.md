# ADR 006 — Geometric-fidelity analysis, metric validation, and candidate dewarp models

- Date: 2026-12-04
- Slice: T-04c (`slice/T-04c-fidelity-analysis`)
- Status: **Accepted for the analysis; no candidate adopted.** The protocol, the metric controls and
  the decision rule were frozen in this file **before** any measurement (§3–§7). Measured results are
  in §R1–§R4; the recommendation and the reason nothing is adopted are in §R6.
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

## R0. Provenance and baseline reproduction

Run 2026-12-04 on the environment of §10, all 200 samples, clean and jittered. The first thing the
run reproduced is the published baseline of ADR 005, exactly at the printed precision:

| model | RMS mild/mod/heavy/overall | asp overall | hcv overall |
|---|---|---|---|
| C0 clean | 6.817 / 15.673 / 29.626 / **17.425** | **1.0124** | **0.1721** |
| homography clean | 3.398 / 10.267 / 29.442 / **14.424** | **0.9970** | **0.1451** |

Straightness also reproduces (clean 0.029 / 0.150 / 0.558 / 0.247; jittered 0.819 / 0.882 / 1.218 /
0.973). So the measurement path in this slice is the same one that produced the published numbers,
and no baseline moved.

**No protocol change was made after freezing §3–§7.** One *interpretation* was corrected after a
unit test, and it is recorded here rather than silently edited above: §7 said C2 "corrects only
u". The unit test (`test_c2_fixes_only_the_horizontal_parameterisation`) and the candidate table
show that, with the boundaries parameterised by page fractions, the image-space Coons blend is
already exact in `v` for a plane page too (the model itself was not changed, and C1/C2 differ by
0.03% in every tier). C2 is therefore better described as *the cheap equivalent of C1 for the
plane part*, and the ablation that isolates `v` is C3, not C2. The decision rule, the metrics, the
candidate maths and the generator were not touched.

## R1. Step 1 — metric controls (all pass)

| control | sample | RMS (flat px) | asp | hcv | max invert residual |
|---|---|---:|---:|---:|---:|
| a1 perfect inverse (GT mesh, bilinear) | 0150_heavy | 0.000000000 | 1.000000000 | 0.000000000 | 0 |
| a1 perfect inverse (GT mesh) | 0100_moderate | 0.000000000 | 1.000000000 | 0.000000000 | 0 |
| a1 perfect inverse (GT mesh) | 0030_mild | 0.000000000 | 1.000000000 | 0.000000000 | 0 |
| a2 perfect inverse (analytic generator map) | 0150_heavy | 0.000865711 | 0.999999897 | 0.000071647 | 6.7e-3 px |
| a2 perfect inverse (analytic) | 0100_moderate | 0.000052243 | 0.999999980 | 0.000004714 | 7.3e-05 px |
| a2 perfect inverse (analytic) | 0030_mild | 0.000050550 | 0.999999991 | 0.000004858 | 6.8e-05 px |
| b uniform scale 1.25 + translation | synthetic | 0.000000000 | 1.000000000 | 0.000000000 | 1.0e-12 px |
| c homography, plane page, tilt 6 / yaw 3 / roll 1 | synthetic | 0.000123595 | 0.999999478 | 0.000004489 | — |
| c homography, plane page, tilt 14 / yaw 9 / roll 3 | synthetic | 0.000197766 | 0.999999941 | 0.000004507 | — |
| *c* C0 on the same plane page (reference only) | tilt 6/3/1 | 3.624699216 | 1.000195948 | 0.010110511 | — |
| *c* C0 on the same plane page (reference only) | tilt 14/9/3 | 8.704074218 | 1.000993822 | 0.030091364 | — |

Thresholds of §4: a1/b RMS ≤ 1e-3, |asp−1| ≤ 1e-4, hcv ≤ 1e-4; c RMS ≤ 1e-2, hcv ≤ 1e-3.
**All pass.** The a2 residual is the GT mesh's own quantisation (coordinates stored at 1e-4 px in
float32), not an inversion error: the exact-mesh control inverts to zero residual.

Consequences, before interpreting anything else:

1. The inversion + fit + flat-coordinate scaling are correct: a perfect map scores exactly zero
   and a pure uniform scale scores exactly zero (so there is no axis swap or aspect bug).
2. A plane page under a pinhole camera is exactly a homography (RMS 1.2e-4 flat px), so the
   homography baseline is sound.
3. **C0 does not correct perspective foreshortening.** On a plane page with no bend and no gutter
   at all, C0 is already 3.62 flat px RMS (tilt 6°, yaw 3°) and 8.70 px (tilt 14°, yaw 9°), with
   hcv 0.010 / 0.030. This is the hypothesis of §1 confirmed in the cleanest possible case: the
   error is not curl, it is the image-space parameterisation.

No metric bug was found, so no previous table needed re-running.

## R2. Step 2 — error decomposition

### R2.1 Boundary ring (clean contour, all 200 samples)

`rms_ring` / `rms_interior` use the same global fit as `rms`; `ring_share` is the ring's share of
the total squared residual. The ring is 504 of 4,225 points = **11.9%**.

| tier | model | rms | rms_ring | rms_interior | ring_share | hcv | hcv_interior |
|---|---|---:|---:|---:|---:|---:|---:|
| mild | C0 | 6.817 | 10.876 | 6.062 | 0.304 | 0.065 | 0.060 |
| mild | homography | 3.398 | 5.608 | 2.974 | 0.327 | 0.037 | 0.034 |
| mild | C1 | 3.024 | 4.924 | 2.663 | 0.318 | 0.037 | 0.034 |
| moderate | C0 | 15.673 | 25.020 | 13.931 | 0.305 | 0.150 | 0.139 |
| moderate | homography | 10.267 | 16.880 | 9.002 | 0.325 | 0.106 | 0.097 |
| moderate | C1 | 8.696 | 14.229 | 7.640 | 0.323 | 0.105 | 0.095 |
| heavy | C0 | 29.626 | 47.344 | 26.320 | 0.308 | 0.300 | 0.270 |
| heavy | homography | 29.442 | 48.399 | 25.812 | 0.329 | 0.290 | 0.262 |
| heavy | C1 | 21.674 | 35.588 | 19.007 | 0.331 | 0.262 | 0.234 |

The ring carries ~31% of the squared error while being 11.9% of the points, i.e. its RMS is ~1.6x
the overall RMS for every model, including the homography. Part of that is the clamp (§1), part is
genuine: the page edge is where curl compresses the image most. The ring is therefore not
removable from the metric, and the decision rule of §3 deliberately uses the ring-included A1
numbers.

### R2.2 Boundary mismatch (dewarp spline vs GT mesh border, image px)

Per tier: mean of the per-sample maximum, and mean of the per-sample mean, over the 260 GT border
points. `signed` is positive where the GT border lies **outside** the spline (underfit inward).

| tier | contour | max (mean of per-sample max) | mean | signed mean | worst outward point (mean / max over samples) |
|---|---|---:|---:|---:|---:|
| mild | clean | 0.133 | 0.006 | −0.0048 | +0.010 / +0.026 |
| moderate | clean | 0.487 | 0.016 | −0.0110 | +0.065 / +0.258 |
| heavy | clean | **1.575** | **0.066** | −0.0167 | +0.835 / **+2.388** |
| mild | jittered | 3.579 | 1.051 | −0.0032 | +3.050 / +4.983 |
| moderate | jittered | 3.629 | 1.086 | −0.0223 | +3.145 / +4.960 |
| heavy | jittered | 3.677 | 1.097 | −0.0220 | +3.135 / +4.605 |

Worst clean sample: `0138_heavy`, max 3.053 px, mean 0.122 px, signed mean −0.024 px, worst
outward +1.939 px. Jittered numbers are dominated by the jitter itself (1.5 px sigma → ~1.1 px mean
distance), which is why they sit near 3.6 px max on every tier.

**Does the spline underfit the true edge on heavy tiers?** Not systematically, but it is too
*coarse*: the signed mean is slightly negative (−0.017 px on heavy) while individual points are up
to +2.39 px outside. It oscillates around the true border because 9 samples cannot follow the
gutter's local curvature, and the error is a wiggle, not a one-sided inward bias. §R4.2 shows the
amplitude falls ~4x per doubling of the point count (7.07 → 1.58 → 0.60 → 0.30 px max on heavy), so
it is under-sampling, not the wrong curve family.

### R2.3 Local scale maps and attribution (three heavy samples)

Selection (GT-only, §5.2): `0138_heavy` (bend 2.255, gutter 1.266, tilt 20.0, yaw 12.7),
`0172_heavy` (2.180 / 1.307 / 22.6 / 4.6), `0147_heavy` (2.368 / 1.133 / 24.1 / 7.7). Maps:
`tools/dewarp_ref/out/scale_sx_heavy.png`, `scale_sy_heavy.png` (diverging around 1.0, ±0.5).

| sample | model | sx p1 / med / p99 | sy p1 / med / p99 | r(scale error, GT compression) |
|---|---|---|---:|---:|
| 0138 | C0 | 0.091 / 1.122 / 1.218 | 0.847 / 0.995 / 1.179 | **+0.981** |
| 0138 | homography | 0.062 / 1.133 / 1.199 | 1.000 / 1.052 / 1.068 | +0.959 |
| 0138 | C1 | 0.089 / 1.114 / 1.192 | 0.987 / 1.000 / 1.015 | +0.968 |
| 0172 | C0 | 0.261 / 0.964 / 1.845 | 0.807 / 0.992 / 1.227 | **+0.999** |
| 0172 | homography | 0.209 / 1.086 / 1.525 | 1.000 / 1.092 / 1.119 | +0.955 |
| 0172 | C1 | 0.284 / 1.023 / 1.585 | 0.981 / 1.000 / 1.016 | +0.983 |
| 0147 | C0 | 0.117 / 1.096 / 1.252 | 0.821 / 0.993 / 1.215 | +0.976 |
| 0147 | homography | 0.073 / 1.138 / 1.209 | 1.000 / 1.052 / 1.068 | +0.942 |
| 0147 | C1 | 0.111 / 1.117 / 1.199 | 0.987 / 1.000 / 1.014 | +0.959 |

Reading, with the numbers that support it:

1. **Vertical (v) error is real and is removed.** C0's `sy` spans 0.81–1.23 (a 50% range) while
   C1's is 0.987–1.016. That is the linear-image-`v` error of §1.2, and the plane-page control of
   C3 (`sy` CV < 1e-4 over the whole grid) shows it is geometric, not noise.
2. **Horizontal (u) error is much larger in RMS terms.** C0's `sx` p1 is 0.06–0.09: near the gutter
   the predicted flat width per grid step is a tenth of the flat step. C1 reduces the *magnitude*
   of the prediction error but does not remove the compression itself — because the compression is
   real.
3. **The residual after C1 tracks the page's own image compression** at r = 0.96–0.98, and the same
   is true of the homography (r = 0.94–0.96). After removing a global scale there is nothing left
   to explain the horizontal-scale variation except the page's out-of-plane depth profile, which
   the contour cannot observe. This is the curl term of §1.3, and it is the reason heavy cannot go
   much below ~20 px RMS with polygon-only information.
4. **Boundary effect** is separate and smaller: ring share 0.29–0.39 on these samples, and the
   jittered/clean boundary mismatch of §R2.2.

## R3. Step 3 — candidates on all 200 samples

All numbers are the frozen A1 means over the tier; clean and jittered. `c0 ruled-only` is a
diagnostic (side points suppressed) and is not a candidate.

Straightness RMS (flat px):

| tier | homography | C0 | C0 ruled-only | C1 | C2 | C3 |
|---|---:|---:|---:|---:|---:|---:|
| clean mild | 0.342 | 0.029 | 0.029 | **0.002** | 0.045 | 0.003 |
| clean moderate | 1.972 | 0.150 | 0.150 | **0.025** | 0.159 | 0.042 |
| clean heavy | 8.044 | 0.558 | 0.558 | 0.473 | **0.327** | 0.526 |
| clean overall | 3.468 | 0.247 | 0.247 | **0.168** | 0.178 | 0.191 |
| jittered mild | 0.343 | 0.819 | 0.819 | 0.805 | 0.815 | **0.805** |
| jittered moderate | 1.971 | 0.882 | 0.880 | 0.847 | 0.871 | 0.849 |
| jittered heavy | 8.049 | 1.218 | 1.206 | 1.093 | **1.016** | 1.109 |
| jittered overall | 3.470 | 0.973 | 0.969 | 0.915 | **0.901** | 0.922 |

A1 fidelity, clean (`rms` flat px / `asp` / `hcv`):

| tier | homography | C0 | C1 | C2 | C3 |
|---|---|---|---|---|---|
| mild | 3.398/0.9978/0.037 | 6.817/1.0062/0.065 | 3.024/1.0070/0.037 | 3.022/1.0070/0.037 | 5.726/1.0059/0.065 |
| moderate | 10.267/0.9965/0.106 | 15.673/1.0116/0.150 | **8.696/1.0156/0.105** | 8.676/1.0156/0.104 | 13.237/1.0104/0.150 |
| heavy | 29.442/0.9966/0.290 | 29.626/1.0193/0.300 | **21.674/1.0311/0.262** | 21.667/1.0317/0.262 | 26.358/1.0163/0.300 |
| overall | 14.424/0.9970/0.145 | 17.425/1.0124/0.172 | **11.172/1.0179/0.135** | 11.162/1.0181/0.135 | 15.154/1.0109/0.172 |

A1 fidelity, jittered:

| tier | homography | C0 | C1 | C2 | C3 |
|---|---|---|---|---|---|
| mild | 3.512/0.9976/0.037 | 6.990/1.0059/0.068 | 3.440/1.0067/0.042 | 3.439/1.0067/0.042 | 5.883/1.0058/0.068 |
| moderate | 10.344/0.9970/0.107 | 15.730/1.0117/0.153 | **8.910/1.0157/0.109** | 8.890/1.0158/0.109 | 13.309/1.0109/0.153 |
| heavy | 29.473/0.9958/0.290 | 29.708/1.0189/0.304 | **21.835/1.0309/0.267** | 21.818/1.0314/0.267 | 26.436/1.0156/0.304 |
| overall | 14.498/0.9968/0.145 | 17.529/1.0122/0.175 | **11.435/1.0178/0.140** | 11.422/1.0180/0.140 | 15.256/1.0108/0.175 |

Ring-excluded hcv (`hcv_interior`), moderate and heavy, because the single failing condition below
is a ring effect:

| mode | tier | homography | C0 | C1 | C2 | C3 |
|---|---|---:|---:|---:|---:|---:|
| clean | moderate | 0.0971 | 0.1390 | **0.0955** | **0.0952** | 0.1390 |
| clean | heavy | 0.2618 | 0.2702 | **0.2336** | **0.2335** | 0.2702 |
| jittered | moderate | 0.0973 | 0.1388 | **0.0956** | **0.0954** | 0.1388 |
| jittered | heavy | 0.2618 | 0.2710 | **0.2345** | **0.2343** | 0.2710 |

### R3.1 Decision-rule outcome — **no candidate meets the rule**

Evaluated mechanically by `evaluate_candidates.check_decision_rule` (16 conditions per candidate:
8 rms + 8 hcv comparisons against both C0 and the homography on moderate and heavy, clean and
jittered; plus straightness within +0.1 px of C0 on mild, moderate, heavy and overall for both
modes). 200 samples, 2 modes, 0 failures.

- **C1 — does NOT meet the rule.** It improves RMS on moderate and heavy, clean and jittered,
  versus both C0 and the homography (moderate 8.70 vs 15.67 / 10.27; heavy 21.67 vs 29.63 / 29.44;
  jittered moderate 8.91 vs 15.73 / 10.34; jittered heavy 21.84 vs 29.71 / 29.47). It improves hcv
  versus C0 everywhere and versus the homography in moderate/clean (0.10468 vs 0.10645) and heavy
  (0.26217 vs 0.29036 clean, 0.26716 vs 0.29040 jittered). **It fails exactly one condition:
  moderate/jittered hcv 0.10905 vs the homography's 0.10667** (C0 is 0.15268). That is +0.00238
  absolute, 2.23% relative. Straightness passes with room everywhere (the smallest margin is
  jittered mild, 0.805 vs 0.819, i.e. −0.014 px; heavy clean is 0.4728 vs 0.5581).
- **C2 — does NOT meet the rule**, for the same single condition (moderate/jittered hcv 0.10885 vs
  0.10667). Every other condition passes; its numbers are within 0.03% of C1's.
- **C3 — does NOT meet the rule** (7 failing conditions: moderate/clean rms and hcv, heavy/clean
  hcv, moderate/jittered rms and hcv, heavy/jittered hcv). It fixes only the `v` parameterisation
  and leaves the larger `u` error in place.

The one failing condition is **ring-only**: with the ring excluded, C1 and C2 beat the homography on
moderate and heavy in both modes (§R3 table above: 0.0955/0.0956 vs 0.0971/0.0973 and
0.2336/0.2345 vs 0.2618). The rule of §3 was frozen with the ring included on purpose, so the
verdict stands; it is reported here so the human can see exactly how the rule binds.

Attribution of the improvement: `u` reparameterisation is the whole effect (C2 ≈ C1 to 0.03%),
`v` alone is worth much less (C3: heavy 26.36 vs C0 29.63), and the two are not additive. The
vertical error is fixed *for free* once `u` is right, because an image-space Coons patch whose
boundaries carry page fractions is already exact in `v` on a plane page (see R0).

### R3.2 What a candidate would cost in the output frame (aspect consequence)

Measured AUTO output sizes, mean over all samples (`tools/dewarp_ref/out/_output_sizes.py`):

| tier | C0 | C1 / C2 | C3 |
|---|---|---|---|
| mild | 618.8x855.3 (asp 0.7235) | 619.0x855.3 (0.7237) | 618.8x855.3 (0.7235) |
| moderate | 613.1x828.5 (0.7396) | 616.6x828.5 (0.7439) | 613.1x828.5 (0.7396) |
| heavy | 596.6x767.3 (0.7773) | **627.7x767.3 (0.8191)** | 596.6x767.3 (0.7773) |
| overall | 609.4x816.8 (0.7469) | 621.1x816.8 (0.7624) | 609.4x816.8 (0.7469) |

The true flat page is 680x940 = 0.7234. On heavy pages C1/C2's AUTO frame is **5.2% wider** than
C0's (0.819 vs 0.777) because the rectified boundary arc length includes the out-of-plane bulge.
This is a pure output-frame choice: the A1 and straightness metrics are independent of the output
size (they compare `(u, v)`), so a port can keep C0's measured size and lose none of the gain.

## R4. Addendum 1 — GT border check and point counts

### R4.1 Are the GT contour points on the analytic border? (all 200 samples)

Rebuilt `WarpModel` from each sample's stored `gt["warp"]`; distances in image px.

| artifact | tier | max | mean |
|---|---|---:|---:|
| stored 9-pt contour vs analytic border | mild | 0.000647 | 0.000338 |
| stored 9-pt contour vs analytic border | moderate | 0.000686 | 0.000333 |
| stored 9-pt contour vs analytic border | heavy | 0.001021 | 0.000349 |
| 65-pt GT mesh border vs analytic border | mild | 0.000117 | 0.000042 |
| 65-pt GT mesh border vs analytic border | moderate | 0.000295 | 0.000053 |
| 65-pt GT mesh border vs analytic border | heavy | 0.000766 | 0.000116 |

**Yes, to ~1e-3 px**, which is exactly the stored quantisation (contour 1e-6 normalized, mesh 1e-4
px float32). The generator is not the source of any boundary mismatch; the 9-point spline is.
Reconstructing the analytic border at 9 points reproduces the stored contour to ≤ 1.0e-3 px and
reproduces the frozen jittered contour to the same bound, so the jitter draw order is identical
(the check `test_nine_point_jitter_matches_the_frozen_model` asserts exact equality).

### R4.2 "More control points" — C0 with 5 / 9 / 13 / 17 points per edge

All 200 samples, same GT border, frozen jitter model per count. `n` is the number of samples in the
mean (see the fold note below).

Clean contour:

| tier | N | straight | rms | rms_ring | rms_int | asp | hcv | boundary max | boundary mean |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| mild | 5 | 0.030 | 6.815 | 10.884 | 6.057 | 1.0061 | 0.065 | 0.588 | 0.048 |
| mild | 9 | 0.029 | 6.817 | 10.876 | 6.062 | 1.0062 | 0.065 | 0.133 | 0.006 |
| mild | 13 | 0.029 | 6.818 | 10.876 | 6.063 | 1.0062 | 0.065 | 0.056 | 0.002 |
| mild | 17 | 0.030 | 6.818 | 10.876 | 6.063 | 1.0062 | 0.065 | 0.030 | 0.001 |
| moderate | 5 | 0.172 | 15.647 | 25.073 | 13.885 | 1.0116 | 0.151 | 2.186 | 0.137 |
| moderate | 9 | 0.150 | 15.673 | 25.020 | 13.931 | 1.0116 | 0.150 | 0.487 | 0.015 |
| moderate | 13 | 0.157 | 15.679 | 25.018 | 13.940 | 1.0116 | 0.150 | 0.198 | 0.004 |
| moderate | 17 | 0.157 | 15.681 | 25.018 | 13.942 | 1.0116 | 0.150 | 0.103 | 0.002 |
| heavy | 5 | **1.342** | 29.507 | 47.865 | 26.036 | 1.0221 | 0.308 | 7.065 | 0.530 |
| heavy | 9 | **0.558** | 29.626 | 47.344 | 26.320 | 1.0193 | 0.300 | 1.575 | 0.066 |
| heavy | 13 | **0.553** | 29.707 | 47.302 | 26.434 | 1.0187 | 0.298 | 0.598 | 0.019 |
| heavy | 17 | **0.553** | 29.737 | 47.306 | 26.472 | 1.0185 | 0.297 | 0.300 | 0.007 |

Jittered contour:

| tier | N | straight | rms | rms_ring | rms_int | asp | hcv | boundary max | boundary mean | n |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| mild | 5 | 0.531 | 6.973 | 11.056 | 6.216 | 1.0060 | 0.069 | 3.503 | 1.078 | 66 |
| mild | 9 | 0.819 | 6.990 | 11.033 | 6.243 | 1.0059 | 0.068 | 3.579 | 1.051 | 66 |
| mild | 13 | 0.938 | 7.002 | 11.017 | 6.262 | 1.0061 | 0.068 | 3.691 | 1.047 | 66 |
| mild | 17 | 0.942 | 7.014 | 11.021 | 6.277 | 1.0062 | 0.069 | 3.942 | 1.068 | 66 |
| moderate | 5 | 0.547 | 15.732 | 25.178 | 13.967 | 1.0112 | 0.153 | 3.692 | 1.124 | 67 |
| moderate | 9 | 0.882 | 15.730 | 25.086 | 13.989 | 1.0117 | 0.153 | 3.629 | 1.086 | 67 |
| moderate | 13 | 1.006 | 15.751 | 25.022 | 14.030 | 1.0115 | 0.152 | 3.760 | 1.073 | 67 |
| moderate | 17 | 0.989 | 15.747 | 24.991 | 14.033 | 1.0117 | 0.152 | 3.912 | 1.072 | 67 |
| heavy | 5 | 1.560 | 29.541 | 47.920 | 26.065 | 1.0220 | 0.311 | 7.115 | 1.393 | 67 |
| heavy | 9 | **1.218** | 29.708 | 47.509 | 26.383 | 1.0189 | 0.304 | 3.677 | 1.097 | 67 |
| heavy | 13 | **1.190** | 29.830 | 47.482 | 26.546 | 1.0184 | 0.303 | 3.735 | 1.067 | 66 |
| heavy | 17 | 1.313 | 29.215 | 46.665 | 25.959 | 1.0197 | 0.298 | 3.853 | 1.078 | 65 |

**Fold rejections (a result, not a crash).** With the jittered contour, the coarse-mesh fold check
rejects a map for 3 of the 1,600 (count, mode, sample) combinations, all on the most deformed heavy
pages: `0150_heavy` at 13 points, `0155_heavy` and `0195_heavy` at 17 points. Those rows are
excluded from the means above (hence `n` = 66/65 for the heavy jittered 13/17 rows). The 17-point
jittered heavy mean is therefore computed on the 65 easiest samples, so its lower RMS (29.215 vs
29.708 at 9 points) is **selection, not a gain**; its straightness (1.313) is worse than 9 points'
(1.218) over nearly the same set. No clean contour folded at any count.

Reading:

1. **Straightness has a knee at 9 points.** Heavy clean: 5 → 1.342 px, 9 → 0.558 px, 13 → 0.553,
   17 → 0.553. Moderate: 0.172 → 0.150 → 0.157 → 0.157. The 5-point minimum the data model allows
   is measurably worse on heavy (2.4x the 9-point error).
2. **Fidelity does not improve with more points at all** (heavy clean 29.507 / 29.626 / 29.707 /
   29.737). The extra points cannot recover the curl term, and the slightly worse RMS is the extra
   jitter the spline interpolates.
3. **Boundary mismatch improves ~4x per doubling** (heavy clean max 7.065 → 1.575 → 0.598 → 0.300
   px; mean 0.530 → 0.066 → 0.019 → 0.007). So the visible edge fit is a resolution effect; the
   metric is insensitive to it because it lives on a thin ring.
4. **More points + jitter increases fold risk.** 13 and 17 points fold on the near-degenerate heavy
   pages (`0155_heavy` had `minCellAreaRatio` 0.1185 at 9 points jittered, the minimum in the
   T-04b run), while 5 and 9 never did. This is an editor (T-07) constraint, not only a metric one.

For T-07 / T-13b: keep **9 points per edge as the default** (it is the knee), allow manual refinement
up to ~17, and rely on the fold check plus detection smoothing before dewarp; do **not** raise the
default to "more points is better" — it costs jitter straightness and fold robustness and buys no
fidelity.

## R5. Step 4 — contact sheet

`tools/dewarp_ref/out/contact_sheet_heavy.png` (1290x3182, git-ignored). Six heavy samples: the
three of §5.2 (`0138`, `0172`, `0147`) plus the three with the largest clean C0 A1 RMS (`0148`,
`0195`, `0177`). Columns: GT flat page render, C0 output, best candidate output (C2 by the
pre-registered "lowest heavy clean RMS" rule; C1 is visually identical). Every panel carries the
same GT grid at flat fractions k/8, mapped through the GT mesh and that panel's inverse map, and
the panel caption carries its `<n>x<m>`, A1 RMS, hcv and fitted aspect. Straight, evenly spaced,
axis-aligned lines would be correct. In every row the candidate's grid is visibly closer to regular
than C0's, and the candidate frame is visibly wider (the §R3.2 effect).

## R6. Recommendation

### R6.1 Adoption

**No candidate is adopted under the frozen decision rule.** The best partial result is **C1/C2**,
which improve fidelity RMS by 26.8% on heavy and 44.5% on moderate (clean) versus C0 *and* versus
the homography, improve hcv versus the homography on three of the four required tier/mode
combinations, and improve straightness on every tier and mode — but miss
moderate/jittered hcv by 0.0024 (2.2% relative, ring-only). The rule is not loosened.

What that means in practice: the geometric gain is real and large, and the single blocking condition
is a boundary-ring artefact of the published hcv definition rather than a field error. The honest
options for the human are:

1. **Do not port now.** The rule exists to prevent exactly this kind of "almost passes" adoption;
   the current C0 is not worse in the product than a partially-vetted replacement.
2. **Re-open the metric in a new ADR** (not this one): define the primary hcv over interior cells
   (or over the full grid but with clamped boundary points excluded), then re-run **all** tables
   (ADR 005 A1, this ADR) under the new definition. Under that definition C1/C2 pass every
   condition. This is a metric change and requires re-baselining, so it is not done here.
3. **Accept a narrower claim**: port C2 as a *straightness/edge-fit* improvement only and keep the
   old fidelity, which is not what the review asked for.

My recommendation is **option 1 now, with option 2 queued as a decision for the human**: the
evidence is strong enough that the metric definition, not the model, is the open question.
Meanwhile the current C0 stays shipped and nothing in `:core:imaging` changes.

### R6.2 Extra complexity and risks if it is ported later

- **C2 (recommended shape if any port happens).** ~40 lines in Python and the same in C++: compute
  the four-corner homography `H` (a double-precision 4-point DLT — no new dependency), build the
  four rectified-arc-length tables instead of the image-space ones, keep everything else. No second
  map, no inverse-homography composition in the per-pixel path, no new JNI, no change to the strip
  renderer. Cost: four extra tables of 257 entries per map and 4x257 extra `H` applications at
  construction (microseconds); the per-pixel path is unchanged.
- **C1** is the same gain with more machinery (a second full `Map` in rectified space plus a
  composed `eval`, i.e. an extra homogeneous transform per `eval` call in the inversion path). It
  is the better *reference* model; C2 is the better *port*.
- **Risks.**
  1. `H` is a plane fit through four points that are *not* coplanar when the page bends (they are
     the intersections of two extreme rulings, so they are coplanar only in the generator's model).
     On real pages with arbitrary curl the correction is approximate. The synthetic set cannot
     measure that miss.
  2. The gain is concentrated in `u`; on heavy pages ~21 px RMS remains, and the residue is curl
     that no contour-only method can remove. A port must not be sold as "fixes heavy".
  3. The output frame changes (§R3.2) unless the port keeps C0's measured size. Keep C0's size.
  4. The map changes, so the five committed parity fixtures' **map JSON** and rendered PNGs must be
     regenerated in the port slice; that is a reviewed step, and the oracle must be regenerated
     with the candidate before the parity test is run.
  5. More arithmetic per map construction at 80x112 (8,960 Coons evaluations) is unchanged, but a
     `_ReparameterizedEdge` adds a table lookup per boundary evaluation. Expected cost is inside
     the strip-remap noise; it must be measured on a device, not here (T-04b's emulator spread is
     larger than this).
- **Aspect estimation (spec 3.1).** The product mechanism for aspect is the corner homography plus
  camera intrinsics, with an A4/Letter/A5/Original override; this slice does not change that. What
  the numbers say about it: the *fitted* aspect of the dewarp output (ideal 1.0) is 1.0193 for C0
  and 1.0311 for C1 on heavy, versus 0.9966 for the homography — i.e. a polygon-only dewarp has a
  2–3% global anisotropy on heavy pages in any variant, and C1 does not improve that number. The
  AUTO output frame is a different quantity: C0's is 0.777 and C1's 0.819 on heavy against the true
  0.723, so the measured-length rule under-estimates the page width by 7–13%. **A port must not
  take the aspect from the dewarp's measured lengths.** Keep the spec's homography+intrinsics
  estimate (and the paper override) as the aspect source, and keep C0's output size as the frame.
  The fitted-aspect regression is a real cost of C1 and belongs in the port review.
- **What would be ported (separate slice, after approval).** `mogs::dewarp::Map` gains a corner-DLT
  homography and a rectified-arc-length reparameterisation of the four boundary curves
  (`dewarp.cpp`/`dewarp.h`), with the same `Map`/`strip`/JNI surface — no new JNI entry points, no
  Kotlin change except the fixture hashes if the tests compare them. New native tests: (i) a
  plane-page contour must give the homography exactly (max |map − H| < 1e-6 px), (ii) rectified
  boundary spacing CV < 1e-3, (iii) the fold check still rejects the folded contour, (iv) parity
  with the regenerated Python fixtures. Python tests already exist for all four
  (`test_fidelity_analysis.py`). Regenerate `core/imaging/src/androidTest/assets/dewarp/` and the
  T-04b parity manifest in that slice; re-run the B1 mesh measurement (it is unchanged by the
  parameterisation, but the fixture renders change).

### R6.3 Open questions handed back

1. Is the ring-included hcv the metric we want for the T-13b gate? If yes, C1/C2 are rejected as
   above. If no, a new ADR must redefine it and re-baseline (option 2 in R6.1).
2. Is a 2.2% hcv miss on moderate/jittered acceptable given a 26–45% RMS win? The rule says no; the
   human may decide otherwise, but that is a decision, not a measurement.
3. The 5-point minimum in the data model is measurably worse on heavy (2.4x straightness); the
   editor default should stay at 9 (T-07), and the maximum point count should be capped (64 per
   `docs/HUMAN_QUEUE.md`, next-C++-slice item 3).

