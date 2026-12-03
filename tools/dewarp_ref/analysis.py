"""Shared per-sample analysis for the T-04c geometric-fidelity work (ADR 006).

The metric definitions are the frozen ADR 005 A1 ones; this module only adds the ring split, the
boundary-mismatch measurement, the local scale maps and the point-count helpers, all specified in
``docs/adr/006-fidelity-analysis.md`` sections 2, 5 and 6. Tooling only; nothing here ships.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import evaluate_dewarp as ed  # noqa: E402
from fidelity import (  # noqa: E402
    FidelitySplit,
    border_margin_mask,
    fidelity_ring_split,
    local_scale_maps,
    pearson,
)
from metrics import apply_homography  # noqa: E402
from reference_dewarp import Contour  # noqa: E402

TIER_ORDER = ("mild", "moderate", "heavy")
JITTER_SIGMA_PX = ed.JITTER_SIGMA_PX
BOUNDARY_SAMPLES = 2001
EDGE_NAMES = ("top", "bottom", "left", "right")


# -- sample loading -------------------------------------------------------------------------


def load_sample(dataset: Path, sample_id: str) -> tuple[dict, np.ndarray]:
    gt = json.loads((dataset / "gt" / f"{sample_id}.json").read_text(encoding="utf-8"))
    mesh = np.load(dataset / "mesh" / f"{sample_id}.npz")["flat_to_image"]
    return gt, np.asarray(mesh, dtype=np.float64)


def flat_grid(gt: dict) -> tuple[np.ndarray, np.ndarray]:
    """The known GT flat grid and the (u, v) of each point — identical to the A1 definition."""
    flat_width, flat_height = gt["flat_size"]
    grid = 65
    xs = np.linspace(0.0, float(flat_width - 1), grid)
    ys = np.linspace(0.0, float(flat_height - 1), grid)
    gx, gy = np.meshgrid(xs, ys, indexing="xy")
    return np.stack([gx, gy], axis=-1), np.stack(
        [gx / (flat_width - 1.0), gy / (flat_height - 1.0)], axis=-1
    )


# -- contour helpers ------------------------------------------------------------------------


def contour_edges(contour: Contour) -> dict[str, np.ndarray]:
    return {
        "top": np.asarray(contour.top, dtype=np.float64),
        "bottom": np.asarray(contour.bottom, dtype=np.float64),
        "left": np.asarray(contour.left, dtype=np.float64),
        "right": np.asarray(contour.right, dtype=np.float64),
    }


def jitter_edges(
    edges: dict[str, np.ndarray], image_size: tuple[int, int], sample_id: str
) -> dict[str, np.ndarray]:
    """The frozen jitter model (ADR 005 section 8), generalised to any per-edge point count.

    The draw order (top, bottom, left, right) and the shared-corner assignment are the frozen
    ones, so for 9 points per edge this reproduces ``evaluate_dewarp.jitter_contour`` exactly.
    """
    rng = np.random.Generator(np.random.PCG64(ed.jitter_seed(sample_id)))
    scale = np.array([float(image_size[0]), float(image_size[1])], dtype=np.float64)
    out = {}
    for name in EDGE_NAMES:
        arr = np.asarray(edges[name], dtype=np.float64)
        out[name] = arr + rng.normal(0.0, JITTER_SIGMA_PX, size=arr.shape) / scale
    out["left"][0] = out["top"][0]
    out["left"][-1] = out["bottom"][0]
    out["right"][0] = out["top"][-1]
    out["right"][-1] = out["bottom"][-1]
    return out


def contour_from_edges(edges: dict[str, np.ndarray]) -> Contour:
    return Contour(edges["top"], edges["bottom"], edges["left"], edges["right"])


def analytic_model(gt: dict):
    """Rebuild the generator's analytic warp for one sample from its stored parameters.

    ``gt["warp"]`` holds the *post-calming* parameters that produced the sample (``render.py``),
    so this reproduces the analytic border. Nothing in ``tools/synthgen/`` is modified.
    """
    from config import WarpParams
    from warp import WarpModel

    params = WarpParams(
        bend=float(gt["warp"]["bend"]),
        gutter=float(gt["warp"]["gutter"]),
        gutter_width=float(gt["warp"]["gutter_width"]),
        gutter_side=int(gt["warp"]["gutter_side"]),
        tilt_deg=float(gt["warp"]["tilt_deg"]),
        yaw_deg=float(gt["warp"]["yaw_deg"]),
        roll_deg=float(gt["warp"]["roll_deg"]),
    )
    return WarpModel(
        params,
        int(gt["flat_size"][0]),
        int(gt["flat_size"][1]),
        int(gt["image_size"][0]),
        int(gt["image_size"][1]),
    )


def analytic_border(gt: dict, points: int) -> dict[str, np.ndarray]:
    """The analytic page border sampled at ``points`` uniform flat-page fractions per edge."""
    model = analytic_model(gt)
    flat_width, flat_height = (float(gt["flat_size"][0]), float(gt["flat_size"][1]))
    xs = np.linspace(0.0, flat_width - 1.0, int(points))
    ys = np.linspace(0.0, flat_height - 1.0, int(points))
    empty = np.zeros(int(points))

    def pair(u, v) -> np.ndarray:
        return np.stack([np.asarray(u, dtype=np.float64), np.asarray(v, dtype=np.float64)], axis=1)

    return {
        "top": pair(*model.project(xs, empty)),
        "bottom": pair(*model.project(xs, np.full(int(points), flat_height - 1.0))),
        "left": pair(*model.project(empty, ys)),
        "right": pair(*model.project(np.full(int(points), flat_width - 1.0), ys)),
    }


# -- inversion and fidelity ------------------------------------------------------------------


def invert_map_at_mesh(
    page, gt: dict, mesh: np.ndarray, uv: np.ndarray
) -> tuple[np.ndarray, np.ndarray]:
    """Invert at every GT mesh point and return predicted flat coordinates + uv.

    This is the A1 protocol: seeded at the exact grid coordinate, the reference Newton inverter.
    """
    inverted, residual = page.invert(
        np.asarray(mesh, dtype=np.float64).reshape(-1, 2),
        initial_uv=np.asarray(uv, dtype=np.float64).reshape(-1, 2),
    )
    flat_width, flat_height = gt["flat_size"]
    predicted = np.stack(
        [inverted[:, 0] * (flat_width - 1.0), inverted[:, 1] * (flat_height - 1.0)], axis=1
    ).reshape(np.asarray(mesh).shape)
    return predicted, residual


def homography_prediction(gt: dict, mesh: np.ndarray, corners=None) -> np.ndarray:
    """Predicted flat coordinates for the 4-corner homography baseline (A1 protocol)."""
    flat, _ = flat_grid(gt)
    inverse = np.linalg.inv(ed._homography_for(gt, corners))
    image_points = np.asarray(mesh, dtype=np.float64).reshape(-1, 2)
    return apply_homography(inverse, image_points).reshape(flat.shape)


def fidelity_of(page, gt: dict, mesh: np.ndarray) -> tuple[FidelitySplit, dict]:
    """A1 fidelity with the ring split, plus the inversion residual statistics."""
    flat, uv = flat_grid(gt)
    predicted, residual = invert_map_at_mesh(page, gt, mesh, uv)
    split = fidelity_ring_split(predicted, flat)
    ring = border_margin_mask(flat.shape[:2])
    residual_grid = np.asarray(residual, dtype=np.float64).reshape(flat.shape[:2])
    detail = {
        "predicted": predicted,
        "flat": flat,
        "max_invert_residual_px": float(np.max(residual)) if residual.size else 0.0,
        "interior_max_invert_residual_px": float(np.max(residual_grid[~ring]))
        if np.any(~ring)
        else 0.0,
    }
    return split, detail


def split_dict(split: FidelitySplit) -> dict:
    return {
        "rms_px": split.stats.rms_px,
        "aspect_ratio": split.stats.aspect_ratio,
        "horizontal_scale_cv": split.stats.horizontal_scale_cv,
        "rms_ring_px": split.rms_ring,
        "rms_interior_px": split.rms_interior,
        "ring_share": split.ring_share,
        "horizontal_scale_cv_interior": split.horizontal_scale_cv_interior,
        "ring_points": split.ring_points,
        "total_points": split.total_points,
    }


# -- boundary mismatch -----------------------------------------------------------------------


def boundary_polyline(page, edge: str, count: int = BOUNDARY_SAMPLES) -> np.ndarray:
    """Densely sample one map boundary in **image** pixels (through ``eval``, ADR 006 5.1)."""
    u = np.linspace(0.0, 1.0, int(count))
    if edge == "top":
        return np.asarray(page.eval(u, np.zeros_like(u)), dtype=np.float64)
    if edge == "bottom":
        return np.asarray(page.eval(u, np.ones_like(u)), dtype=np.float64)
    if edge == "left":
        return np.asarray(page.eval(np.zeros_like(u), u), dtype=np.float64)
    if edge == "right":
        return np.asarray(page.eval(np.ones_like(u), u), dtype=np.float64)
    raise ValueError(f"unknown edge {edge!r}")


def point_to_polyline(
    points: np.ndarray, polyline: np.ndarray
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Distance from each point to a polyline, the nearest point, and the outward sign."""
    pts = np.asarray(points, dtype=np.float64).reshape(-1, 2)
    line = np.asarray(polyline, dtype=np.float64).reshape(-1, 2)
    a = line[:-1][None, :, :]
    b = line[1:][None, :, :]
    ab = b - a
    ap = pts[:, None, :] - a
    denom = np.sum(ab * ab, axis=2)
    denom = np.where(denom > 0.0, denom, 1.0)
    t = np.clip(np.sum(ap * ab, axis=2) / denom, 0.0, 1.0)
    projected = a + t[..., None] * ab
    distance = np.linalg.norm(pts[:, None, :] - projected, axis=2)
    index = np.argmin(distance, axis=1)
    rows = np.arange(distance.shape[0])
    nearest = projected[rows, index]
    tangent = np.broadcast_to(ab, (pts.shape[0],) + ab.shape[1:])[rows, index]
    return distance[rows, index], nearest, tangent


def boundary_mismatch(page, gt: dict, mesh: np.ndarray) -> dict:
    """GT mesh border vs the map's spline boundary, in image px (ADR 006 section 5.1).

    ``*_abs_*`` are unsigned distances; the ``signed_*`` values are positive where the GT border
    lies **outside** the model's boundary (the spline underfits inward).
    """
    centroid = np.mean(np.asarray(mesh, dtype=np.float64).reshape(-1, 2), axis=0)
    border = {
        "top": mesh[0, :, :],
        "bottom": mesh[-1, :, :],
        "left": mesh[:, 0, :],
        "right": mesh[:, -1, :],
    }
    all_distance = []
    all_signed = []
    per_edge = {}
    for edge in EDGE_NAMES:
        polyline = boundary_polyline(page, edge)
        distance, nearest, tangent = point_to_polyline(border[edge], polyline)
        length = np.linalg.norm(tangent, axis=1)
        length = np.where(length > 0.0, length, 1.0)
        normal = np.stack([-tangent[:, 1] / length, tangent[:, 0] / length], axis=1)
        outward = np.sum(normal * (centroid - nearest), axis=1) < 0.0
        normal[outward] *= -1.0
        signed = np.sum((np.asarray(border[edge]) - nearest) * normal, axis=1)
        all_distance.append(distance)
        all_signed.append(signed)
        per_edge[edge] = {
            "max_abs_px": float(np.max(distance)),
            "mean_abs_px": float(np.mean(distance)),
            "signed_mean_px": float(np.mean(signed)),
            "signed_max_outward_px": float(np.max(signed)),
        }
    distance = np.concatenate(all_distance)
    signed = np.concatenate(all_signed)
    return {
        "max_abs_px": float(np.max(distance)),
        "mean_abs_px": float(np.mean(distance)),
        "signed_mean_px": float(np.mean(signed)),
        "signed_max_outward_px": float(np.max(signed)),
        "edges": per_edge,
    }


# -- local scale and attribution --------------------------------------------------------------


def scale_maps(page, gt: dict, mesh: np.ndarray) -> dict[str, np.ndarray]:
    """Predicted-vs-GT local scale maps plus the GT's own horizontal image compression."""
    flat, uv = flat_grid(gt)
    predicted, _ = invert_map_at_mesh(page, gt, mesh, uv)
    maps = local_scale_maps(predicted, flat)
    step = flat[0, 1, 0] - flat[0, 0, 0]
    gt_step = np.linalg.norm(np.diff(np.asarray(mesh, dtype=np.float64), axis=1), axis=2)
    maps["gt_compression"] = gt_step / step
    maps["flat"] = flat
    maps["predicted"] = predicted
    return maps


def scale_correlation(maps: dict[str, np.ndarray]) -> float:
    """Pearson r between the horizontal-scale error and the GT's own image compression."""
    sx = maps["sx"]
    gt = maps["gt_compression"]
    ring = border_margin_mask(maps["flat"].shape[:2])
    cell_interior = ~(ring[:, 1:] | ring[:, :-1])
    sx_mean = float(np.mean(sx))
    gt_mean = float(np.mean(gt))
    if abs(sx_mean) < 1e-12 or abs(gt_mean) < 1e-12:
        return 0.0
    error = sx / sx_mean - 1.0
    compression = gt / gt_mean - 1.0
    return pearson(error[cell_interior], compression[cell_interior])


def quantiles(values: np.ndarray) -> dict[str, float]:
    arr = np.asarray(values, dtype=np.float64).ravel()
    return {
        "p1": float(np.percentile(arr, 1)),
        "p25": float(np.percentile(arr, 25)),
        "median": float(np.median(arr)),
        "p75": float(np.percentile(arr, 75)),
        "p99": float(np.percentile(arr, 99)),
    }


def summarise(rows: list[dict], key_fields: list[str]) -> dict:
    """Mean per tier (and overall) of the numeric fields named in ``key_fields``."""
    table: dict[str, dict] = {}
    for tier in TIER_ORDER + ("overall",):
        subset = rows if tier == "overall" else [r for r in rows if r["tier"] == tier]
        if not subset:
            continue
        entry = {"n": len(subset)}
        for field in key_fields:
            values = [float(r[field]) for r in subset if r.get(field) is not None]
            if values:
                entry[field] = float(np.mean(values))
        table[tier] = entry
    return table
