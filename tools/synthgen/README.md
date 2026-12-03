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

```powershell
# regenerate and compare with the committed expected hash
... generate.py --config ... --out ... --check-hash

# deliberately update the pin after a reviewed generator/config change
... generate.py --config ... --out ... --write-hash
```

The hash is computed from canonical ground truth, quantised float32 mesh values and raw RGB
pixels, never from PNG container bytes. Sampling coordinates are quantised to 1/64 px before
`cv2.remap`, so libm differences between platforms do not change pixels. See ADR 004.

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
