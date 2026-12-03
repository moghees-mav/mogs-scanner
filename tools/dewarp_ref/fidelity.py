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


def _as_grid(points: np.ndarray, name: str) -> np.ndarray:
    arr = np.asarray(points, dtype=np.float64)
    if arr.ndim != 3 or arr.shape[2] != 2:
        raise ValueError(f"{name}: expected a (rows, cols, 2) grid, got shape {arr.shape}")
    if arr.shape[0] < 2 or arr.shape[1] < 2:
        raise ValueError(f"{name}: grid needs at least 2 rows and 2 columns")
    if not np.all(np.isfinite(arr)):
        raise ValueError(f"{name}: contains a non-finite coordinate")
    return arr


def fidelity_stats(predicted: np.ndarray, reference: np.ndarray) -> FidelityStats:
    """Fit ``predicted ~ diag(sx, sy) * reference + t`` and report the A1 numbers.

    ``predicted`` and ``reference`` are both ``(rows, cols, 2)`` flat-page coordinate grids in the
    same units (flat px). The fit is ordinary least squares, solved independently per axis.
    """
    pred = _as_grid(predicted, "predicted")
    ref = _as_grid(reference, "reference")
    if pred.shape != ref.shape:
        raise ValueError(f"grid shapes differ: {pred.shape} vs {ref.shape}")

    ref_x = ref[..., 0].ravel()
    ref_y = ref[..., 1].ravel()
    pred_x = pred[..., 0].ravel()
    pred_y = pred[..., 1].ravel()

    scale_x, translate_x = _fit_axis(pred_x, ref_x, "x")
    scale_y, translate_y = _fit_axis(pred_y, ref_y, "y")

    residual_x = pred_x - (scale_x * ref_x + translate_x)
    residual_y = pred_y - (scale_y * ref_y + translate_y)
    rms = float(np.sqrt(np.mean(residual_x * residual_x + residual_y * residual_y)))

    # Local horizontal scale: per-cell ratio of predicted to reference horizontal displacement.
    ref_dx = ref[:, 1:, 0] - ref[:, :-1, 0]
    pred_dx = pred[:, 1:, 0] - pred[:, :-1, 0]
    usable = np.abs(ref_dx) > 1e-12
    if not np.any(usable):
        cv = 0.0
    else:
        local = pred_dx[usable] / ref_dx[usable]
        mean = float(np.mean(local))
        cv = 0.0 if abs(mean) < 1e-12 else float(np.std(local) / abs(mean))

    return FidelityStats(
        rms_px=rms,
        aspect_ratio=float(scale_x / scale_y),
        horizontal_scale_cv=cv,
        scale_x=float(scale_x),
        scale_y=float(scale_y),
        translate_x=float(translate_x),
        translate_y=float(translate_y),
    )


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
