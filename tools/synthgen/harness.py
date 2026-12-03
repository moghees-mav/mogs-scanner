"""Metrics harness: 4-corner homography baseline, broken out by difficulty tier."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image

from metrics import (
    apply_homography,
    contour_polygon,
    control_point_error,
    corner_quad,
    find_tesseract,
    levenshtein,
    mask_iou,
    mesh_sample,
    normalise_ocr_text,
    run_tesseract,
    straightness_rms_px,
)

TOOL_ROOT = Path(__file__).resolve().parent
TIER_ORDER = ("mild", "moderate", "heavy")


def _load_rgb(path: Path) -> np.ndarray:
    with Image.open(path) as img:
        return np.asarray(img.convert("RGB"), dtype=np.uint8)


def homography_baseline(gt: dict) -> np.ndarray:
    """Flat page rectangle -> image 4-corner quad, from the GT contour corners."""
    fw, fh = gt["flat_size"]
    w, h = gt["image_size"]
    flat = np.float32([[0, 0], [fw - 1, 0], [fw - 1, fh - 1], [0, fh - 1]])
    quad = corner_quad(gt["corners"], (w, h)).astype(np.float32)
    return cv2.getPerspectiveTransform(flat, quad)


def evaluate_sample(
    gt: dict,
    mesh: np.ndarray,
    image_rgb: np.ndarray,
    tesseract: str | None,
    ocr_enabled: bool,
) -> dict:
    fw, fh = gt["flat_size"]
    image_size = tuple(gt["image_size"])
    hmat = homography_baseline(gt)
    hinv = np.linalg.inv(hmat)

    line_errors = []
    for line in gt["text_lines"]:
        if line["x1"] - line["x0"] < 40:
            continue
        xs = np.linspace(line["x0"], line["x1"], 25)
        ys = np.full_like(xs, line["y"], dtype=np.float64)
        image_points = mesh_sample(mesh, (fw, fh), xs, ys)
        flat_points = apply_homography(hinv, image_points)
        line_errors.append(straightness_rms_px(flat_points))
    if not line_errors:
        raise ValueError(f"{gt['id']}: no usable text lines")

    gt_polygon = contour_polygon(gt["contour"], image_size)
    quad = corner_quad(gt["corners"], image_size)
    iou = mask_iou(gt_polygon, quad, image_size)
    cp_error = control_point_error(gt["contour"], (fw, fh), hmat, image_size)

    result = {
        "id": gt["id"],
        "tier": gt["tier"],
        "seed": gt["seed"],
        "straightness_rms_px": float(np.mean(line_errors)),
        "straightness_median_px": float(np.median(line_errors)),
        "straightness_p95_px": float(np.percentile(line_errors, 95)),
        "mask_iou": iou,
        "control_point_rms_px": cp_error,
        "ocr_cer": None,
    }

    if ocr_enabled and tesseract:
        dewarped = cv2.warpPerspective(
            image_rgb, hinv, (fw, fh), flags=cv2.INTER_CUBIC,
            borderMode=cv2.BORDER_CONSTANT, borderValue=(255, 255, 255),
        )
        x0, y0, x1, y1 = gt["text_region"]
        pad = 8
        crop = dewarped[
            max(0, y0 - pad):min(fh, y1 + pad),
            max(0, x0 - pad):min(fw, x1 + pad),
        ]
        ocr_text = normalise_ocr_text(run_tesseract(crop, tesseract))
        target = normalise_ocr_text(gt["gt_text"])
        result["ocr_cer"] = float(levenshtein(target, ocr_text)) / max(1, len(target))
        result["ocr_chars"] = len(target)
        result["ocr_distance"] = levenshtein(target, ocr_text)
    return result


def _mean(values: list[float]) -> float:
    return float(np.mean(values)) if values else float("nan")


def summarise(samples: list[dict]) -> dict:
    by_tier: dict[str, dict] = {}
    for tier in TIER_ORDER:
        rows = [row for row in samples if row["tier"] == tier]
        if not rows:
            continue
        ocr_rows = [row for row in rows if row.get("ocr_cer") is not None]
        ocr_cer = None
        if ocr_rows:
            total_chars = sum(row.get("ocr_chars", 0) for row in ocr_rows)
            total_distance = sum(row.get("ocr_distance", 0) for row in ocr_rows)
            ocr_cer = (total_distance / total_chars) if total_chars else None
        by_tier[tier] = {
            "images": len(rows),
            "straightness_rms_px": _mean([row["straightness_rms_px"] for row in rows]),
            "straightness_median_px": _mean([row["straightness_median_px"] for row in rows]),
            "straightness_p95_px": float(
                np.percentile([row["straightness_rms_px"] for row in rows], 95)
            ),
            "mask_iou": _mean([row["mask_iou"] for row in rows]),
            "control_point_rms_px": _mean([row["control_point_rms_px"] for row in rows]),
            "ocr_cer": ocr_cer,
        }
    return {"by_tier": by_tier, "overall": {
        "images": len(samples),
        "straightness_rms_px": _mean([row["straightness_rms_px"] for row in samples]),
        "mask_iou": _mean([row["mask_iou"] for row in samples]),
        "control_point_rms_px": _mean([row["control_point_rms_px"] for row in samples]),
    }}


def evaluate_dataset(data_dir: Path, ocr_mode: str = "auto", limit: int | None = None) -> dict:
    manifest = json.loads((data_dir / "manifest.json").read_text(encoding="utf-8"))
    samples = manifest["samples"][: int(limit)] if limit else manifest["samples"]
    tesseract = find_tesseract()
    ocr_enabled = ocr_mode == "on" or (ocr_mode == "auto" and tesseract is not None)
    if ocr_mode == "on" and not tesseract:
        print("warning: --ocr on requested but tesseract is not on PATH; OCR will be skipped",
              file=sys.stderr)
        ocr_enabled = False
    if not ocr_enabled:
        reason = "Tesseract not installed" if not tesseract else "disabled"
        print(f"OCR CER: skipped ({reason})")

    rows = []
    for position, entry in enumerate(samples, start=1):
        gt = json.loads((data_dir / entry["gt"]).read_text(encoding="utf-8"))
        with np.load(data_dir / entry["mesh"]) as data:
            mesh = np.asarray(data["flat_to_image"], dtype=np.float64)
        image = _load_rgb(data_dir / entry["image"])
        rows.append(evaluate_sample(gt, mesh, image, tesseract, ocr_enabled))
        if position % 20 == 0 or position == len(samples):
            print(f"evaluated {position}/{len(samples)}", flush=True)
    summary = summarise(rows)
    return {
        "schema": 1,
        "dataset": str(data_dir),
        "config_sha256": manifest.get("config_sha256"),
        "dataset_sha256": manifest.get("dataset_sha256"),
        "baseline": "4-corner homography",
        "ocr": {
            "enabled": ocr_enabled,
            "tesseract": tesseract,
        },
        "summary": summary,
        "samples": rows,
    }


def _fmt(value: float | None, digits: int = 3) -> str:
    if value is None:
        return "skipped"
    return f"{value:.{digits}f}"


def print_table(result: dict) -> None:
    print()
    print("Synthetic curved-page baseline: 4-corner homography")
    print("Straightness = RMS px of GT text-line points after baseline dewarp (primary metric)")
    print()
    header = (
        f"{'tier':<10} {'images':>6} {'straightness':>12} {'median':>8} "
        f"{'p95':>8} {'mask IoU':>9} {'ctrl pt':>8} {'OCR CER':>8}"
    )
    print(header)
    print("-" * len(header))
    for tier in TIER_ORDER:
        row = result["summary"]["by_tier"].get(tier)
        if not row:
            continue
        print(
            f"{tier:<10} {row['images']:>6} {row['straightness_rms_px']:>12.3f} "
            f"{row['straightness_median_px']:>8.3f} {row['straightness_p95_px']:>8.3f} "
            f"{row['mask_iou']:>9.4f} {row['control_point_rms_px']:>8.3f} "
            f"{_fmt(row['ocr_cer']):>8}"
        )
    overall = result["summary"]["overall"]
    print("-" * len(header))
    print(
        f"{'overall':<10} {overall['images']:>6} {overall['straightness_rms_px']:>12.3f} "
        f"{'':>8} {'':>8} {overall['mask_iou']:>9.4f} "
        f"{overall['control_point_rms_px']:>8.3f} {'':>8}"
    )
    print()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=TOOL_ROOT / "out" / "dataset")
    parser.add_argument("--json", type=Path, default=None,
                        help="write full per-sample metrics as JSON")
    parser.add_argument("--ocr", choices=("auto", "on", "off"), default="auto")
    parser.add_argument("--limit", type=int, default=None)
    args = parser.parse_args(argv)

    result = evaluate_dataset(args.data, ocr_mode=args.ocr, limit=args.limit)
    print_table(result)
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(result, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        print(f"wrote {args.json}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
