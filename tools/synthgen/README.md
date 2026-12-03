# Synthetic curved-page generator (T-03)

Seeded, deterministic generator and metrics harness for the curved-page scanner. **Tooling only:**
nothing here ships in the app.

## Setup

```powershell
python -m venv tools/synthgen/.venv
tools/synthgen/.venv/Scripts/python.exe -m pip install -r tools/synthgen/requirements.txt
```

On Linux/macOS use `tools/synthgen/.venv/bin/python`.

## Generate the dataset

```powershell
tools/synthgen/.venv/Scripts/python.exe tools/synthgen/generate.py `
  --config tools/synthgen/configs/dataset.json `
  --out tools/synthgen/out/dataset
```

The 200 images are written under `tools/synthgen/out/` and are **git-ignored**. Each sample has:

| File | Contents |
|---|---|
| `images/<id>.png` | rendered photo (flat page + known warp + lighting/shadow/noise/blur/background/fingers) |
| `gt/<id>.json` | tier, seed, normalised contour (`top`/`bottom`/`left`/`right`, 9+ points per edge), flat text-line GT, flat page size, image size |
| `mesh/<id>.npz` | `flat_to_image` array of shape `(65, 65, 2)`: flat-page pixel coordinates -> image pixel coordinates (the task's "backward mesh") |

`manifest.json` records the per-sample SHA-256 and the aggregate dataset hash.

## Determinism

There are two pins, because pixels are not portable between operating systems:

| Pin | Covers | Valid on |
|---|---|---|
| `expected_platform.json` | config SHA-256 + ground-truth contour and mesh, 6 decimal places | any OS; **this is what CI checks** |
| `expected_hash.json` | the same plus raw RGB pixels | only the machine that wrote it (Windows here) |

```powershell
# CI check: platform-independent ground truth (contour + mesh)
... generate.py --config ... --out ... --check-platform-hash

# developer-machine check: exact pixels of the pinned dataset (platform-specific)
... generate.py --config ... --out ... --check-hash

# deliberately update a pin after a reviewed generator/config change (full dataset only)
... generate.py ... --write-platform-hash
... generate.py ... --write-hash

# prove determinism on this runner: render 12 samples twice and require identical bytes
... check_determinism.py --per-tier 4
```

The CI pin deliberately excludes pixels: FreeType glyph rasterisation and OpenCV's SIMD paths
differ between Windows and Ubuntu, so an exact pixel hash cannot be pinned across platforms. The
ground truth is still fully deterministic: sampling coordinates are quantised to 1/64 px, the mesh
to 1e-4 px, and the contour to 1e-6, so contour and mesh hashes are stable. The exact pixel hash
still runs locally and still fails on any real generator change. See ADR 004.

## Harness

```powershell
... harness.py --data tools/synthgen/out/dataset --json tools/synthgen/out/baseline.json
```

Prints a per-tier table with the **4-corner homography baseline**:

* `straightness` - RMS px of ground-truth text-line points after the baseline dewarp (primary);
* `mask IoU` - GT page polygon vs the baseline 4-corner quad;
* `control-point` - RMS px between GT top/bottom contour points and the quad edges;
* `OCR CER` - only when the `tesseract` binary is on `PATH`, otherwise skipped.

No real dewarp exists yet (T-04); these numbers are the baseline T-04 must beat.

## Tests

```powershell
... -m unittest discover -s tools/synthgen/tests -v
```

The tests cover run-to-run determinism, ground-truth consistency, metrics sanity, and the
rounding behaviour of the platform-independent hash.
