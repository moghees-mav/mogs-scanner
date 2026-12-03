"""Step 1 metric controls for T-04c (ADR 006 section 4).

Three controls must pass before any new candidate number is interpreted:

(a) the exact inverse of the GT mesh, used as a "perfect dewarp", must score RMS ~ 0,
    aspect ~ 1.000, hcv ~ 0 through the *unmodified* A1 inversion and fit;
    a second variant uses the analytic generator map instead of the mesh;
(b) a synthetic page with pure uniform scale must do the same;
(c) a perspective-only sample (the generator's own ``WarpParams.flat()`` — no bend, no gutter)
    must score ~ 0 for the 4-corner homography, because a plane page under a pinhole camera is
    exactly a homography.

Nothing in ``tools/synthgen/`` is modified; the controls use its existing classes.

Usage:
    python tools/dewarp_ref/metric_controls.py --data tools/synthgen/out/dataset
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import analysis as an  # noqa: E402
import evaluate_dewarp as ed  # noqa: E402
from fidelity import fidelity_ring_split  # noqa: E402
from reference_dewarp import ASPECT_AUTO, Contour, DewarpMap  # noqa: E402

SAMPLES_FOR_ANALYTIC = ("0150_heavy", "0100_moderate", "0030_mild")


class BilinearMeshMap:
    """The GT mesh itself, read as a forward map: ``(u, v) -> image px`` by bilinear interpolation.

    Its exact inverse at the 65x65 grid nodes is the grid, so it is the "perfect dewarp" of
    control (a). It is inverted with ``DewarpMap.invert`` bound as an unbound method, so the code
    under test is the shipped inverter, not a copy.
    """

    def __init__(self, mesh: np.ndarray) -> None:
        self.mesh = np.asarray(mesh, dtype=np.float64)
        self._rows, self._cols = self.mesh.shape[:2]

    # The shipped inverter, bound to this object: the code under test, not a copy.
    invert = DewarpMap.invert

    def eval(self, u, v) -> np.ndarray:
        u_arr, v_arr = np.broadcast_arrays(
            np.asarray(u, dtype=np.float64), np.asarray(v, dtype=np.float64)
        )
        gx = np.clip(u_arr, 0.0, 1.0) * (self._cols - 1)
        gy = np.clip(v_arr, 0.0, 1.0) * (self._rows - 1)
        x0 = np.minimum(np.floor(gx).astype(np.int64), self._cols - 2)
        y0 = np.minimum(np.floor(gy).astype(np.int64), self._rows - 2)
        tx = (gx - x0)[..., None]
        ty = (gy - y0)[..., None]
        p00 = self.mesh[y0, x0]
        p10 = self.mesh[y0, x0 + 1]
        p01 = self.mesh[y0 + 1, x0]
        p11 = self.mesh[y0 + 1, x0 + 1]
        top = p00 * (1.0 - tx) + p10 * tx
        bottom = p01 * (1.0 - tx) + p11 * tx
        return top * (1.0 - ty) + bottom * ty

    def coarse_mesh(self) -> np.ndarray:
        rows = np.linspace(0.0, 1.0, self._rows)
        cols = np.linspace(0.0, 1.0, self._cols)
        uu, vv = np.meshgrid(cols, rows, indexing="xy")
        return self.eval(uu, vv)


class AnalyticMap:
    """The generator's analytic forward map, rebuilt from the stored warp parameters."""

    def __init__(self, model, flat_size) -> None:
        self.model = model
        self.flat_size = (float(flat_size[0]), float(flat_size[1]))

    # The shipped inverter, bound to this object: the code under test, not a copy.
    invert = DewarpMap.invert

    def eval(self, u, v) -> np.ndarray:
        u_arr, v_arr = np.broadcast_arrays(
            np.asarray(u, dtype=np.float64), np.asarray(v, dtype=np.float64)
        )
        x = np.clip(u_arr, 0.0, 1.0) * (self.flat_size[0] - 1.0)
        y = np.clip(v_arr, 0.0, 1.0) * (self.flat_size[1] - 1.0)
        horizontal, vertical = self.model.project(x, y)
        return np.stack([horizontal, vertical], axis=-1)


def _stats_for_map(page, gt: dict, mesh: np.ndarray) -> dict:
    flat, uv = an.flat_grid(gt)
    predicted, residual = an.invert_map_at_mesh(page, gt, mesh, uv)
    split = fidelity_ring_split(predicted, flat)
    return {
        "rms_px": split.stats.rms_px,
        "aspect_ratio": split.stats.aspect_ratio,
        "horizontal_scale_cv": split.stats.horizontal_scale_cv,
        "rms_interior_px": split.rms_interior,
        "max_invert_residual_px": float(np.max(residual)) if residual.size else 0.0,
    }


def _homography_stats(gt: dict, mesh: np.ndarray) -> dict:
    flat, _ = an.flat_grid(gt)
    predicted = an.homography_prediction(gt, mesh)
    split = fidelity_ring_split(predicted, flat)
    return {
        "rms_px": split.stats.rms_px,
        "aspect_ratio": split.stats.aspect_ratio,
        "horizontal_scale_cv": split.stats.horizontal_scale_cv,
        "rms_interior_px": split.rms_interior,
    }


def _synthetic_gt(
    corners_px: np.ndarray, flat_size, image_size, sample_id: str, tier: str = "control"
) -> dict:
    width, height = float(image_size[0]), float(image_size[1])
    normalized = (np.asarray(corners_px, dtype=np.float64) / np.array([width, height])).tolist()
    return {
        "id": sample_id,
        "tier": tier,
        "flat_size": [int(flat_size[0]), int(flat_size[1])],
        "image_size": [int(image_size[0]), int(image_size[1])],
        "corners": {
            "top_left": normalized[0],
            "top_right": normalized[1],
            "bottom_right": normalized[2],
            "bottom_left": normalized[3],
        },
    }


def control_a(dataset: Path) -> list[dict]:
    """Perfect dewarp = exact inverse of the GT mesh (and the analytic map, separately)."""
    rows = []
    for sample_id in SAMPLES_FOR_ANALYTIC:
        gt, mesh = an.load_sample(dataset, sample_id)
        flat, uv = an.flat_grid(gt)

        perfect = BilinearMeshMap(mesh)
        predicted, residual = an.invert_map_at_mesh(perfect, gt, mesh, uv)
        split = fidelity_ring_split(predicted, flat)
        rows.append(
            {
                "control": "a1 perfect inverse (mesh)",
                "sample": sample_id,
                "rms_px": split.stats.rms_px,
                "aspect_ratio": split.stats.aspect_ratio,
                "horizontal_scale_cv": split.stats.horizontal_scale_cv,
                "max_invert_residual_px": float(np.max(residual)),
            }
        )

        analytic = AnalyticMap(an.analytic_model(gt), gt["flat_size"])
        predicted, residual = an.invert_map_at_mesh(analytic, gt, mesh, uv)
        split = fidelity_ring_split(predicted, flat)
        rows.append(
            {
                "control": "a2 perfect inverse (analytic)",
                "sample": sample_id,
                "rms_px": split.stats.rms_px,
                "aspect_ratio": split.stats.aspect_ratio,
                "horizontal_scale_cv": split.stats.horizontal_scale_cv,
                "max_invert_residual_px": float(np.max(residual)),
            }
        )
    return rows


def control_b() -> dict:
    """A synthetic page with pure uniform scale (no bend, no perspective)."""
    flat_size = (680, 940)
    image_size = (1000, 1200)
    scale = 1.25
    offset = np.array([37.0, -21.0])
    flat, uv = an.flat_grid(
        {"flat_size": list(flat_size), "image_size": list(image_size)}
    )
    mesh = flat * scale + offset

    xs = np.linspace(0.0, flat_size[0] - 1.0, 9)
    ys = np.linspace(0.0, flat_size[1] - 1.0, 9)
    corners_px = (
        np.array(
            [
                [0.0, 0.0],
                [flat_size[0] - 1.0, 0.0],
                [flat_size[0] - 1.0, flat_size[1] - 1.0],
                [0.0, flat_size[1] - 1.0],
            ]
        )
        * scale
        + offset
    )

    def line(x_values, y_value):
        return np.stack(
            [x_values * scale + offset[0], np.full_like(x_values, y_value * scale + offset[1])],
            axis=1,
        )

    edges = {
        "top": line(xs, 0.0),
        "bottom": line(xs, flat_size[1] - 1.0),
        "left": line(np.full_like(ys, 0.0), ys),
        "right": line(np.full_like(ys, flat_size[0] - 1.0), ys),
    }
    normalized = {name: value / np.array(image_size) for name, value in edges.items()}
    contour = Contour(**normalized)
    page = DewarpMap(contour, image_size, ASPECT_AUTO)
    gt = _synthetic_gt(corners_px, flat_size, image_size, "control_uniform_scale")
    result = {"control": "b uniform scale", "sample": "synthetic"}
    result.update(_stats_for_map(page, gt, mesh))
    result["homography_rms_px"] = _homography_stats(gt, mesh)["rms_px"]
    return result


def control_c() -> list[dict]:
    """Perspective-only sample from the generator's own flat warp parameters (no bend)."""
    from config import WarpParams
    from warp import WarpModel

    rows = []
    flat_size = (680, 940)
    image_size = (800, 1000)
    for label, params in (
        ("flat() tilt6 yaw3 roll1", WarpParams.flat()),
        (
            "flat() exaggerated tilt14 yaw9 roll3",
            WarpParams(bend=0.0, gutter=0.0, gutter_width=0.1, gutter_side=1,
                       tilt_deg=14.0, yaw_deg=9.0, roll_deg=3.0),
        ),
    ):
        model = WarpModel(params, flat_size[0], flat_size[1], image_size[0], image_size[1])
        mesh = np.asarray(model.mesh(65), dtype=np.float64)
        contour = model.contour(points=9)
        corners = np.array(
            [
                contour["top"][0],
                contour["top"][-1],
                contour["bottom"][-1],
                contour["bottom"][0],
            ]
        ) * np.array(image_size)
        gt = _synthetic_gt(corners, flat_size, image_size, "control_perspective")
        page = DewarpMap(Contour(**contour), image_size, ASPECT_AUTO)
        homography = _homography_stats(gt, mesh)
        rows.append(
            {
                "control": f"c homography, {label}",
                "sample": "synthetic",
                "rms_px": homography["rms_px"],
                "aspect_ratio": homography["aspect_ratio"],
                "horizontal_scale_cv": homography["horizontal_scale_cv"],
                "_kind": "homography",
            }
        )
        c0 = _stats_for_map(page, gt, mesh)
        c0.update({"control": f"c c0 (for reference), {label}", "sample": "synthetic"})
        rows.append(c0)
    return rows


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset"
    )
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args(argv)

    rows = control_a(args.data)
    rows.append(control_b())
    rows.extend(control_c())

    header = f"{'control':<44} {'sample':<22} {'rms':>10} {'asp':>8} {'hcv':>8}"
    print(header)
    print("-" * len(header))
    for row in rows:
        print(
            f"{row['control']:<44} {row['sample']:<22} "
            f"{row['rms_px']:>10.6f} {row['aspect_ratio']:>8.5f} "
            f"{row['horizontal_scale_cv']:>8.6f}"
        )

    checks = []
    for row in rows:
        perfect = "perfect" in row["control"] or "uniform scale" in row["control"]
        if perfect or row.get("_kind") == "homography":
            checks.append(
                {
                    "control": row["control"],
                    "sample": row["sample"],
                    "rms_ok": row["rms_px"] <= (1e-3 if perfect else 1e-2),
                    "aspect_ok": abs(row["aspect_ratio"] - 1.0) <= 1e-4,
                    "hcv_ok": row["horizontal_scale_cv"] <= (1e-4 if perfect else 1e-3),
                }
            )
    print()
    failed = [c for c in checks if not (c["rms_ok"] and c["aspect_ok"] and c["hcv_ok"])]
    for check in checks:
        print(
            f"  {'PASS' if (check['rms_ok'] and check['aspect_ok'] and check['hcv_ok']) else 'FAIL'}  "
            f"{check['control']} [{check['sample']}]  "
            f"rms {'ok' if check['rms_ok'] else 'MISS'} / "
            f"asp {'ok' if check['aspect_ok'] else 'MISS'} / "
            f"hcv {'ok' if check['hcv_ok'] else 'MISS'}"
        )
    print(f"\ncontrols: {'ALL PASS' if not failed else str(len(failed)) + ' FAILED'}")

    if args.json is not None:
        payload = {"controls": rows, "checks": checks, "all_pass": not failed}
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        print(f"wrote {args.json}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
