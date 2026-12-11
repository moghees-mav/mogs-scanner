"""Reference dewarp implementation (spec 3.1) used as the oracle for the native port.

Pipeline, exactly as documented in ``docs/adr/005-dewarp-math.md``:

1. interpolating centripetal Catmull-Rom splines through every boundary,
2. arc-length reparameterization of all four boundaries,
3. Coons patch evaluated on a coarse 80x112 mesh,
4. per-pixel map upsampled from the coarse mesh in horizontal strips and ``cv2.remap``-ed.

Coordinates in this module are image pixels; :class:`Contour` takes normalized [0,1] input and
scales it by ``(W, H)`` once, matching the T-03 ground truth and ``metrics.py``.

This is tooling. It never ships in the app.
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Sequence

import cv2
import numpy as np

# Fixed algorithm constants. They are part of the ADR, not tunables.
# Mesh density: 2x per axis over the original 40x56, per the B1 decision in ADR 005 amendment
# 2026-12-04 (bilinear error scales ~h^2). One shared pair of constants for the whole reference.
COARSE_COLS = 80
COARSE_ROWS = 112
ARC_SAMPLES_PER_SEGMENT = 32
MIN_EDGE_POINTS = 4
MIN_SIDE_POINTS = 2
MAX_EDGE_POINTS = 64
MIN_SPACING = 1e-6
SIDE_ENDPOINT_TOLERANCE = 1e-3
MAX_OUTPUT_SIDE = 20000
MAX_OUTPUT_PIXELS = 80_000_000
DEFAULT_STRIP_ROWS = 256
MIN_STRIP_ROWS = 64
MAX_STRIP_ROWS = 1024

PAPER_MM = {
    "a4": (210.0, 297.0),
    "letter": (215.9, 279.4),
    "a5": (148.0, 210.0),
}

ASPECT_AUTO = "auto"
ASPECT_ORIGINAL = "original"
ASPECT_A4 = "a4"
ASPECT_LETTER = "letter"
ASPECT_A5 = "a5"
ASPECTS = (ASPECT_AUTO, ASPECT_ORIGINAL, ASPECT_A4, ASPECT_LETTER, ASPECT_A5)


class DewarpError(ValueError):
    """Invalid contour, unsupported option, or unusable output size."""


@dataclass(frozen=True)
class OutputSize:
    width: int
    height: int

    @property
    def pixels(self) -> int:
        return self.width * self.height


def _as_points(points: Sequence[Sequence[float]], name: str, minimum: int) -> np.ndarray:
    try:
        arr = np.asarray(points, dtype=np.float64)
    except (TypeError, ValueError) as exc:  # pragma: no cover - defensive
        raise DewarpError(f"{name}: points are not numeric") from exc
    if arr.ndim != 2 or arr.shape[1] != 2:
        raise DewarpError(f"{name}: expected an (N, 2) array, got shape {arr.shape}")
    if arr.shape[0] < minimum:
        raise DewarpError(f"{name}: needs at least {minimum} points, got {arr.shape[0]}")
    if arr.shape[0] > MAX_EDGE_POINTS:
        raise DewarpError(
            f"{name}: has {arr.shape[0]} points, maximum is {MAX_EDGE_POINTS}"
        )
    if not np.all(np.isfinite(arr)):
        raise DewarpError(f"{name}: contains a non-finite coordinate")
    return arr


def _check_monotonic_along_chord(points: np.ndarray, name: str) -> None:
    """Require strict forward progress when projected onto the edge's chord direction.

    This replaces an axis-aligned check so a page rotated past 45 degrees (where an edge is not
    monotonic in x or y) is still accepted. The 1e-6 duplicate guard is kept: the projected
    spacing between consecutive points must be at least ``MIN_SPACING`` normalized.
    """
    chord = points[-1] - points[0]
    length = float(np.linalg.norm(chord))
    if length < MIN_SPACING:
        raise DewarpError(f"{name}: first and last points coincide")
    direction = chord / length
    projected = points @ direction
    deltas = np.diff(projected)
    if np.any(deltas <= 0.0):
        raise DewarpError(f"{name}: points must advance strictly along the edge chord direction")
    if np.any(deltas < MIN_SPACING):
        raise DewarpError(f"{name}: consecutive points are closer than {MIN_SPACING} normalized")


def _snap_side(
    side: np.ndarray, first_corner: np.ndarray, last_corner: np.ndarray, name: str
) -> np.ndarray:
    """Snap a supplied side's endpoints to the shared corners, but never silently move them.

    A side endpoint more than ``SIDE_ENDPOINT_TOLERANCE`` (normalized) from its matching corner is
    a contour-consistency error, not a rounding difference, so it is rejected.
    """
    snapped = np.array(side, copy=True)
    for value, corner, label in (
        (snapped[0], first_corner, "first"),
        (snapped[-1], last_corner, "last"),
    ):
        distance = float(np.linalg.norm(value - corner))
        if distance > SIDE_ENDPOINT_TOLERANCE:
            raise DewarpError(
                f"{name}: {label} endpoint is {distance:.3g} from its corner "
                f"(tolerance {SIDE_ENDPOINT_TOLERANCE})"
            )
    snapped[0] = first_corner
    snapped[-1] = last_corner
    return snapped


class Contour:
    """Normalized page contour with strict validation.

    ``top``/``bottom`` run left to right (>= 4 points); ``left``/``right`` run top to bottom and
    are optional. Corners are shared: a supplied side's endpoints are snapped to the corresponding
    top/bottom corners, which is the Coons patch corner-consistency condition.
    """

    def __init__(
        self,
        top: Sequence[Sequence[float]],
        bottom: Sequence[Sequence[float]],
        left: Sequence[Sequence[float]] | None = None,
        right: Sequence[Sequence[float]] | None = None,
    ) -> None:
        top_arr = _as_points(top, "top", MIN_EDGE_POINTS)
        bottom_arr = _as_points(bottom, "bottom", MIN_EDGE_POINTS)
        _check_monotonic_along_chord(top_arr, "top")
        _check_monotonic_along_chord(bottom_arr, "bottom")

        left_arr = None if left is None else _as_points(left, "left", MIN_SIDE_POINTS)
        right_arr = None if right is None else _as_points(right, "right", MIN_SIDE_POINTS)

        if left_arr is not None:
            left_arr = _snap_side(left_arr, top_arr[0], bottom_arr[0], "left")
            _check_monotonic_along_chord(left_arr, "left")
        if right_arr is not None:
            right_arr = _snap_side(right_arr, top_arr[-1], bottom_arr[-1], "right")
            _check_monotonic_along_chord(right_arr, "right")

        self.top = top_arr
        self.bottom = bottom_arr
        self.left = left_arr
        self.right = right_arr

    @property
    def corners(self) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
        return (self.top[0], self.top[-1], self.bottom[0], self.bottom[-1])


class EdgeCurve:
    """Centripetal Catmull-Rom spline through ``points``, arc-length parameterized on [0,1]."""

    def __init__(self, points: np.ndarray, name: str) -> None:
        self.name = name
        self.points = points
        n = int(points.shape[0])
        self.n = n
        # Phantom endpoints: natural end tangents without extra parameters (ADR 005 section 2).
        padded = np.vstack(
            [
                2.0 * points[0] - points[1],
                points,
                2.0 * points[-1] - points[-2],
            ]
        )
        self._p = padded
        self._knots = np.empty((n - 1, 4), dtype=np.float64)
        for i in range(n - 1):
            p0, p1, p2, p3 = padded[i], padded[i + 1], padded[i + 2], padded[i + 3]
            t0 = 0.0
            t1 = t0 + self._chord(p0, p1)
            t2 = t1 + self._chord(p1, p2)
            t3 = t2 + self._chord(p2, p3)
            self._knots[i] = (t0, t1, t2, t3)

        sample_count = ARC_SAMPLES_PER_SEGMENT * (n - 1) + 1
        self._xi = np.linspace(0.0, 1.0, sample_count)
        sampled = self._eval_param(self._xi)
        chord = np.linalg.norm(np.diff(sampled, axis=0), axis=1)
        self._s = np.concatenate([[0.0], np.cumsum(chord)])
        self._length = float(self._s[-1])
        if not math.isfinite(self._length) or self._length <= MIN_SPACING:
            raise DewarpError(f"{self.name}: edge has zero length")

    @staticmethod
    def _chord(a: np.ndarray, b: np.ndarray) -> float:
        distance = float(np.linalg.norm(b - a))
        return max(distance, 1e-9) ** 0.5

    @property
    def length(self) -> float:
        return self._length

    def _eval_param(self, xi: np.ndarray) -> np.ndarray:
        xi = np.asarray(xi, dtype=np.float64)
        flat = xi.ravel()
        segment = np.clip(np.floor(flat * (self.n - 1)).astype(np.int64), 0, self.n - 2)
        local = np.clip(flat * (self.n - 1) - segment, 0.0, 1.0)

        knots = self._knots[segment]
        t0, t1, t2, t3 = knots[:, 0], knots[:, 1], knots[:, 2], knots[:, 3]
        p0 = self._p[segment]
        p1 = self._p[segment + 1]
        p2 = self._p[segment + 2]
        p3 = self._p[segment + 3]
        t = t1 + local * (t2 - t1)

        with np.errstate(divide="ignore", invalid="ignore"):
            a1 = ((t1 - t)[:, None] * p0 + (t - t0)[:, None] * p1) / (t1 - t0)[:, None]
            a2 = ((t2 - t)[:, None] * p1 + (t - t1)[:, None] * p2) / (t2 - t1)[:, None]
            a3 = ((t3 - t)[:, None] * p2 + (t - t2)[:, None] * p3) / (t3 - t2)[:, None]
            b1 = ((t2 - t)[:, None] * a1 + (t - t0)[:, None] * a2) / (t2 - t0)[:, None]
            b2 = ((t3 - t)[:, None] * a2 + (t - t1)[:, None] * a3) / (t3 - t1)[:, None]
            result = ((t2 - t)[:, None] * b1 + (t - t1)[:, None] * b2) / (t2 - t1)[:, None]
        return result.reshape(xi.shape + (2,))

    def eval_u(self, u: np.ndarray) -> np.ndarray:
        """Evaluate at arc-length parameter ``u`` in [0,1] (clamped)."""
        u = np.asarray(u, dtype=np.float64)
        la = np.clip(u, 0.0, 1.0).ravel() * self._length
        idx = np.searchsorted(self._s, la, side="right") - 1
        idx = np.clip(idx, 0, self._s.size - 2)
        span = self._s[idx + 1] - self._s[idx]
        span = np.where(span > 0.0, span, 1.0)
        frac = (la - self._s[idx]) / span
        xi = self._xi[idx] + frac * (self._xi[idx + 1] - self._xi[idx])
        return self._eval_param(xi).reshape(u.shape + (2,))

    def sample_uniform(self, count: int) -> np.ndarray:
        if count < 2:
            raise DewarpError("sample count must be >= 2")
        return self.eval_u(np.linspace(0.0, 1.0, count))


class StraightEdge:
    """Straight corner-to-corner segment, exactly arc-length parameterized."""

    def __init__(self, start: np.ndarray, end: np.ndarray, name: str) -> None:
        self.name = name
        self.start = np.asarray(start, dtype=np.float64)
        self.end = np.asarray(end, dtype=np.float64)
        self._length = float(np.linalg.norm(self.end - self.start))
        if self._length <= MIN_SPACING:
            raise DewarpError(f"{name}: edge has zero length")

    @property
    def length(self) -> float:
        return self._length

    def eval_u(self, u: np.ndarray) -> np.ndarray:
        u = np.asarray(u, dtype=np.float64)
        return self.start + np.clip(u, 0.0, 1.0)[..., None] * (self.end - self.start)

    def sample_uniform(self, count: int) -> np.ndarray:
        if count < 2:
            raise DewarpError("sample count must be >= 2")
        return self.eval_u(np.linspace(0.0, 1.0, count))


def _clamp_output(width: int, height: int) -> OutputSize:
    for name, value in (("width", width), ("height", height)):
        if value < 2 or value > MAX_OUTPUT_SIDE:
            raise DewarpError(f"output {name} {value} outside [2, {MAX_OUTPUT_SIDE}]")
    if width * height > MAX_OUTPUT_PIXELS:
        raise DewarpError(f"output {width}x{height} exceeds {MAX_OUTPUT_PIXELS} pixels")
    return OutputSize(width, height)


def compute_output_size(
    top_length: float,
    bottom_length: float,
    left_length: float,
    right_length: float,
    aspect: str = ASPECT_AUTO,
    target_dpi: int = 0,
) -> OutputSize:
    """Output size rules from ADR 005 section 5."""
    name = str(aspect).lower()
    if name not in ASPECTS:
        raise DewarpError(f"unknown aspect {aspect!r}; expected one of {ASPECTS}")
    if target_dpi < 0:
        raise DewarpError("target_dpi must be >= 0")

    measured_width = max(top_length, bottom_length)
    measured_height = 0.5 * (left_length + right_length)
    if not np.isfinite(measured_width) or not np.isfinite(measured_height):
        raise DewarpError("measured page has a non-finite extent")
    if measured_width <= 0.0 or measured_height <= 0.0:
        raise DewarpError("measured page has zero extent")
    # Guard before int(round(...)): an out-of-range float must be rejected, not converted.
    if measured_width > MAX_OUTPUT_SIDE - 1 or measured_height > MAX_OUTPUT_SIDE - 1:
        raise DewarpError("measured page extent exceeds the output-side limit")

    if name in (ASPECT_AUTO, ASPECT_ORIGINAL):
        width = int(round(measured_width)) + 1
        height = int(round(measured_height)) + 1
        return _clamp_output(width, height)

    short_mm, long_mm = PAPER_MM[name]
    portrait = measured_height >= measured_width
    if target_dpi > 0:
        short_px = int(round(short_mm / 25.4 * target_dpi))
        long_px = int(round(long_mm / 25.4 * target_dpi))
        width, height = (short_px, long_px) if portrait else (long_px, short_px)
        return _clamp_output(width, height)

    # No physical scale available: keep the measured short side, take the paper aspect.
    short_px = int(round(min(measured_width, measured_height))) + 1
    long_px = int(round(short_px * long_mm / short_mm))
    width, height = (short_px, long_px) if portrait else (long_px, short_px)
    return _clamp_output(width, height)


@dataclass(frozen=True)
class Boundaries:
    """The four arc-length-parameterized boundary curves plus the corner points, in image px."""

    top: "EdgeCurve | StraightEdge"
    bottom: "EdgeCurve | StraightEdge"
    left: "EdgeCurve | StraightEdge"
    right: "EdgeCurve | StraightEdge"
    p00: np.ndarray
    p10: np.ndarray
    p01: np.ndarray
    p11: np.ndarray


def build_boundaries(contour: Contour, image_size: tuple[int, int]) -> Boundaries:
    """Scale the normalized contour to image px and build the four edge curves.

    Shared by the stock Coons map and by the T-04c candidate maps (ADR 006 section 7) so the
    spline construction is literally the same code in every model.
    """
    width, height = int(image_size[0]), int(image_size[1])
    scale = np.array([float(width), float(height)], dtype=np.float64)
    top_px = contour.top * scale
    bottom_px = contour.bottom * scale

    top: EdgeCurve | StraightEdge = EdgeCurve(top_px, "top")
    bottom: EdgeCurve | StraightEdge = EdgeCurve(bottom_px, "bottom")
    if contour.left is not None:
        left: EdgeCurve | StraightEdge = EdgeCurve(contour.left * scale, "left")
    else:
        left = StraightEdge(top_px[0], bottom_px[0], "left")
    if contour.right is not None:
        right: EdgeCurve | StraightEdge = EdgeCurve(contour.right * scale, "right")
    else:
        right = StraightEdge(top_px[-1], bottom_px[-1], "right")
    return Boundaries(
        top=top,
        bottom=bottom,
        left=left,
        right=right,
        p00=top_px[0],
        p10=top_px[-1],
        p01=bottom_px[0],
        p11=bottom_px[-1],
    )


class DewarpMap:
    """Coons-patch map from output coordinates to image coordinates."""

    def __init__(
        self,
        contour: Contour,
        image_size: tuple[int, int],
        aspect: str = ASPECT_AUTO,
        target_dpi: int = 0,
    ) -> None:
        width, height = int(image_size[0]), int(image_size[1])
        if width < 2 or height < 2:
            raise DewarpError(f"image size {width}x{height} is too small")
        self.image_size = (width, height)
        self.aspect = str(aspect).lower()

        edges = build_boundaries(contour, (width, height))
        self.top = edges.top
        self.bottom = edges.bottom
        self.left = edges.left
        self.right = edges.right
        self.p00 = edges.p00
        self.p10 = edges.p10
        self.p01 = edges.p01
        self.p11 = edges.p11

        self._output = compute_output_size(
            self.top.length,
            self.bottom.length,
            self.left.length,
            self.right.length,
            self.aspect,
            target_dpi,
        )
        self._mesh: np.ndarray | None = None
        self._min_cell_area_ratio = 0.0
        self._check_coarse_mesh()

    @property
    def output_size(self) -> OutputSize:
        return self._output

    @property
    def min_cell_area_ratio(self) -> float:
        """Minimum coarse-cell area divided by the mean cell area (ADR 005 amendment C1)."""
        return self._min_cell_area_ratio

    def _check_coarse_mesh(self) -> None:
        """Reject fold-overs: every coarse cell must keep the same (positive) orientation."""
        mesh = self.coarse_mesh()
        a = mesh[:-1, :-1]
        b = mesh[:-1, 1:]
        c = mesh[1:, 1:]
        d = mesh[1:, :-1]
        area = 0.5 * (
            a[..., 0] * b[..., 1] - b[..., 0] * a[..., 1]
            + b[..., 0] * c[..., 1] - c[..., 0] * b[..., 1]
            + c[..., 0] * d[..., 1] - d[..., 0] * c[..., 1]
            + d[..., 0] * a[..., 1] - a[..., 0] * d[..., 1]
        )
        if not np.all(np.isfinite(area)) or float(area.min()) <= 0.0:
            raise DewarpError("coarse mesh folds over: a cell has non-positive signed area")
        self._min_cell_area_ratio = float(area.min() / area.mean())

    @property
    def ruled_only(self) -> bool:
        """True when both sides are synthetic straight segments."""
        return isinstance(self.left, StraightEdge) and isinstance(self.right, StraightEdge)

    def boundary(self, edge: str) -> EdgeCurve | StraightEdge:
        try:
            return {"top": self.top, "bottom": self.bottom,
                    "left": self.left, "right": self.right}[edge]
        except KeyError as exc:  # pragma: no cover - defensive
            raise DewarpError(f"unknown edge {edge!r}") from exc

    def eval(self, u: np.ndarray | float, v: np.ndarray | float) -> np.ndarray:
        """Evaluate S(u, v) in image pixels; returns shape ``broadcast(u,v) + (2,)``."""
        u_arr, v_arr = np.broadcast_arrays(
            np.asarray(u, dtype=np.float64), np.asarray(v, dtype=np.float64)
        )
        T = self.top.eval_u(u_arr)
        B = self.bottom.eval_u(u_arr)
        L = self.left.eval_u(v_arr)
        R = self.right.eval_u(v_arr)
        uu = u_arr[..., None]
        vv = v_arr[..., None]

        patch = (1.0 - vv) * T + vv * B + (1.0 - uu) * L + uu * R
        corners = (
            (1.0 - uu) * (1.0 - vv) * self.p00
            + uu * (1.0 - vv) * self.p10
            + (1.0 - uu) * vv * self.p01
            + uu * vv * self.p11
        )
        return patch - corners

    def coarse_mesh(self) -> np.ndarray:
        """80x112 node positions in image pixels, shape (COARSE_ROWS, COARSE_COLS, 2)."""
        if self._mesh is None:
            u = np.linspace(0.0, 1.0, COARSE_COLS)
            v = np.linspace(0.0, 1.0, COARSE_ROWS)
            uu, vv = np.meshgrid(u, v, indexing="xy")
            self._mesh = self.eval(uu, vv)
        return self._mesh

    def invert(
        self,
        points: np.ndarray,
        iterations: int = 20,
        initial_uv: np.ndarray | None = None,
    ) -> tuple[np.ndarray, np.ndarray]:
        """Image pixels -> (u, v) by Newton iteration. Returns (uv, residual_px).

        ``initial_uv`` (optional, shape ``(N, 2)``) seeds the iteration when the caller already
        knows an approximate page coordinate, e.g. the GT mesh grid used by the A1 fidelity
        metric. Omitting it keeps the nearest-coarse-node search used by the straightness path.
        """
        pts = np.asarray(points, dtype=np.float64).reshape(-1, 2)
        if pts.shape[0] == 0:
            return np.zeros((0, 2)), np.zeros((0,))

        if initial_uv is not None:
            u = np.asarray(initial_uv, dtype=np.float64).reshape(-1, 2)[:, 0].copy()
            v = np.asarray(initial_uv, dtype=np.float64).reshape(-1, 2)[:, 1].copy()
            if u.shape[0] != pts.shape[0]:
                raise DewarpError("initial_uv must have one (u, v) per point")
            u = np.clip(u, 0.0, 1.0)
            v = np.clip(v, 0.0, 1.0)
        else:
            mesh = self.coarse_mesh().reshape(-1, 2)
            u_grid = np.tile(np.linspace(0.0, 1.0, COARSE_COLS), COARSE_ROWS)
            v_grid = np.repeat(np.linspace(0.0, 1.0, COARSE_ROWS), COARSE_COLS)

            d2 = ((pts[:, None, :] - mesh[None, :, :]) ** 2).sum(axis=2)
            nearest = np.argmin(d2, axis=1)
            u = u_grid[nearest].copy()
            v = v_grid[nearest].copy()

        h = 1e-6
        # Same 20-iteration cap. Converged points are dropped from the active set: further
        # iterations only reproduce the same (u, v), while boundary points that cannot converge
        # keep their full budget. This keeps the 200-sample x 2 maps x 4,225-point evaluation
        # practical without changing the converged result. The final residual is computed for
        # every point after the loop.
        active = np.ones(pts.shape[0], dtype=bool)
        for _ in range(iterations):
            index = np.nonzero(active)[0]
            if index.size == 0:
                break
            u_active = u[index]
            v_active = v[index]
            p = self.eval(u_active, v_active)
            rx = p[:, 0] - pts[index, 0]
            ry = p[:, 1] - pts[index, 1]
            converged = np.hypot(rx, ry) < 1e-9
            if np.any(converged):
                active[index[converged]] = False
            keep = ~converged
            if not np.any(keep):
                continue
            index = index[keep]
            u_active = u_active[keep]
            v_active = v_active[keep]
            rx = rx[keep]
            ry = ry[keep]

            # One-sided differences on the clamped boundary: evaluating u+h at u=1 would clamp
            # back to u and produce a zero derivative, which strands Newton on the edge.
            u_plus = np.minimum(u_active + h, 1.0)
            u_minus = np.maximum(u_active - h, 0.0)
            v_plus = np.minimum(v_active + h, 1.0)
            v_minus = np.maximum(v_active - h, 0.0)
            pu = self.eval(u_plus, v_active)
            pum = self.eval(u_minus, v_active)
            pv = self.eval(u_active, v_plus)
            pvm = self.eval(u_active, v_minus)
            ax = (pu[:, 0] - pum[:, 0]) / (u_plus - u_minus)
            ay = (pu[:, 1] - pum[:, 1]) / (u_plus - u_minus)
            bx = (pv[:, 0] - pvm[:, 0]) / (v_plus - v_minus)
            by = (pv[:, 1] - pvm[:, 1]) / (v_plus - v_minus)
            det = ax * by - ay * bx
            det = np.where(np.abs(det) < 1e-12, 1e-12, det)
            du = (-rx * by + ry * bx) / det
            dv = (-ax * ry + ay * rx) / det
            step = np.hypot(du, dv)
            factor = np.minimum(1.0, 0.1 / np.maximum(step, 1e-12))
            u[index] = np.clip(u_active + du * factor, 0.0, 1.0)
            v[index] = np.clip(v_active + dv * factor, 0.0, 1.0)

        p = self.eval(u, v)
        residual = np.hypot(p[:, 0] - pts[:, 0], p[:, 1] - pts[:, 1])
        return np.stack([u, v], axis=1), residual

    def render(
        self,
        source_bgr: np.ndarray,
        strip_rows: int = DEFAULT_STRIP_ROWS,
        interpolation: int = cv2.INTER_LINEAR,
    ) -> np.ndarray:
        """Remap ``source_bgr`` into the flattened page, strip by strip."""
        if strip_rows < MIN_STRIP_ROWS or strip_rows > MAX_STRIP_ROWS:
            raise DewarpError(
                f"strip_rows {strip_rows} outside [{MIN_STRIP_ROWS}, {MAX_STRIP_ROWS}]"
            )
        if source_bgr.ndim != 3 or source_bgr.shape[2] != 3:
            raise DewarpError("source must be an HxWx3 BGR uint8 image")
        height, width = int(source_bgr.shape[0]), int(source_bgr.shape[1])
        if (width, height) != self.image_size:
            raise DewarpError(
                f"source is {width}x{height}, map expects {self.image_size[0]}x{self.image_size[1]}"
            )

        out_w, out_h = self._output.width, self._output.height
        output = np.empty((out_h, out_w, 3), dtype=np.uint8)

        for y0 in range(0, out_h, strip_rows):
            y1 = min(out_h, y0 + strip_rows)
            per_pixel = self.per_pixel_strip_map(y0, y1)

            strip = cv2.remap(
                source_bgr,
                per_pixel[..., 0].astype(np.float32),
                per_pixel[..., 1].astype(np.float32),
                interpolation,
                borderMode=cv2.BORDER_REPLICATE,
            )
            output[y0:y1] = strip
        return output

    def per_pixel_strip_map(self, y0: int, y1: int) -> np.ndarray:
        """Bilinear interpolation of the coarse mesh for output rows ``[y0, y1)``.

        This is the exact per-pixel map the strip renderer feeds to ``cv2.remap``. Exposed so the
        B1 measurement compares that map with :meth:`eval`, rather than a re-implementation.
        """
        out_w, out_h = self._output.width, self._output.height
        if not (0 <= y0 < y1 <= out_h):
            raise DewarpError(f"strip rows [{y0}, {y1}) are outside the output image")
        mesh = self.coarse_mesh()

        gx = np.arange(out_w, dtype=np.float64) / (out_w - 1) * (COARSE_COLS - 1)
        x0 = np.minimum(np.floor(gx).astype(np.int64), COARSE_COLS - 2)
        tx = (gx - x0)[None, :]

        gy = np.arange(y0, y1, dtype=np.float64) / (out_h - 1) * (COARSE_ROWS - 1)
        yy0 = np.minimum(np.floor(gy).astype(np.int64), COARSE_ROWS - 2)
        ty = (gy - yy0)[:, None]

        m00 = mesh[yy0][:, x0]
        m10 = mesh[yy0][:, x0 + 1]
        m01 = mesh[yy0 + 1][:, x0]
        m11 = mesh[yy0 + 1][:, x0 + 1]
        top = m00 * (1.0 - tx)[..., None] + m10 * tx[..., None]
        bottom = m01 * (1.0 - tx)[..., None] + m11 * tx[..., None]
        return top * (1.0 - ty)[..., None] + bottom * ty[..., None]


def build_map(
    top: Sequence[Sequence[float]],
    bottom: Sequence[Sequence[float]],
    image_size: tuple[int, int],
    left: Sequence[Sequence[float]] | None = None,
    right: Sequence[Sequence[float]] | None = None,
    aspect: str = ASPECT_AUTO,
    target_dpi: int = 0,
) -> DewarpMap:
    """Convenience constructor from normalized point lists."""
    return DewarpMap(Contour(top, bottom, left, right), image_size, aspect, target_dpi)
