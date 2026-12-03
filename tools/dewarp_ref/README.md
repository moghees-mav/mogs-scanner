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

# per-tier straightness vs the T-03 homography baseline (clean + jittered contour)
tools/synthgen/.venv/Scripts/python.exe tools/dewarp_ref/evaluate_dewarp.py `
  --data tools/synthgen/out/dataset `
  --json tools/synthgen/out/dewarp_ref/eval.json

# visual check: dewarp one sample per tier into tools/synthgen/out/
... evaluate_dewarp.py --data tools/synthgen/out/dataset --render 1

# regenerate the five androidTest parity fixtures after a reviewed math change
... make_fixtures.py --data tools/synthgen/out/dataset `
  --out core/imaging/src/androidTest/assets/dewarp
```

## Files

| File | Purpose |
|---|---|
| `reference_dewarp.py` | contour validation, centripetal Catmull-Rom, arc-length tables, Coons patch, strip remap, Newton inversion |
| `evaluate_dewarp.py` | T-03 dataset evaluation: homography baseline vs dewarp, clean vs jittered |
| `make_fixtures.py` | writes the small committed androidTest fixtures (320x400 input, reference output, map grid) |
| `tests/test_reference_dewarp.py` | arc-length uniformity, flat-page identity, Coons/ruled equivalence, validation, output size, inversion |

## Conventions that must not drift

- Normalized points are scaled by `(W, H)`, not `(W-1, H-1)` (matches T-03 and `metrics.py`).
- `left`/`right` run top to bottom; their endpoints are snapped to the top/bottom corners.
- Arc-length tables use 32 samples per spline segment; knots use `alpha = 0.5`.
- The coarse mesh is **40 columns x 56 rows**; output size is `round(length) + 1`.
- Rounding is Python `round()` (half to even); the C++ side uses `std::nearbyint`.

The native parity tests will fail if any of these changes, which is the point.
