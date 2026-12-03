"""Step 2 of T-04c: decompose the C0 fidelity error on heavy samples (ADR 006 section 5).

For the three heavy samples selected by the GT-only rule of ADR 006 section 5.2 (largest
``bend * (0.35 + gutter)`` from ``gt["warp"]``) this writes:

- ``scale_sx_heavy.png`` / ``scale_sy_heavy.png``: local horizontal / vertical scale maps
  (predicted-flat finite differences over GT-flat steps) for C0, the homography and C1, plus the
  GT's own horizontal image compression, on a common colour scale;
- the per-sample quantiles, the ring split, and the correlation between the horizontal-scale error
  and the GT's own image compression (the curl signal).

Usage:
    python tools/dewarp_ref/decompose_error.py --data tools/synthgen/out/dataset \
        --out tools/dewarp_ref/out
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import analysis as an  # noqa: E402
from candidates import build_map  # noqa: E402
from fidelity import fidelity_ring_split, local_scale_maps  # noqa: E402
from reference_dewarp import Contour  # noqa: E402

HEAVY_COUNT = 3
MODELS = ("c0", "homography", "c1")
PANEL = 300
HEADER = 24
LABEL_WIDTH = 210


def select_samples(dataset: Path) -> list[dict]:
    """GT-only, pre-registered selection: largest bend*(0.35+gutter), tie-break by id."""
    scored = []
    for path in sorted((dataset / "gt").glob("*_heavy.json")):
        gt = json.loads(path.read_text(encoding="utf-8"))
        warp = gt["warp"]
        score = float(warp["bend"]) * (0.35 + float(warp["gutter"]))
        scored.append((-score, gt["id"], score))
    scored.sort()
    selected = []
    for negative, sample_id, score in scored[:HEAVY_COUNT]:
        gt = json.loads((dataset / "gt" / f"{sample_id}.json").read_text(encoding="utf-8"))
        selected.append(
            {
                "id": sample_id,
                "score": -negative,
                "warp": gt["warp"],
                "gt": gt,
            }
        )
    return selected


def predicted_for(model: str, gt: dict, mesh: np.ndarray) -> np.ndarray:
    image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))
    if model == "homography":
        return an.homography_prediction(gt, mesh)
    page = build_map(model, Contour(**gt["contour"]), image_size)
    flat, uv = an.flat_grid(gt)
    predicted, _ = an.invert_map_at_mesh(page, gt, mesh, uv)
    return predicted


def color_panel(values: np.ndarray, title: str, span: float) -> np.ndarray:
    """Diverging colour map of ``values`` around 1.0 with a fixed ``span`` (for comparability)."""
    normalised = np.clip((np.asarray(values, dtype=np.float64) - 1.0) / span, -1.0, 1.0)
    image = ((normalised * 0.5 + 0.5) * 255.0).astype(np.uint8)
    image = cv2.applyColorMap(image, cv2.COLORMAP_TURBO)
    image = cv2.resize(image, (PANEL, PANEL), interpolation=cv2.INTER_NEAREST)
    panel = np.full((PANEL + HEADER, PANEL, 3), 255, dtype=np.uint8)
    panel[HEADER:] = image
    cv2.putText(
        panel, title, (4, 17), cv2.FONT_HERSHEY_SIMPLEX, 0.42, (0, 0, 0), 1, cv2.LINE_AA
    )
    return panel


def label_panel(text_lines: list[str], height: int) -> np.ndarray:
    panel = np.full((height, LABEL_WIDTH, 3), 255, dtype=np.uint8)
    for index, line in enumerate(text_lines):
        cv2.putText(
            panel,
            line,
            (4, 18 + index * 16),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.40,
            (0, 0, 0),
            1,
            cv2.LINE_AA,
        )
    return panel


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset")
    parser.add_argument("--out", type=Path, default=TOOL_ROOT / "out")
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args(argv)

    samples = select_samples(args.data)
    if not samples:
        print("error: no heavy samples found", file=sys.stderr)
        return 2

    print("selection (GT-only, largest bend*(0.35+gutter)):")
    for sample in samples:
        warp = sample["warp"]
        print(
            f"  {sample['id']:<14} score {sample['score']:.4f}  bend {warp['bend']:.4f} "
            f"gutter {warp['gutter']:.4f} tilt {warp['tilt_deg']:.2f} yaw {warp['yaw_deg']:.2f}"
        )

    rows = []
    panels_sx = []
    panels_sy = []
    span = 0.5
    for sample in samples:
        gt = sample["gt"]
        _, mesh = an.load_sample(args.data, sample["id"])
        label_lines = [sample["id"], f"bend {sample['warp']['bend']:.3f}",
                       f"gutter {sample['warp']['gutter']:.3f}"]
        label_sx = [label_panel(label_lines, PANEL + HEADER)]
        label_sy = [label_panel(label_lines, PANEL + HEADER)]
        row_sx = []
        row_sy = []
        gt_compression = None
        for model in MODELS:
            page_maps = None
            if model == "homography":
                predicted = predicted_for(model, gt, mesh)
                flat, _ = an.flat_grid(gt)
                cells = local_scale_maps(predicted, flat)
                cells["flat"] = flat
                step = flat[0, 1, 0] - flat[0, 0, 0]
                cells["gt_compression"] = (
                    np.linalg.norm(np.diff(mesh, axis=1), axis=2) / step
                )
                page_maps = cells
                row = {
                    "id": sample["id"],
                    "model": model,
                    "sx": an.quantiles(cells["sx"]),
                    "sy": an.quantiles(cells["sy"]),
                    "correlation": an.scale_correlation(cells),
                }
            else:
                page_maps = an.scale_maps(
                    build_map(model, Contour(**gt["contour"]), tuple(gt["image_size"])),
                    gt,
                    mesh,
                )
                row = {
                    "id": sample["id"],
                    "model": model,
                    "sx": an.quantiles(page_maps["sx"]),
                    "sy": an.quantiles(page_maps["sy"]),
                    "correlation": an.scale_correlation(page_maps),
                }
            gt_compression = page_maps["gt_compression"]
            rows.append(row)
            row_sx.append(
                color_panel(
                    page_maps["sx"],
                    f"{model} sx  med {row['sx']['median']:.3f} r {row['correlation']:+.2f}",
                    span,
                )
            )
            row_sy.append(
                color_panel(page_maps["sy"], f"{model} sy  med {row['sy']['median']:.3f}", span)
            )
        row_sx.append(
            color_panel(
                gt_compression,
                f"GT horizontal image compression  med {np.median(gt_compression):.3f}",
                span,
            )
        )
        row_sy.append(color_panel(gt_compression, "GT compression (reference)", span))
        panels_sx.append(np.hstack([label_sx[0]] + row_sx))
        panels_sy.append(np.hstack([label_sy[0]] + row_sy))

    args.out.mkdir(parents=True, exist_ok=True)
    sx_path = args.out / "scale_sx_heavy.png"
    sy_path = args.out / "scale_sy_heavy.png"
    cv2.imwrite(str(sx_path), np.vstack(panels_sx))
    cv2.imwrite(str(sy_path), np.vstack(panels_sy))
    print(f"\nwrote {sx_path}")
    print(f"wrote {sy_path}")
    print("colour scale: diverging around 1.0, clipped at +/-0.5 (blue = compressed, red = stretched)")

    print()
    header = (
        f"{'sample':<14} {'model':<12} "
        f"{'sx_p1':>7} {'sx_med':>7} {'sx_p99':>7} "
        f"{'sy_p1':>7} {'sy_med':>7} {'sy_p99':>7} {'r(curl)':>8}"
    )
    print(header)
    print("-" * len(header))
    for row in rows:
        print(
            f"{row['id']:<14} {row['model']:<12} "
            f"{row['sx']['p1']:>7.3f} {row['sx']['median']:>7.3f} {row['sx']['p99']:>7.3f} "
            f"{row['sy']['p1']:>7.3f} {row['sy']['median']:>7.3f} {row['sy']['p99']:>7.3f} "
            f"{row['correlation']:>+8.3f}"
        )

    print()
    print("ring split for the selected samples (A1 fit, global):")
    header = (
        f"{'sample':<14} {'model':<12} {'rms':>8} {'rms_ring':>9} {'rms_int':>8} "
        f"{'ring_share':>11} {'asp':>7} {'hcv':>7} {'hcv_int':>8}"
    )
    print(header)
    print("-" * len(header))
    for sample in samples:
        gt = sample["gt"]
        _, mesh = an.load_sample(args.data, sample["id"])
        for model in MODELS:
            if model == "homography":
                flat, _ = an.flat_grid(gt)
                split = fidelity_ring_split(an.homography_prediction(gt, mesh), flat)
                out = {
                    "rms": split.stats.rms_px,
                    "rms_ring": split.rms_ring,
                    "rms_int": split.rms_interior,
                    "ring_share": split.ring_share,
                    "asp": split.stats.aspect_ratio,
                    "hcv": split.stats.horizontal_scale_cv,
                    "hcv_int": split.horizontal_scale_cv_interior,
                }
            else:
                page = build_map(model, Contour(**gt["contour"]), tuple(gt["image_size"]))
                split, _ = an.fidelity_of(page, gt, mesh)
                out = {
                    "rms": split.stats.rms_px,
                    "rms_ring": split.rms_ring,
                    "rms_int": split.rms_interior,
                    "ring_share": split.ring_share,
                    "asp": split.stats.aspect_ratio,
                    "hcv": split.stats.horizontal_scale_cv,
                    "hcv_int": split.horizontal_scale_cv_interior,
                }
            print(
                f"{sample['id']:<14} {model:<12} {out['rms']:>8.3f} {out['rms_ring']:>9.3f} "
                f"{out['rms_int']:>8.3f} {out['ring_share']:>11.3f} {out['asp']:>7.4f} "
                f"{out['hcv']:>7.4f} {out['hcv_int']:>8.4f}"
            )

    if args.json is not None:
        payload = {
            "schema": 1,
            "protocol": "docs/adr/006-fidelity-analysis.md section 5",
            "selection": [
                {"id": s["id"], "score": s["score"], "warp": s["warp"]} for s in samples
            ],
            "rows": rows,
        }
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        print(f"wrote {args.json}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
