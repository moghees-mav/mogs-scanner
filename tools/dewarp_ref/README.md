# Dewarp reference (T-04, Stage A)

Python reference implementation of the spec 3.1 dewarp, used as the oracle for the native port in
`:core:imaging` and to evaluate the synthetic set. **Tooling only:** nothing here ships.

The math, every convention, and the frozen evaluation protocol are in
`docs/adr/005-dewarp-math.md`. Read that before changing anything here.

## Run

Uses the already-approved `tools/synthgen/requirements.txt` environment (numpy + OpenCV); no new
dependency.

```powershell
# unit tests
tools/synthgen/.venv/Scripts/python.exe -m unittest discover -s tools/dewarp_ref/tests -v

# per-tier straightness + the A1 geometric-fidelity metrics (clean + jittered contour)
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/evaluate_dewarp.py `
  --data tools/synthgen/out/dataset `
  --json tools/synthgen/out/dewarp_ref/eval.json
# --workers N parallelises per sample with an identical computation (needs multiprocessing,
# so it requires a shell that can create named pipes)

# B1: bilinear coarse mesh vs exact map at every output pixel, fixtures + heavy sample
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/measure_mesh_error.py `
  --data tools/synthgen/out/dataset `
  --json tools/synthgen/out/dewarp_ref/mesh_error.json

# T-04c: metric controls first (ADR 006 section 4) — they must all pass before any candidate
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/metric_controls.py `
  --data tools/synthgen/out/dataset

# T-04c: candidates on all 200 samples (see ADR 006 section 7). Run it as shards: this sandbox
# blocks multiprocessing pipes, so --workers cannot be used here.
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/evaluate_candidates.py `
  --data tools/synthgen/out/dataset --shard 0 7 --json tools/dewarp_ref/out/cand_0.json
# ... shards 1..6, then merge (this prints the tables and applies the frozen decision rule):
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/evaluate_candidates.py `
  --merge tools/dewarp_ref/out/cand_*.json --json tools/dewarp_ref/out/candidates.json

# T-04c: error decomposition on three heavy samples (scale maps + attribution)
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/decompose_error.py `
  --data tools/synthgen/out/dataset --out tools/dewarp_ref/out

# T-04c: more control points (5/9/13/17 per edge) + the GT border check
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/evaluate_point_counts.py `
  --data tools/synthgen/out/dataset --shard 0 7 --json tools/dewarp_ref/out/pc_0.json
# ... merge as above with --merge

# T-04c: visual contact sheet (writes tools/dewarp_ref/out/contact_sheet_heavy.png, git-ignored)
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/make_contact_sheet.py `
  --data tools/synthgen/out/dataset --eval tools/dewarp_ref/out/candidates.json `
  --out tools/dewarp_ref/out

# visual check: dewarp one sample per tier into tools/synthgen/out/
... evaluate_dewarp.py --data tools/synthgen/out/dataset --render 1

# regenerate the five androidTest parity fixtures after a reviewed math change
... make_fixtures.py --data tools/synthgen/out/dataset `
  --out core/imaging/src/androidTest/assets/dewarp
```

## Files

| File | Purpose |
|---|---|
| `reference_dewarp.py` | contour validation, centripetal Catmull-Rom, arc-length tables, Coons patch, strip remap, Newton inversion, coarse-cell fold check |
| `evaluate_dewarp.py` | T-03 dataset evaluation: homography baseline vs dewarp, clean vs jittered, A1 fidelity |
| `fidelity.py` | A1 fit: global anisotropic scale + translation, aspect ratio, local horizontal-scale CV; T-04c adds the ring split, local scale maps and Pearson |
| `measure_mesh_error.py` | B1 measurement: bilinear 80x112 mesh vs exact `eval` per output pixel |
| `make_fixtures.py` | writes the small committed androidTest fixtures (320x400 input, reference output, map grid) |
| `candidates.py` | T-04c candidate maps C1 (rectified Coons), C2 (rectified-arc-length boundaries), C3 (projective `v`), the 4-point DLT and the ruled-only diagnostic |
| `metric_controls.py` | T-04c Step 1: perfect-inverse, uniform-scale and perspective-only controls |
| `analysis.py` | T-04c shared per-sample analysis: ring split, boundary mismatch, scale maps, jitter generalisation, analytic border |
| `evaluate_candidates.py` | T-04c Step 3: all 200 samples, all candidates, and the frozen decision rule |
| `decompose_error.py` | T-04c Step 2: scale maps and attribution for three heavy samples |
| `evaluate_point_counts.py` | T-04c Addendum 1: 5/9/13/17 points per edge + the GT border check |
| `make_contact_sheet.py` | T-04c Step 4: the six-row GT / C0 / candidate contact sheet |
| `tests/test_reference_dewarp.py` | arc-length uniformity, flat-page identity, Coons/ruled equivalence, validation, output size, inversion, fidelity, fold check |
| `tests/test_fidelity_analysis.py` | T-04c: ring mask/split, scale maps, 4-point homography, the C1/C2/C3 plane-page claims, jitter generalisation, boundary mismatch, decision rule |

## Conventions that must not drift

- Normalized points are scaled by `(W, H)`, not `(W-1, H-1)` (matches T-03 and `metrics.py`).
- `left`/`right` run top to bottom; their endpoints must be within `1e-3` normalized of the
  matching top/bottom corners (they are snapped inside that tolerance, rejected outside it).
- Edge ordering is monotonic **along the edge chord** (first point to last point), not in x/y, so
  pages rotated past 45 degrees validate.
- Arc-length tables use 32 samples per spline segment; knots use `alpha = 0.5`.
- The coarse mesh is **80 columns x 112 rows** (B1 decision, ADR 005 amendment 2026-12-04); output
  size is `round(length) + 1`.
- Rounding is Python `round()` (half to even); the C++ side uses `std::nearbyint`.

The native parity tests will fail if any of these changes, which is the point.
