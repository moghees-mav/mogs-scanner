"""Step 4 of T-04c: contact sheet for the human visual check (ADR 006 section 8).

Six heavy samples, one row each, three panels side by side:

1. the ground-truth flat page (the generator's own pre-warp render),
2. the shipped C0 dewarp output,
3. the best candidate's output (``--best``, default: the candidate with the lowest mean heavy
   clean fidelity RMS in the evaluation JSON),

each overlaid with the **same** GT grid (lines at flat-page fractions k/8), mapped through the GT
mesh and that panel's inverse map. A correct dewarp shows straight, evenly spaced, axis-aligned
lines.

Usage:
    python tools/dewarp_ref/make_contact_sheet.py --data tools/synthgen/out/dataset \
        --eval tools/dewarp_ref/out/candidates.json --best c1 --out tools/dewarp_ref/out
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
from candidates import CANDIDATE_NAMES, build_map  # noqa: E402
from metrics import mesh_sample  # noqa: E402
from reference_dewarp import Contour  # noqa: E402

HEAVY_SAMPLES = 6
GRID_LINES = 8
GRID_SAMPLES = 120
CELL = (430, 500)
HEADER = 26
GRID_COLOUR = (40, 40, 210)
GRID_COLOUR_STRONG = (10, 10, 120)


def select_samples(dataset: Path, eval_json: Path | None) -> list[str]:
    """Three by GT-only curl severity (ADR 006 5.2) plus three by C0 clean heavy RMS."""
    from decompose_error import select_samples as curl_selection

    chosen = [entry["id"] for entry in curl_selection(dataset)]
    if eval_json is None or not eval_json.exists():
        for path in sorted((dataset / "gt").glob("*_heavy.json")):
            if path.stem not in chosen:
                chosen.append(path.stem)
            if len(chosen) >= HEAVY_SAMPLES:
                break
        return chosen[:HEAVY_SAMPLES]

    payload = json.loads(eval_json.read_text(encoding="utf-8"))
    heavy = [
        row
        for row in payload["samples"]
        if row["model"] == "c0" and row["mode"] == "clean" and row["tier"] == "heavy"
    ]
    heavy.sort(key=lambda row: (-row["rms"], row["id"]))
    for row in heavy:
        if row["id"] not in chosen:
            chosen.append(row["id"])
        if len(chosen) >= HEAVY_SAMPLES:
            break
    return chosen[:HEAVY_SAMPLES]


def best_candidate(eval_json: Path | None, explicit: str | None) -> str:
    if explicit is not None:
        key = explicit.lower()
        if key not in CANDIDATE_NAMES:
            raise SystemExit(f"--best must be one of {CANDIDATE_NAMES}")
        return key
    if eval_json is None or not eval_json.exists():
        return "c1"
    payload = json.loads(eval_json.read_text(encoding="utf-8"))
    summary = payload["summary"]["heavy"]["clean"]
    candidates = [name for name in CANDIDATE_NAMES if name in summary]
    return min(candidates, key=lambda name: summary[name]["rms"])


def dewarp_grid(page, gt: dict, mesh: np.ndarray) -> list[np.ndarray]:
    """The GT grid lines of flat-page fractions k/8, in this map's **output** pixels."""
    flat_width, flat_height = (float(gt["flat_size"][0]), float(gt["flat_size"][1]))
    out_w, out_h = page.output_size.width, page.output_size.height
    lines = []
    for index in range(GRID_LINES + 1):
        fraction = index / GRID_LINES
        ys = np.linspace(0.0, flat_height - 1.0, GRID_SAMPLES)
        xs = np.full(GRID_SAMPLES, fraction * (flat_width - 1.0))
        image_points = mesh_sample(mesh, (flat_width, flat_height), xs, ys)
        uv, _ = page.invert(image_points)
        lines.append(
            np.stack([uv[:, 0] * (out_w - 1.0), uv[:, 1] * (out_h - 1.0)], axis=1)
        )

        xs = np.linspace(0.0, flat_width - 1.0, GRID_SAMPLES)
        ys = np.full(GRID_SAMPLES, fraction * (flat_height - 1.0))
        image_points = mesh_sample(mesh, (flat_width, flat_height), xs, ys)
        uv, _ = page.invert(image_points)
        lines.append(
            np.stack([uv[:, 0] * (out_w - 1.0), uv[:, 1] * (out_h - 1.0)], axis=1)
        )
    return lines


def draw_lines(image: np.ndarray, lines: list[np.ndarray], scale: float = 1.0) -> np.ndarray:
    output = image.copy()
    for index, line in enumerate(lines):
        points = np.round(np.asarray(line) * scale).astype(np.int32)
        colour = GRID_COLOUR_STRONG if index % 2 == 0 else GRID_COLOUR
        thickness = 2 if index % 2 == 0 else 1
        cv2.polylines(output, [points.reshape(-1, 1, 2)], False, colour, thickness, cv2.LINE_AA)
    return output


def fit_panel(image: np.ndarray, title: str) -> np.ndarray:
    """Scale to the cell, centred on white, with a title strip."""
    cell_w, cell_h = CELL
    body_h = cell_h - HEADER
    height, width = image.shape[:2]
    scale = min(cell_w / float(width), body_h / float(height))
    resized = cv2.resize(
        image,
        (max(1, int(round(width * scale))), max(1, int(round(height * scale)))),
        interpolation=cv2.INTER_AREA,
    )
    panel = np.full((cell_h, cell_w, 3), 255, dtype=np.uint8)
    y0 = HEADER + (body_h - resized.shape[0]) // 2
    x0 = (cell_w - resized.shape[1]) // 2
    panel[y0 : y0 + resized.shape[0], x0 : x0 + resized.shape[1]] = resized
    cv2.putText(panel, title, (5, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (0, 0, 0), 1, cv2.LINE_AA)
    return panel


def grid_in_flat(gt: dict) -> list[np.ndarray]:
    flat_width, flat_height = (float(gt["flat_size"][0]), float(gt["flat_size"][1]))
    lines = []
    for index in range(GRID_LINES + 1):
        fraction = index / GRID_LINES
        lines.append(
            np.array(
                [
                    [fraction * (flat_width - 1.0), 0.0],
                    [fraction * (flat_width - 1.0), flat_height - 1.0],
                ]
            )
        )
        lines.append(
            np.array(
                [
                    [0.0, fraction * (flat_height - 1.0)],
                    [flat_width - 1.0, fraction * (flat_height - 1.0)],
                ]
            )
        )
    return lines


def per_sample_metrics(eval_json: Path | None) -> dict:
    """``{(id, model, mode): {rms, hcv, asp}}`` from the evaluation JSON, for the captions."""
    if eval_json is None or not eval_json.exists():
        return {}
    payload = json.loads(eval_json.read_text(encoding="utf-8"))
    metrics = {}
    for row in payload["samples"]:
        metrics[(row["id"], row["model"], row["mode"])] = {
            "rms": row.get("rms"),
            "hcv": row.get("hcv"),
            "asp": row.get("asp"),
        }
    return metrics


def caption_metrics(metrics: dict, sample_id: str, model: str) -> str:
    entry = metrics.get((sample_id, model, "clean"))
    if not entry or entry.get("rms") is None:
        return ""
    return f"  rms {entry['rms']:.1f} hcv {entry['hcv']:.3f} asp {entry['asp']:.3f}"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset")
    parser.add_argument("--config", type=Path, default=SYNTHGEN_ROOT / "configs" / "dataset.json")
    parser.add_argument("--eval", type=Path, default=TOOL_ROOT / "out" / "candidates.json")
    parser.add_argument("--best", type=str, default=None)
    parser.add_argument("--out", type=Path, default=TOOL_ROOT / "out")
    args = parser.parse_args(argv)

    from config import load_config, sample_specs
    from render import render_flat_page

    config = load_config(args.config)
    specs = {spec.sample_id: spec for spec in sample_specs(config)}
    best = best_candidate(args.eval, args.best)
    sample_ids = select_samples(args.data, args.eval)
    metrics = per_sample_metrics(args.eval)
    print(f"contact sheet: best candidate = {best}")
    print(f"samples: {', '.join(sample_ids)}")

    rows = []
    for sample_id in sample_ids:
        gt, mesh = an.load_sample(args.data, sample_id)
        image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))
        contour = Contour(**gt["contour"])
        source = cv2.imread(str(args.data / "images" / f"{sample_id}.png"))
        if source is None:
            print(f"error: cannot read {sample_id} image", file=sys.stderr)
            return 1

        flat_page = render_flat_page(specs[sample_id], config)
        flat_bgr = cv2.cvtColor(flat_page.rgb, cv2.COLOR_RGB2BGR)
        flat_panel = draw_lines(flat_bgr, grid_in_flat(gt))

        c0 = build_map("c0", contour, image_size)
        c0_image = draw_lines(c0.render(source), dewarp_grid(c0, gt, mesh))
        candidate = build_map(best, contour, image_size)
        candidate_image = draw_lines(candidate.render(source), dewarp_grid(candidate, gt, mesh))

        panels = [
            fit_panel(flat_panel, f"GT flat page  {flat_bgr.shape[1]}x{flat_bgr.shape[0]}"
                                  f"  asp {flat_bgr.shape[1] / flat_bgr.shape[0]:.3f}"),
            fit_panel(c0_image, f"c0  {c0.output_size.width}x{c0.output_size.height}"
                                f"{caption_metrics(metrics, sample_id, 'c0')}"),
            fit_panel(candidate_image,
                      f"{best}  {candidate.output_size.width}x{candidate.output_size.height}"
                      f"{caption_metrics(metrics, sample_id, best)}"),
        ]
        strip = np.hstack(panels)
        label = np.full((HEADER, strip.shape[1], 3), 235, dtype=np.uint8)
        cv2.putText(
            label,
            f"{sample_id}   tier heavy   bend {gt['warp']['bend']:.3f}   "
            f"gutter {gt['warp']['gutter']:.3f}   tilt {gt['warp']['tilt_deg']:.1f}   "
            f"yaw {gt['warp']['yaw_deg']:.1f}",
            (6, 18),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.46,
            (0, 0, 0),
            1,
            cv2.LINE_AA,
        )
        rows.append(np.vstack([label, strip]))
        print(
            f"  {sample_id}: c0 {c0.output_size.width}x{c0.output_size.height}, "
            f"{best} {candidate.output_size.width}x{candidate.output_size.height}"
        )

    sheet = np.vstack(rows)
    title = np.full((HEADER, sheet.shape[1], 3), 255, dtype=np.uint8)
    cv2.putText(
        title,
        "T-04c contact sheet: GT flat page vs c0 vs best candidate, GT grid at k/8 "
        "(straight, evenly spaced, axis-aligned = correct)",
        (6, 18),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.46,
        (0, 0, 0),
        1,
        cv2.LINE_AA,
    )
    sheet = np.vstack([title, sheet])

    args.out.mkdir(parents=True, exist_ok=True)
    path = args.out / "contact_sheet_heavy.png"
    cv2.imwrite(str(path), sheet)
    print(f"\nwrote {path}  ({sheet.shape[1]}x{sheet.shape[0]})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
