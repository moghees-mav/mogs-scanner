# ADR 004 — Synthetic curved-page generator, ground-truth format, and baseline metrics

- Date: 2026-12-03
- Slice: T-03
- Status: Accepted

## Context

T-03 needs a seeded, deterministic generator under `tools/synthgen/` that renders a flat page,
applies a **known** forward warp plus photographic effects, and emits the image, ground-truth
contours, and a ground-truth mesh. T-04 will be measured against the 4-corner homography baseline
recorded here. Nothing in this slice ships in the app, and generated images must never be
committed.

The host is Windows, CI is Ubuntu, and the same seed must produce the same content hash. That
rules out hashing PNG bytes or trusting platform-dependent floating point at the last bit.

## Decision

### Geometry model

For normalised horizontal coordinate `s in [-0.5, 0.5]` the curvature profile is

```
kappa(s) = bend * (0.35 + gutter * exp(-0.5 * ((s - side*0.40) / gutter_width)^2))
theta(s) = integral kappa ds
X(s)     = integral cos(theta) ds        (rescaled so X spans exactly 1)
Z(s)     = integral sin(theta) ds        (rescaled by the same factor, mean-centred)
P(s, v)  = (X(s), y(v), Z(s)),   y(v) = (v/(H-1) - 0.5) * flat_height/flat_width
```

`bend` is a cylindrical bend; the Gaussian term is a localised gutter curl. `P` is projected
through a pinhole camera with `R = Rz(roll) @ Rx(tilt) @ Ry(yaw)` and `t = (0, 0, 3)`, then
fitted into the image by a 2D similarity (focal length + principal point) so the page occupies
88% of the frame. The fit preserves the geometry. A Jacobian-determinant check rejects folded
meshes, and `build_warp` calms the parameters deterministically (factor 0.82 per attempt) up to
8 attempts if needed.

This gives a genuinely **known** forward map: the ground truth is analytic, not estimated.

### Photometric and distractor effects

Inside the page region: a smooth light field (`light` base, low-frequency variation, directional
gradient), warm/cool colour cast, gutter-side darkening, a soft specular blob, and a cast shadow
offset from the page. Outside/around: a procedurally generated cluttered background (coloured
noise, cloth/desk patterns, books/blocks/circles/lines) and a vignette. Finger-like capsules
(skin-toned, shaded, soft shadow) enter from a random image edge and cover part of the page.
Finally: Gaussian noise and Gaussian blur. Every effect is parameterised by the tier and driven
by the sample seed.

### Difficulty tiers

| Tier | bend | gutter | tilt | fingers (probability) | noise sigma |
|---|---|---|---|---|---|
| mild | 0.55-0.95 | 0.15-0.60 | 3-9 deg | 0-1 (28%) | 1.2-2.8 |
| moderate | 1.00-1.70 | 0.35-0.95 | 8-19 deg | 0-2 (55%) | 2.5-4.8 |
| heavy | 1.80-2.70 | 0.65-1.35 | 15-29 deg | 1-3 (92%) | 4.0-7.0 |

The complete ranges are in `tools/synthgen/configs/dataset.json` (committed). The configuration
defines 66 mild + 67 moderate + 67 heavy = **200** samples at 800x1000 px, flat page 680x940 px,
master seed `20261203`, mesh grid 65x65.

### Ground truth format

- `gt/<id>.json`:
  - `contour.top` / `contour.bottom`: **9 points** each, left-to-right, normalised `[0,1]`
    relative to image width/height; `contour.left` / `contour.right`: 9 points each; corners are
    included in the edge lists.
  - `corners`: the four page corners.
  - `text_lines`: flat-page line geometry (`x0`, `x1`, `y` baseline, text), used by straightness.
  - `text_region`: flat-page rectangle used to crop OCR.
  - `gt_text`: body text in reading order.
  - `flat_size`, `image_size`, `mesh_grid`, `warp`, `effects`, `seed`, `tier`.
- `mesh/<id>.npz`: `flat_to_image` float32 `(65, 65, 2)`, flat-page pixel coordinates mapped to
  image pixel coordinates, plus `flat_size` and `image_size`.
- `images/<id>.png`: the rendered photo.

The spec calls this map the **backward mesh**; the task instruction defines it as the map from
flat-page coordinates to image coordinates. This ADR follows the task instruction and names the
key `flat_to_image`. It is the forward warp map in the usual dewarp literature; T-04 should build
its inverse (image -> flat) from it.

### Determinism and hashing

- Per-sample seeds are `SHA-256(master_seed:index:tier)[:8]` (not Python's randomised `hash`).
- The analytic inverse sampling grid is **quantised to 1/64 px** before `cv2.remap`, so a libm
  difference of `1e-12` cannot cross a pixel-sampling boundary.
- Mesh floats are rounded to `1e-4` before being stored as float32; GT JSON floats are rounded.
- The dataset hash covers canonical GT JSON, the float32 mesh, and **raw RGB pixels** (not PNG
  bytes), plus the config SHA-256. `tools/synthgen/expected_hash.json` pins the aggregate.
- `generate.py --check-hash` fails CI on any mismatch; `--write-hash` exists only to update the pin
  after a reviewed change. Unit tests also generate a 3-sample dataset twice and compare hashes
  and PNG bytes.

Residual risk: FreeType rasterisation of the bundled font across operating systems. Both font
files are committed, Pillow is pinned, and CI verifies the hash on Ubuntu; if a future Pillow
wheel changed glyph rasterisation, the pin would fail loudly rather than silently changing the
evaluation set.

### Amendment 2026-12-03 — CI checks the platform-independent hash, not pixels

The first real CI run (Ubuntu) rendered all 200 samples successfully and matched the config
SHA-256, but failed the exact dataset hash:

```
error: dataset_sha256 mismatch:
  expected 'b8a43a12f4872442bda5b9f83163f95b4d28baf1c830fd0882318d080c97a479'
  got      '19df8617782c670fc74b5a03b085766547ab4829df4dd1cb08985c42636729c8'
```

The exact hash covers raw RGB and was pinned on Windows. FreeType glyph rasterisation, OpenCV's
SIMD paths, and last-bit float differences are platform-dependent; the ground-truth geometry is
not, because the contour is rounded to `1e-6`, the mesh to `1e-4`, and the sampling grid to
`1/64 px`. Comparing that exact pin in CI asserted a property the tool never had.

The split is now:

1. **CI, any platform:** `generate.py --check-platform-hash` compares a SHA-256 over the config
   plus the ground-truth contour and mesh coordinates, each formatted to 6 decimal places,
   against the committed `tools/synthgen/expected_platform.json`.
2. **CI determinism:** `check_determinism.py --per-tier 4` renders 4 samples per tier (12 images)
   twice on the same runner and requires identical exact dataset hashes and identical PNG bytes.
   This catches unseeded randomness without requiring cross-platform pixel equality.
3. **Developer machine:** `generate.py --check-hash` still compares the exact pixel hash against
   `expected_hash.json`. That pin is documented as platform-specific (a Windows pin here). The
   local determinism guarantee is unchanged: any real pixel change still fails it.

No renderer, warp, config, or metric code changed, so the baseline table below is unchanged.

### Font and licence

`DejaVuSans.ttf` and `DejaVuSans-Bold.ttf` are bundled at `tools/synthgen/assets/`, downloaded
from the matplotlib v3.10.0 source tree and pinned by SHA-256:

| File | SHA-256 |
|---|---|
| `DejaVuSans.ttf` | `3fdf69cabf06049ea70a00b5919340e2ce1e6d02b0cc3c4b44fb6801bd1e0d22` |
| `DejaVuSans-Bold.ttf` | `b184b89e3c1075f22f6b71575b6fc20d4972b3cfd3b23322ca6fd596dcaef167` |
| `LICENSE-DejaVu.txt` | `d75938dec098f06f0ac3c00853065d94f020be1c3c62ef1dc2975ba15b4d9b0e` |

Licence: Bitstream Vera Fonts Copyright, with DejaVu changes in the public domain. It is a
permissive licence that allows redistribution; the full text is committed next to the fonts.
No AGPL/GPL font is used.

### Dependencies

| Package | Pin | Licence | Why |
|---|---|---|---|
| numpy | 2.2.6 | BSD-3-Clause | array/math |
| opencv-python-headless | 4.12.0.88 | Apache-2.0 (OpenCV) | remap, perspective, morphology, image IO |
| Pillow | 11.3.0 | HPND | text layout/rasterisation |

These three are approved for this slice and pinned exactly in
`tools/synthgen/requirements.txt`. Tesseract is **not** a Python dependency: the harness checks
for the `tesseract` binary on `PATH` and skips CER when it is absent. No other dependency is used.

### Metric definitions

All metrics use the GT, so they are reproducible without a dewarp implementation.

1. **Baseline text-line straightness (RMS px, primary).** For every GT text line, sample its flat
   centreline at 25 x positions, map to image pixels with the GT mesh, then undo the 4-corner
   homography (`H^-1`). Fit a line to those flat points (total least squares) and take the RMS
   perpendicular distance. Mean over lines, then over images in the tier.
2. **Mask IoU.** GT page polygon (contour) vs the 4-corner quad, rasterised at image size.
3. **Control-point error (RMS px).** GT top/bottom contour points vs `H(flat point at the same
   flat x)`. A perfectly flat page scores zero.
4. **OCR character error rate.** Baseline-dewarp the photo with `H^-1`, crop `text_region`, run
   `tesseract --psm 6`, and compute aggregate Levenshtein distance / target characters per tier.
   Skipped, with a message, when Tesseract is absent.

The baseline is the 4-corner homography defined by the GT corners. T-04 must improve on these
numbers, especially heavy-curl straightness.

### Baseline results (200 images, this slice)

| tier | images | straightness RMS px | mask IoU | control-point RMS px | OCR CER |
|---|---|---|---|---|---|
| mild | 66 | 0.342 | 0.9903 | 7.219 | skipped (Tesseract absent) |
| moderate | 67 | 1.972 | 0.9797 | 18.627 | skipped |
| heavy | 67 | 8.044 | 0.9381 | 42.541 | skipped |
| overall | 200 | 3.468 | 0.9693 | 22.874 | skipped |

(Exact numbers are copied from `harness.py` into `docs/PROGRESS.md`; this table is updated with
the same run.)

## Consequences

- The dataset is large on disk (hundreds of MB) but reproducible from small committed inputs; it
  stays git-ignored.
- CI adds one job that installs three wheels, runs ten unit tests, regenerates 200 images, checks
  the platform-independent hash, renders a 12-sample subset twice to prove on-runner determinism,
  and prints the baseline table.
- T-04 has a well-defined target and a pixel-accurate GT to debug against. Its residual heavy-curl
  error should be compared to the baseline table, not to an absolute zero.
- The GT "backward mesh" naming follows the task instruction; readers must not assume the dewarp
  literature's inverse convention.
