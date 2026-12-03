"""B1 measurement: bilinear coarse-mesh map vs exact ``DewarpMap.eval`` per output pixel.

The shipped renderer feeds a bilinear interpolation of the 80x112 coarse mesh to ``cv2.remap``.
This measures the geometric difference from the exact Coons evaluation at every output pixel,
in source pixels, for:

- the five committed parity fixtures at AUTO and at A4@200 (fixture-sized source);
- ten heavy-tier dataset samples at their native size, AUTO and A4@200.

Target (ADR 005 amendment B1): p99.9 < 0.25 px. The default mesh is not changed by this script.

Usage:
    python tools/dewarp_ref/measure_mesh_error.py
    ... --data tools/synthgen/out/dataset --json tools/synthgen/out/dewarp_ref/mesh_error.json
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
REPO_ROOT = TOOL_ROOT.parents[1]
FIXTURE_DIR = REPO_ROOT / "core/imaging/src/androidTest/assets/dewarp"
sys.path.insert(0, str(TOOL_ROOT))

from reference_dewarp import (  # noqa: E402
    ASPECT_A4,
    ASPECT_AUTO,
    COARSE_COLS,
    COARSE_ROWS,
    Contour,
    DewarpMap,
)

FIXTURES = ("mild_clean", "moderate_clean", "heavy_clean", "moderate_jitter", "heavy_jitter")
TARGET_P999_PX = 0.25
STRIP_ROWS = 256
HEAVY_SAMPLES = 10


def _load_fixture(name: str) -> tuple[Contour, tuple[int, int]]:
    payload = json.loads((FIXTURE_DIR / f"{name}.json").read_text(encoding="utf-8"))
    contour = payload["contour"]
    parsed = Contour(
        np.asarray(contour["top"], dtype=np.float64),
        np.asarray(contour["bottom"], dtype=np.float64),
        None if contour["left"] is None else np.asarray(contour["left"], dtype=np.float64),
        None if contour["right"] is None else np.asarray(contour["right"], dtype=np.float64),
    )
    return parsed, (int(payload["imageSize"][0]), int(payload["imageSize"][1]))


def _heavy_sample_ids(dataset: Path, count: int) -> list[str]:
    ids = []
    for gt_path in sorted((dataset / "gt").glob("*.json")):
        payload = json.loads(gt_path.read_text(encoding="utf-8"))
        if payload["tier"] == "heavy":
            ids.append(gt_path.stem)
        if len(ids) >= count:
            break
    return ids


def mesh_error(page: DewarpMap) -> dict:
    """Per-pixel ||bilinear strip map - exact eval|| over the whole output, in source px."""
    width, height = page.output_size.width, page.output_size.height
    differences = []
    for y0 in range(0, height, STRIP_ROWS):
        y1 = min(height, y0 + STRIP_ROWS)
        strip = page.per_pixel_strip_map(y0, y1)
        u = np.arange(width, dtype=np.float64) / (width - 1.0)
        v = np.arange(y0, y1, dtype=np.float64) / (height - 1.0)
        uu, vv = np.meshgrid(u, v, indexing="xy")
        exact = page.eval(uu, vv)
        difference = np.hypot(strip[..., 0] - exact[..., 0], strip[..., 1] - exact[..., 1])
        differences.append(difference.ravel())
    all_differences = np.concatenate(differences)
    # Nearest-rank p99.9 (method="higher"): smallest observed value with >= 99.9% at or below.
    return {
        "output": [width, height],
        "pixels": int(all_differences.size),
        "max_px": float(all_differences.max()),
        "p99_9_px": float(np.percentile(all_differences, 99.9, method="higher")),
    }


def evaluate(page: DewarpMap, label: str, name: str) -> dict:
    stats = mesh_error(page)
    stats["configuration"] = label
    stats["name"] = name
    stats["target_p999_px"] = TARGET_P999_PX
    stats["pass"] = stats["p99_9_px"] < TARGET_P999_PX
    print(
        f"{label:<16} {name:<24} output={stats['output'][0]}x{stats['output'][1]:<5} "
        f"max={stats['max_px']:.4f} p99.9={stats['p99_9_px']:.4f} "
        f"{'PASS' if stats['pass'] else 'FAIL'}"
    )
    return stats


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset")
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args(argv)

    rows: list[dict] = []

    for name in FIXTURES:
        contour, image_size = _load_fixture(name)
        rows.append(evaluate(DewarpMap(contour, image_size, ASPECT_AUTO), "fixture AUTO", name))
        rows.append(
            evaluate(
                DewarpMap(contour, image_size, ASPECT_A4, target_dpi=200),
                "fixture A4@200",
                name,
            )
        )

    heavy_ids = _heavy_sample_ids(args.data, HEAVY_SAMPLES)
    if not heavy_ids:
        print(f"error: no heavy samples under {args.data}", file=sys.stderr)
        return 2
    for sample_id in heavy_ids:
        gt = json.loads((args.data / "gt" / f"{sample_id}.json").read_text(encoding="utf-8"))
        image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))
        contour = Contour(**gt["contour"])
        rows.append(evaluate(DewarpMap(contour, image_size, ASPECT_AUTO), "heavy AUTO", sample_id))
        rows.append(
            evaluate(
                DewarpMap(contour, image_size, ASPECT_A4, target_dpi=200),
                "heavy A4@200",
                sample_id,
            )
        )

    failing = [row for row in rows if not row["pass"]]
    worst = max(rows, key=lambda row: row["p99_9_px"])
    print(
        f"\ncoarse mesh: {COARSE_COLS}x{COARSE_ROWS} nodes  "
        f"rows: {len(rows)}  failing (p99.9 >= {TARGET_P999_PX}): {len(failing)}  "
        f"worst p99.9: {worst['p99_9_px']:.4f} px ({worst['configuration']} {worst['name']})"
    )

    if args.json is not None:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(
            json.dumps(
                {
                    "schema": 1,
                    "protocol": "ADR 005 amendment B1",
                    "target_p999_px": TARGET_P999_PX,
                    "strip_rows": STRIP_ROWS,
                    "rows": rows,
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        print(f"wrote {args.json}")
    return 1 if failing else 0


if __name__ == "__main__":
    raise SystemExit(main())
