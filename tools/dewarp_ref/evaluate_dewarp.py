"""Evaluate the T-04 dewarp reference on the synthetic set against the T-03 baseline.

For each sample this runs the metric twice - clean GT contour and contour jittered with Gaussian
sigma 1.5 image px (fixed per-sample seed) - and prints straightness RMS per tier next to the
4-corner homography baseline. The metric is the T-03 one (25 samples per GT text line, total
least squares perpendicular RMS, flat-page pixels), so the columns are directly comparable.
The protocol, including the jitter model, is frozen in docs/adr/005-dewarp-math.md section 8.

Usage:
    python tools/dewarp_ref/evaluate_dewarp.py --data tools/synthgen/out/dataset
    ... --limit 12 --json tools/synthgen/out/dewarp_ref/eval.json
    ... --render 3 --out tools/synthgen/out/dewarp_ref
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

from metrics import (  # noqa: E402
    apply_homography,
    corner_quad,
    mesh_sample,
    straightness_rms_px,
)
from reference_dewarp import (  # noqa: E402
    ASPECT_AUTO,
    Contour,
    DewarpError,
    DewarpMap,
)

import harness  # noqa: E402

TIER_ORDER = ("mild", "moderate", "heavy")
JITTER_SIGMA_PX = 1.5
LINES_MIN_WIDTH_PX = 40.0
LINE_SAMPLES = 25


def jitter_seed(sample_id: str) -> int:
    digest = hashlib.sha256(f"dewarp-jitter:{sample_id}".encode("utf-8")).digest()
    return int.from_bytes(digest[:8], "big")


def jitter_contour(contour: dict, image_size: tuple[int, int], sample_id: str) -> Contour:
    """Apply the frozen jitter model (ADR 005 section 8); corners stay shared."""
    width, height = (float(image_size[0]), float(image_size[1]))
    rng = np.random.Generator(np.random.PCG64(jitter_seed(sample_id)))
    scale = np.array([width, height], dtype=np.float64)

    top = np.asarray(contour["top"], dtype=np.float64)
    bottom = np.asarray(contour["bottom"], dtype=np.float64)
    top = top + rng.normal(0.0, JITTER_SIGMA_PX, size=top.shape) / scale
    bottom = bottom + rng.normal(0.0, JITTER_SIGMA_PX, size=bottom.shape) / scale

    left = None
    right = None
    if contour.get("left") is not None:
        left = np.asarray(contour["left"], dtype=np.float64)
        left = left + rng.normal(0.0, JITTER_SIGMA_PX, size=left.shape) / scale
    if contour.get("right") is not None:
        right = np.asarray(contour["right"], dtype=np.float64)
        right = right + rng.normal(0.0, JITTER_SIGMA_PX, size=right.shape) / scale

    # Corners are one physical point each; Contour snaps the side endpoints to these.
    return Contour(top, bottom, left, right)


def _text_line_points(gt: dict, mesh: np.ndarray) -> list[np.ndarray]:
    flat_width, flat_height = gt["flat_size"]
    points = []
    for line in gt["text_lines"]:
        if line["x1"] - line["x0"] < LINES_MIN_WIDTH_PX:
            continue
        xs = np.linspace(line["x0"], line["x1"], LINE_SAMPLES)
        ys = np.full_like(xs, float(line["y"]), dtype=np.float64)
        points.append(mesh_sample(mesh, (flat_width, flat_height), xs, ys))
    if not points:
        raise ValueError(f"{gt['id']}: no usable text lines")
    return points


def baseline_straightness(
    gt: dict, mesh: np.ndarray, corners_normalized: np.ndarray | None = None
) -> float:
    """The T-03 baseline: undo the 4-corner homography, measure flat-page straightness.

    With ``corners_normalized`` the homography is rebuilt from those corners instead of the GT
    corners, which is the fair baseline for a jittered contour.
    """
    if corners_normalized is None:
        homography = harness.homography_baseline(gt)
    else:
        import cv2

        flat_width, flat_height = gt["flat_size"]
        width, height = gt["image_size"]
        flat = np.float32(
            [
                [0.0, 0.0],
                [flat_width - 1.0, 0.0],
                [flat_width - 1.0, flat_height - 1.0],
                [0.0, flat_height - 1.0],
            ]
        )
        quad = np.asarray(corners_normalized, dtype=np.float64) * (width, height)
        homography = cv2.getPerspectiveTransform(flat, quad.astype(np.float32))
    inverse = np.linalg.inv(homography)
    errors = [
        straightness_rms_px(apply_homography(inverse, image_points))
        for image_points in _text_line_points(gt, mesh)
    ]
    return float(np.mean(errors))


def dewarp_straightness(
    page: DewarpMap, gt: dict, mesh: np.ndarray
) -> tuple[float, float]:
    """Map GT text lines through the inverse dewarp and measure straightness."""
    flat_width, flat_height = gt["flat_size"]
    errors = []
    worst_residual = 0.0
    for image_points in _text_line_points(gt, mesh):
        uv, residual = page.invert(image_points)
        worst_residual = max(worst_residual, float(residual.max()))
        flat = np.stack(
            [uv[:, 0] * (flat_width - 1), uv[:, 1] * (flat_height - 1)], axis=1
        )
        errors.append(straightness_rms_px(flat))
    return float(np.mean(errors)), worst_residual


def evaluate_sample(
    dataset: Path, sample_id: str, render_dir: Path | None, render_budget: dict
) -> dict:
    gt = json.loads((dataset / "gt" / f"{sample_id}.json").read_text(encoding="utf-8"))
    mesh = np.load(dataset / "mesh" / f"{sample_id}.npz")["flat_to_image"]
    image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))

    row = {
        "id": gt["id"],
        "tier": gt["tier"],
        "baseline_rms_px": baseline_straightness(gt, mesh),
    }

    clean = DewarpMap(Contour(**gt["contour"]), image_size, ASPECT_AUTO)
    clean_rms, clean_residual = dewarp_straightness(clean, gt, mesh)
    row["clean_rms_px"] = clean_rms
    row["clean_max_invert_residual_px"] = clean_residual
    row["clean_output"] = [clean.output_size.width, clean.output_size.height]

    jittered_contour = jitter_contour(gt["contour"], image_size, gt["id"])
    jittered = DewarpMap(jittered_contour, image_size, ASPECT_AUTO)
    jitter_rms, jitter_residual = dewarp_straightness(jittered, gt, mesh)
    row["jittered_rms_px"] = jitter_rms
    row["jittered_max_invert_residual_px"] = jitter_residual
    row["jittered_output"] = [jittered.output_size.width, jittered.output_size.height]
    jittered_corners = np.array(
        [
            jittered_contour.top[0],
            jittered_contour.top[-1],
            jittered_contour.bottom[-1],
            jittered_contour.bottom[0],
        ]
    )
    row["baseline_jittered_rms_px"] = baseline_straightness(gt, mesh, jittered_corners)

    if render_dir is not None and render_budget.get(gt["tier"], 0) > 0:
        import cv2

        source = cv2.imread(str(dataset / "images" / f"{gt['id']}.png"))
        if source is None:
            raise RuntimeError(f"cannot read image for {gt['id']}")
        rendered = clean.render(source)
        render_dir.mkdir(parents=True, exist_ok=True)
        cv2.imwrite(str(render_dir / f"{gt['id']}_dewarp.png"), rendered)
        cv2.imwrite(str(render_dir / f"{gt['id']}_source.png"), source)
        render_budget[gt["tier"]] -= 1

    return row


def summarise(rows: list[dict]) -> dict:
    table = {}
    for tier in TIER_ORDER:
        tier_rows = [row for row in rows if row["tier"] == tier]
        if not tier_rows:
            continue
        table[tier] = {
            "images": len(tier_rows),
            "baseline_rms_px": float(np.mean([r["baseline_rms_px"] for r in tier_rows])),
            "baseline_jittered_rms_px": float(
                np.mean([r["baseline_jittered_rms_px"] for r in tier_rows])
            ),
            "clean_rms_px": float(np.mean([r["clean_rms_px"] for r in tier_rows])),
            "jittered_rms_px": float(np.mean([r["jittered_rms_px"] for r in tier_rows])),
            "clean_p95_rms_px": float(np.percentile([r["clean_rms_px"] for r in tier_rows], 95)),
            "jittered_p95_rms_px": float(
                np.percentile([r["jittered_rms_px"] for r in tier_rows], 95)
            ),
            "clean_max_invert_residual_px": float(
                max(r["clean_max_invert_residual_px"] for r in tier_rows)
            ),
            "jittered_max_invert_residual_px": float(
                max(r["jittered_max_invert_residual_px"] for r in tier_rows)
            ),
        }
    if rows:
        table["overall"] = {
            "images": len(rows),
            "baseline_rms_px": float(np.mean([r["baseline_rms_px"] for r in rows])),
            "baseline_jittered_rms_px": float(
                np.mean([r["baseline_jittered_rms_px"] for r in rows])
            ),
            "clean_rms_px": float(np.mean([r["clean_rms_px"] for r in rows])),
            "jittered_rms_px": float(np.mean([r["jittered_rms_px"] for r in rows])),
        }
    return table


def _print_table(table: dict) -> None:
    header = (
        f"{'tier':<9} {'n':>4} {'homography':>11} {'dewarp clean':>13} "
        f"{'homog jitter':>13} {'dewarp jitter':>14}"
    )
    print(header)
    print("-" * len(header))
    for tier in TIER_ORDER + ("overall",):
        if tier not in table:
            continue
        row = table[tier]
        print(
            f"{tier:<9} {row['images']:>4} {row['baseline_rms_px']:>11.3f} "
            f"{row['clean_rms_px']:>13.3f} {row['baseline_jittered_rms_px']:>13.3f} "
            f"{row['jittered_rms_px']:>14.3f}"
        )
    print()
    print("straightness RMS in flat-page pixels (lower is better); jitter = sigma 1.5 px")
    print("'homog jitter' uses the same jittered corners the dewarp sees, for a fair baseline")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset",
        help="dataset directory produced by tools/synthgen/generate.py",
    )
    parser.add_argument("--limit", type=int, default=None, help="evaluate only the first N samples")
    parser.add_argument("--json", type=Path, default=None, help="write per-sample + summary JSON")
    parser.add_argument(
        "--render", type=int, default=0,
        help="also dewarp and write up to N images, one per tier of these (debug only)",
    )
    parser.add_argument(
        "--out", type=Path, default=TOOL_ROOT / "out", help="output directory for --render"
    )
    args = parser.parse_args(argv)

    images = sorted((args.data / "gt").glob("*.json"))
    if not images:
        print(f"error: no samples under {args.data}", file=sys.stderr)
        return 2
    if args.limit is not None:
        images = images[: args.limit]

    render_budget = {}
    render_dir = None
    if args.render > 0:
        render_dir = args.out
        render_budget = {"mild": 1, "moderate": 1, "heavy": 1}

    rows = []
    failures = 0
    for index, gt_path in enumerate(images, start=1):
        sample_id = gt_path.stem
        try:
            row = evaluate_sample(args.data, sample_id, render_dir, render_budget)
        except (DewarpError, ValueError, RuntimeError) as exc:
            failures += 1
            print(f"error: {sample_id}: {exc}", file=sys.stderr)
            continue
        rows.append(row)
        if index % 25 == 0 or index == len(images):
            print(f"  {index}/{len(images)} samples", file=sys.stderr)

    if not rows:
        print("error: no sample evaluated", file=sys.stderr)
        return 1

    table = summarise(rows)
    _print_table(table)
    print(f"\nsamples: {len(rows)}  failures: {failures}")

    if args.json is not None:
        payload = {
            "schema": 1,
            "dataset": str(args.data),
            "metric": "T-03 straightness RMS, flat-page pixels, 25 points per text line",
            "jitter": {"sigma_px": JITTER_SIGMA_PX, "seed": "sha256('dewarp-jitter:'+id)[:8]"},
            "summary": table,
            "samples": rows,
        }
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        print(f"wrote {args.json}")

    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
