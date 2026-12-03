"""Geometric-fidelity primitives for the T-04b hardening (ADR 005 amendment A1).

Straightness RMS is invariant to anisotropic scaling, so it cannot see a page that has been
stretched or compressed along one axis. These functions compare predicted flat coordinates with
the known GT flat grid and separate three failure modes:

1. a global anisotropic scale (fitted `sx/sy`; ideal 1.0),
2. a non-uniform horizontal scale across the page (CV of the local horizontal scale; ideal 0),
3. the residual left after the best global scale + translation (RMS, flat px).

The grid shape must be ``(rows, cols, 2)``; the local horizontal scale is measured between
horizontally adjacent grid cells. This is tooling; it never ships in the app.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np


@dataclass(frozen=True)
class FidelityStats:
    """Result of the A1 fidelity fit."""

    rms_px: float
    aspect_ratio: float
    horizontal_scale_cv: float
    scale_x: float
    scale_y: float
    translate_x: float
    translate_y: float


@dataclass(frozen=True)
class FidelitySplit:
    """A1 fidelity plus the boundary-ring decomposition (ADR 006 section 2).

    The global fit ``(sx, sy, tx, ty)`` is the A1 fit over **all** points; the ring and interior
    RMS values use that same fit, so no degree of freedom moves between the two numbers.
    ``ring_share`` is the ring's share of the total squared residual.
    """

    stats: FidelityStats
    rms_ring: float
    rms_interior: float
    ring_share: float
    ring_points: int
    total_points: int
    horizontal_scale_cv_interior: float


def _as_grid(points: np.ndarray, name: str) -> np.ndarray:
    arr = np.asarray(points, dtype=np.float64)
    if arr.ndim != 3 or arr.shape[2] != 2:
        raise ValueError(f"{name}: expected a (rows, cols, 2) grid, got shape {arr.shape}")
    if arr.shape[0] < 2 or arr.shape[1] < 2:
        raise ValueError(f"{name}: grid needs at least 2 rows and 2 columns")
    if not np.all(np.isfinite(arr)):
        raise ValueError(f"{name}: contains a non-finite coordinate")
    return arr


def fidelity_residuals(
    predicted: np.ndarray, reference: np.ndarray
) -> tuple[np.ndarray, FidelityStats]:
    """Fit ``predicted ~ diag(sx, sy) * reference + t`` and return the per-point residuals.

    The residual grid has the same shape as the inputs; ``stats`` is exactly what
    :func:`fidelity_stats` reports (RMS is over all points).
    """
    pred = _as_grid(predicted, "predicted")
    ref = _as_grid(reference, "reference")
    if pred.shape != ref.shape:
        raise ValueError(f"grid shapes differ: {pred.shape} vs {ref.shape}")

    ref_x = ref[..., 0]
    ref_y = ref[..., 1]
    pred_x = pred[..., 0]
    pred_y = pred[..., 1]

    scale_x, translate_x = _fit_axis(pred_x.ravel(), ref_x.ravel(), "x")
    scale_y, translate_y = _fit_axis(pred_y.ravel(), ref_y.ravel(), "y")

    residual_x = pred_x - (scale_x * ref_x + translate_x)
    residual_y = pred_y - (scale_y * ref_y + translate_y)
    rms = float(np.sqrt(np.mean(residual_x * residual_x + residual_y * residual_y)))

    cv = _horizontal_scale_cv(pred, ref, np.ones(pred.shape[:2], dtype=bool))
    stats = FidelityStats(
        rms_px=rms,
        aspect_ratio=float(scale_x / scale_y),
        horizontal_scale_cv=cv,
        scale_x=float(scale_x),
        scale_y=float(scale_y),
        translate_x=float(translate_x),
        translate_y=float(translate_y),
    )
    return np.stack([residual_x, residual_y], axis=-1), stats


def _horizontal_scale_cv(pred: np.ndarray, ref: np.ndarray, interior: np.ndarray) -> float:
    """CV of the local horizontal scale over the cells fully inside ``interior``."""
    ref_dx = ref[:, 1:, 0] - ref[:, :-1, 0]
    pred_dx = pred[:, 1:, 0] - pred[:, :-1, 0]
    cell_ok = interior[:, 1:] & interior[:, :-1]
    usable = cell_ok & (np.abs(ref_dx) > 1e-12)
    if not np.any(usable):
        return 0.0
    local = pred_dx[usable] / ref_dx[usable]
    mean = float(np.mean(local))
    return 0.0 if abs(mean) < 1e-12 else float(np.std(local) / abs(mean))


def fidelity_stats(predicted: np.ndarray, reference: np.ndarray) -> FidelityStats:
    """Fit ``predicted ~ diag(sx, sy) * reference + t`` and report the A1 numbers.

    ``predicted`` and ``reference`` are both ``(rows, cols, 2)`` flat-page coordinate grids in the
    same units (flat px). The fit is ordinary least squares, solved independently per axis.
    """
    _, stats = fidelity_residuals(predicted, reference)
    return stats


def border_margin_mask(
    shape: tuple[int, int], margin: float = 0.02, reference: np.ndarray | None = None
) -> np.ndarray:
    """True for grid points within ``margin`` (default 2%) of the border, in relative units.

    With the 65-point A1 grid and the default margin this selects the first two and last two rows
    and columns (index 1 sits at 1/64 = 1.56% of the span, index 2 at 3.1%).
    """
    rows, cols = int(shape[0]), int(shape[1])
    frac_y = np.linspace(0.0, 1.0, rows)
    frac_x = np.linspace(0.0, 1.0, cols)
    if reference is not None:
        ref = _as_grid(reference, "reference")
        span_x = float(ref[0, -1, 0] - ref[0, 0, 0])
        span_y = float(ref[-1, 0, 1] - ref[0, 0, 1])
        frac_x = (
            np.abs(ref[0, :, 0] - ref[0, 0, 0]) / span_x if span_x else np.zeros(cols)
        )
        frac_y = (
            np.abs(ref[:, 0, 1] - ref[0, 0, 1]) / span_y if span_y else np.zeros(rows)
        )
    near_x = (frac_x <= margin) | (frac_x >= 1.0 - margin)
    near_y = (frac_y <= margin) | (frac_y >= 1.0 - margin)
    return near_y[:, None] | near_x[None, :]


def fidelity_ring_split(
    predicted: np.ndarray, reference: np.ndarray, margin: float = 0.02
) -> FidelitySplit:
    """A1 numbers plus the ring/interior split (ADR 006 section 2 and 5.1)."""
    pred = _as_grid(predicted, "predicted")
    ref = _as_grid(reference, "reference")
    residual, stats = fidelity_residuals(pred, ref)
    ring = border_margin_mask(pred.shape[:2], margin, reference=ref)
    interior = ~ring
    squared = np.sum(residual * residual, axis=-1)
    total = float(np.sum(squared))
    ring_share = 0.0 if total <= 0.0 else float(np.sum(squared[ring]) / total)
    rms_ring = float(np.sqrt(np.mean(squared[ring]))) if np.any(ring) else 0.0
    rms_interior = float(np.sqrt(np.mean(squared[interior]))) if np.any(interior) else 0.0
    return FidelitySplit(
        stats=stats,
        rms_ring=rms_ring,
        rms_interior=rms_interior,
        ring_share=ring_share,
        ring_points=int(np.count_nonzero(ring)),
        total_points=int(ring.size),
        horizontal_scale_cv_interior=_horizontal_scale_cv(pred, ref, interior),
    )


def local_scale_maps(
    predicted: np.ndarray, reference: np.ndarray
) -> dict[str, np.ndarray]:
    """Finite-difference local scale maps (ADR 006 section 5.2).

    ``sx`` has shape ``(rows, cols-1)`` and ``sy`` ``(rows-1, cols)``; both are the predicted
    flat step divided by the GT flat step, so an ideal map is exactly 1.0 everywhere.
    """
    pred = _as_grid(predicted, "predicted")
    ref = _as_grid(reference, "reference")
    if pred.shape != ref.shape:
        raise ValueError(f"grid shapes differ: {pred.shape} vs {ref.shape}")
    ref_dx = ref[:, 1:, 0] - ref[:, :-1, 0]
    ref_dy = ref[1:, :, 1] - ref[:-1, :, 1]
    if np.any(np.abs(ref_dx) < 1e-12) or np.any(np.abs(ref_dy) < 1e-12):
        raise ValueError("reference grid step is zero; cannot form a local scale")
    sx = (pred[:, 1:, 0] - pred[:, :-1, 0]) / ref_dx
    sy = (pred[1:, :, 1] - pred[:-1, :, 1]) / ref_dy
    return {"sx": sx, "sy": sy}


def pearson(a: np.ndarray, b: np.ndarray) -> float:
    """Pearson correlation of two equal-shape arrays (0.0 when either is constant)."""
    x = np.asarray(a, dtype=np.float64).ravel()
    y = np.asarray(b, dtype=np.float64).ravel()
    if x.size != y.size or x.size < 2:
        raise ValueError("pearson needs two equal-size arrays with at least two elements")
    xc = x - x.mean()
    yc = y - y.mean()
    denom = float(np.sqrt(np.sum(xc * xc) * np.sum(yc * yc)))
    return 0.0 if denom < 1e-18 else float(np.sum(xc * yc) / denom)



def _fit_axis(predicted: np.ndarray, reference: np.ndarray, axis: str) -> tuple[float, float]:
    reference_mean = float(np.mean(reference))
    predicted_mean = float(np.mean(predicted))
    centred_ref = reference - reference_mean
    variance = float(np.mean(centred_ref * centred_ref))
    if variance < 1e-18:
        raise ValueError(f"{axis}: reference grid has no variation; cannot fit a scale")
    covariance = float(np.mean(centred_ref * (predicted - predicted_mean)))
    scale = covariance / variance
    if not np.isfinite(scale) or abs(scale) < 1e-12:
        raise ValueError(f"{axis}: fitted scale is degenerate ({scale})")
    return scale, predicted_mean - scale * reference_mean
