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
| `fidelity.py` | A1 fit: global anisotropic scale + translation, aspect ratio, local horizontal-scale CV |
| `measure_mesh_error.py` | B1 measurement: bilinear 80x112 mesh vs exact `eval` per output pixel |
| `make_fixtures.py` | writes the small committed androidTest fixtures (320x400 input, reference output, map grid) |
| `tests/test_reference_dewarp.py` | arc-length uniformity, flat-page identity, Coons/ruled equivalence, validation, output size, inversion, fidelity, fold check |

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
