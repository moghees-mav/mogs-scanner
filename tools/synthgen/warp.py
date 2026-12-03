"""Known forward warp: flat page -> curved, perspective-projected image.

The page is a developable ruled surface. For a normalised horizontal coordinate ``s`` the
curvature profile is integrated to a tangent angle, then to a 3D cross-section ``(X(s), Z(s))``.
The page's vertical coordinate is the ruling direction, so

    P(s, v) = (X(s), y(v), Z(s))

is projected through a pinhole camera. The whole projection is then fitted into the output image
with a 2D similarity (equivalent to choosing focal length + principal point), which guarantees the
page stays inside the frame without changing the geometry.

``flat_to_image`` is the user-requested "backward mesh": flat-page pixel coordinates -> image pixel
coordinates. The analytic inverse is used only to rasterise the photo.
"""

from __future__ import annotations

from dataclasses import dataclass

import cv2
import numpy as np

from config import WarpParams

_GRID_SAMPLES = 601


def _rot_x(angle: float) -> np.ndarray:
    c, s = np.cos(angle), np.sin(angle)
    return np.array([[1.0, 0.0, 0.0], [0.0, c, -s], [0.0, s, c]], dtype=np.float64)


def _rot_y(angle: float) -> np.ndarray:
    c, s = np.cos(angle), np.sin(angle)
    return np.array([[c, 0.0, s], [0.0, 1.0, 0.0], [-s, 0.0, c]], dtype=np.float64)


def _rot_z(angle: float) -> np.ndarray:
    c, s = np.cos(angle), np.sin(angle)
    return np.array([[c, -s, 0.0], [s, c, 0.0], [0.0, 0.0, 1.0]], dtype=np.float64)


@dataclass(frozen=True)
class Projection:
    flat_width: int
    flat_height: int
    image_width: int
    image_height: int
    focal: float
    cx: float
    cy: float
    rotation: np.ndarray
    translation: np.ndarray
    aspect: float


class WarpModel:
    """A deterministic cylindrical/gutter/perspective warp for one sample."""

    def __init__(
        self,
        params: WarpParams,
        flat_width: int,
        flat_height: int,
        image_width: int,
        image_height: int,
    ) -> None:
        self.params = params
        self.flat_width = int(flat_width)
        self.flat_height = int(flat_height)
        self.image_width = int(image_width)
        self.image_height = int(image_height)
        self.aspect = (self.flat_height - 1.0) / (self.flat_width - 1.0)

        self._build_curve()
        self._fit_projection()

    # -- geometry ---------------------------------------------------------------------------
    def _build_curve(self) -> None:
        p = self.params
        s = np.linspace(-0.5, 0.5, _GRID_SAMPLES)
        g = np.exp(-0.5 * ((s - p.gutter_side * 0.40) / p.gutter_width) ** 2)
        kappa = p.bend * (0.35 + p.gutter * g)
        theta = np.concatenate(
            ([0.0], np.cumsum((kappa[:-1] + kappa[1:]) * 0.5 * np.diff(s)))
        )
        x = np.concatenate(
            ([0.0], np.cumsum((np.cos(theta[:-1]) + np.cos(theta[1:])) * 0.5 * np.diff(s)))
        )
        z = np.concatenate(
            ([0.0], np.cumsum((np.sin(theta[:-1]) + np.sin(theta[1:])) * 0.5 * np.diff(s)))
        )
        span = float(x[-1] - x[0])
        if abs(span) < 1e-6:
            span = 1.0
        self.s_grid = s
        self.theta = theta
        self.X = (x - x[0]) / span
        self.Z = (z - z[0]) / span
        self.Z -= float(self.Z.mean())
        self.dXds = np.cos(theta) / span
        self.dZds = np.sin(theta) / span

    def _raw_project(self, x, y, focal, cx, cy):
        s = np.asarray(x, dtype=np.float64) / (self.flat_width - 1.0) - 0.5
        yv = (np.asarray(y, dtype=np.float64) / (self.flat_height - 1.0) - 0.5) * self.aspect
        X = np.interp(s, self.s_grid, self.X)
        Z = np.interp(s, self.s_grid, self.Z)
        r = self.rotation
        t = self.translation
        qx = r[0, 0] * X + r[0, 1] * yv + r[0, 2] * Z + t[0]
        qy = r[1, 0] * X + r[1, 1] * yv + r[1, 2] * Z + t[1]
        qz = r[2, 0] * X + r[2, 1] * yv + r[2, 2] * Z + t[2]
        return focal * qx / qz + cx, focal * qy / qz + cy

    def _boundary_points(self) -> tuple[np.ndarray, np.ndarray]:
        n = 241
        xs = np.linspace(0.0, self.flat_width - 1.0, n)
        ys = np.linspace(0.0, self.flat_height - 1.0, n)
        z = np.zeros(n)
        top = self._raw_project(xs, z, 1.0, 0.0, 0.0)
        bottom = self._raw_project(xs, np.full(n, self.flat_height - 1.0), 1.0, 0.0, 0.0)
        left = self._raw_project(z, ys, 1.0, 0.0, 0.0)
        right = self._raw_project(np.full(n, self.flat_width - 1.0), ys, 1.0, 0.0, 0.0)
        return np.concatenate([top, bottom, left, right], axis=1)

    def _fit_projection(self) -> None:
        p = self.params
        self.rotation = (
            _rot_z(np.deg2rad(p.roll_deg))
            @ _rot_x(np.deg2rad(p.tilt_deg))
            @ _rot_y(np.deg2rad(p.yaw_deg))
        )
        self.translation = np.array([0.0, 0.0, 3.0], dtype=np.float64)
        focal0 = 1.0
        cx0 = self.image_width * 0.5
        cy0 = self.image_height * 0.5

        bx, by = self._boundary_points()
        bx0, bx1 = float(bx.min()), float(bx.max())
        by0, by1 = float(by.min()), float(by.max())
        bw = max(bx1 - bx0, 1e-6)
        bh = max(by1 - by0, 1e-6)
        scale = min(0.88 * self.image_width / bw, 0.88 * self.image_height / bh)

        self.focal = focal0 * scale
        self.cx = self.image_width * 0.5 - scale * (bx0 + bx1) * 0.5
        self.cy = self.image_height * 0.5 - scale * (by0 + by1) * 0.5

    # -- forward mapping --------------------------------------------------------------------
    def project(self, x, y) -> tuple[np.ndarray, np.ndarray]:
        return self._raw_project(x, y, self.focal, self.cx, self.cy)

    def project_with_jacobian(self, x, y):
        x = np.asarray(x, dtype=np.float64)
        y = np.asarray(y, dtype=np.float64)
        dsdx = 1.0 / (self.flat_width - 1.0)
        dyvdy = self.aspect / (self.flat_height - 1.0)
        s = x * dsdx - 0.5
        yv = (y / (self.flat_height - 1.0) - 0.5) * self.aspect
        X = np.interp(s, self.s_grid, self.X)
        Z = np.interp(s, self.s_grid, self.Z)
        dX = np.interp(s, self.s_grid, self.dXds) * dsdx
        dZ = np.interp(s, self.s_grid, self.dZds) * dsdx
        r = self.rotation
        t = self.translation
        qx = r[0, 0] * X + r[0, 1] * yv + r[0, 2] * Z + t[0]
        qy = r[1, 0] * X + r[1, 1] * yv + r[1, 2] * Z + t[1]
        qz = r[2, 0] * X + r[2, 1] * yv + r[2, 2] * Z + t[2]
        dqx_dx = r[0, 0] * dX + r[0, 2] * dZ
        dqy_dx = r[1, 0] * dX + r[1, 2] * dZ
        dqz_dx = r[2, 0] * dX + r[2, 2] * dZ
        dqx_dy = r[0, 1] * dyvdy
        dqy_dy = r[1, 1] * dyvdy
        dqz_dy = r[2, 1] * dyvdy
        den = qz * qz
        f = self.focal
        u = f * qx / qz + self.cx
        v = f * qy / qz + self.cy
        du_dx = f * (dqx_dx * qz - qx * dqz_dx) / den
        du_dy = f * (dqx_dy * qz - qx * dqz_dy) / den
        dv_dx = f * (dqy_dx * qz - qy * dqz_dx) / den
        dv_dy = f * (dqy_dy * qz - qy * dqz_dy) / den
        return u, v, du_dx, du_dy, dv_dx, dv_dy

    def mesh(self, grid: int = 65) -> np.ndarray:
        xs = np.linspace(0.0, self.flat_width - 1.0, grid)
        ys = np.linspace(0.0, self.flat_height - 1.0, grid)
        xx, yy = np.meshgrid(xs, ys, indexing="xy")
        u, v = self.project(xx, yy)
        out = np.stack([u, v], axis=-1)
        return np.round(out.astype(np.float64), 4).astype(np.float32)

    def contour(self, points: int = 9) -> dict[str, list[list[float]]]:
        n = int(points)
        xs = np.linspace(0.0, self.flat_width - 1.0, n)
        ys = np.linspace(0.0, self.flat_height - 1.0, n)
        z = np.zeros(n)
        top = self._normalised(*self.project(xs, z))
        bottom = self._normalised(*self.project(xs, np.full(n, self.flat_height - 1.0)))
        left = self._normalised(*self.project(z, ys))
        right = self._normalised(*self.project(np.full(n, self.flat_width - 1.0), ys))
        return {"top": top, "bottom": bottom, "left": left, "right": right}

    def _normalised(self, u, v) -> list[list[float]]:
        u = np.asarray(u) / float(self.image_width)
        v = np.asarray(v) / float(self.image_height)
        return [[round(float(a), 6), round(float(b), 6)] for a, b in zip(u, v)]

    def dense_polygon(self, n: int = 65) -> np.ndarray:
        xs = np.linspace(0.0, self.flat_width - 1.0, n)
        ys = np.linspace(0.0, self.flat_height - 1.0, n)
        z = np.zeros(n)
        top = np.stack(self.project(xs, z), axis=-1)
        bottom = np.stack(self.project(xs, np.full(n, self.flat_height - 1.0)), axis=-1)
        left = np.stack(self.project(z, ys), axis=-1)
        right = np.stack(self.project(np.full(n, self.flat_width - 1.0), ys), axis=-1)
        return np.concatenate([top, right[1:], bottom[::-1][1:], left[::-1][1:-1]], axis=0)

    def corners(self) -> np.ndarray:
        xs = np.array([0.0, self.flat_width - 1.0, self.flat_width - 1.0, 0.0])
        ys = np.array([0.0, 0.0, self.flat_height - 1.0, self.flat_height - 1.0])
        u, v = self.project(xs, ys)
        return np.stack([u, v], axis=-1)

    # -- inverse mapping (used to rasterise the photo) --------------------------------------
    def invert_map(self, iterations: int = 5) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
        h, w = self.image_height, self.image_width
        uu, vv = np.meshgrid(
            np.arange(w, dtype=np.float64), np.arange(h, dtype=np.float64), indexing="xy"
        )
        flat_corners = np.float32(
            [[0.0, 0.0], [self.flat_width - 1.0, 0.0],
             [self.flat_width - 1.0, self.flat_height - 1.0], [0.0, self.flat_height - 1.0]]
        )
        image_corners = np.float32(self.corners())
        hmat = cv2.getPerspectiveTransform(flat_corners, image_corners)
        hinv = np.linalg.inv(hmat)
        den = hinv[2, 0] * uu + hinv[2, 1] * vv + hinv[2, 2]
        den = np.where(np.abs(den) < 1e-12, 1e-12, den)
        x = (hinv[0, 0] * uu + hinv[0, 1] * vv + hinv[0, 2]) / den
        y = (hinv[1, 0] * uu + hinv[1, 1] * vv + hinv[1, 2]) / den
        x = np.clip(x, -0.5 * self.flat_width, 1.5 * self.flat_width)
        y = np.clip(y, -0.5 * self.flat_height, 1.5 * self.flat_height)

        max_step = 0.20 * min(self.flat_width, self.flat_height)
        for _ in range(iterations):
            pu, pv, du_dx, du_dy, dv_dx, dv_dy = self.project_with_jacobian(x, y)
            rx = pu - uu
            ry = pv - vv
            det = du_dx * dv_dy - du_dy * dv_dx
            det = np.where(np.abs(det) < 1e-9, 1e-9, det)
            dx = (dv_dy * rx - du_dy * ry) / det
            dy = (-dv_dx * rx + du_dx * ry) / det
            step = np.hypot(dx, dy)
            factor = np.minimum(1.0, max_step / np.maximum(step, 1e-9))
            x = x - dx * factor
            y = y - dy * factor
            x = np.clip(x, -0.25 * self.flat_width, 1.25 * self.flat_width)
            y = np.clip(y, -0.25 * self.flat_height, 1.25 * self.flat_height)

        pu, pv = self.project(x, y)
        residual = np.hypot(pu - uu, pv - vv)
        valid = (
            (residual < 1.25)
            & (x >= 0.0)
            & (x <= self.flat_width - 1.0)
            & (y >= 0.0)
            & (y <= self.flat_height - 1.0)
        )
        # Quantise the sampling grid so tiny libm differences cannot change pixel values.
        qx = np.round(x * 64.0) / 64.0
        qy = np.round(y * 64.0) / 64.0
        qx = np.clip(qx, 0.0, self.flat_width - 1.0)
        qy = np.clip(qy, 0.0, self.flat_height - 1.0)
        map_x = np.where(valid, qx, -1.0).astype(np.float32)
        map_y = np.where(valid, qy, -1.0).astype(np.float32)
        return map_x, map_y, valid


def mesh_geometry_is_valid(mesh: np.ndarray) -> bool:
    """Reject folds / self-intersections before rendering a sample."""
    dx = mesh[:-1, 1:] - mesh[:-1, :-1]
    dy = mesh[1:, :-1] - mesh[:-1, :-1]
    cross = dx[..., 0] * dy[..., 1] - dx[..., 1] * dy[..., 0]
    if not np.all(np.isfinite(cross)) or float(cross.min()) <= 1.0:
        return False
    return True


def build_warp(
    params: WarpParams,
    flat_width: int,
    flat_height: int,
    image_width: int,
    image_height: int,
    grid: int,
) -> tuple[WarpModel, np.ndarray] | None:
    """Try the requested parameters, then progressively calm them to avoid folds."""
    bend = params.bend
    gutter = params.gutter
    tilt = params.tilt_deg
    yaw = params.yaw_deg
    for attempt in range(8):
        candidate = WarpParams(
            bend=bend * (0.82 ** attempt),
            gutter=gutter * (0.82 ** attempt),
            gutter_width=params.gutter_width,
            gutter_side=params.gutter_side,
            tilt_deg=tilt * (0.90 ** attempt),
            yaw_deg=yaw * (0.90 ** attempt),
            roll_deg=params.roll_deg,
        )
        model = WarpModel(candidate, flat_width, flat_height, image_width, image_height)
        mesh = model.mesh(grid)
        if mesh_geometry_is_valid(mesh):
            return model, mesh
    return None
