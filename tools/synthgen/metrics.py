"""Metric primitives used by the synthetic harness and its tests."""

from __future__ import annotations

import shutil
import subprocess
import tempfile
from pathlib import Path

import cv2
import numpy as np


def straightness_rms_px(points: np.ndarray) -> float:
    """RMS perpendicular distance of 2D points from their best-fit line (px)."""
    pts = np.asarray(points, dtype=np.float64)
    if pts.ndim != 2 or pts.shape[0] < 2:
        raise ValueError("straightness needs at least two 2D points")
    centred = pts - pts.mean(axis=0, keepdims=True)
    _, _, vt = np.linalg.svd(centred, full_matrices=False)
    direction = vt[0]
    along = (centred @ direction)[:, None] * direction[None, :]
    perpendicular = centred - along
    return float(np.sqrt(np.mean(np.sum(perpendicular * perpendicular, axis=1))))


def apply_homography(h: np.ndarray, points: np.ndarray) -> np.ndarray:
    pts = np.asarray(points, dtype=np.float64).reshape(-1, 1, 2)
    out = cv2.perspectiveTransform(pts, np.asarray(h, dtype=np.float64))
    return out.reshape(-1, 2)


def mesh_sample(mesh: np.ndarray, flat_size: tuple[int, int], x, y) -> np.ndarray:
    """Bilinear sample of the flat->image mesh at flat-page coordinates."""
    mesh = np.asarray(mesh, dtype=np.float64)
    grid = mesh.shape[0]
    fw, fh = float(flat_size[0] - 1), float(flat_size[1] - 1)
    x = np.asarray(x, dtype=np.float64)
    y = np.asarray(y, dtype=np.float64)
    gx = np.clip(x / fw * (grid - 1), 0.0, grid - 1.0)
    gy = np.clip(y / fh * (grid - 1), 0.0, grid - 1.0)
    x0 = np.minimum(np.floor(gx).astype(np.int64), grid - 2)
    y0 = np.minimum(np.floor(gy).astype(np.int64), grid - 2)
    tx = gx - x0
    ty = gy - y0
    p00 = mesh[y0, x0]
    p10 = mesh[y0, x0 + 1]
    p01 = mesh[y0 + 1, x0]
    p11 = mesh[y0 + 1, x0 + 1]
    top = p00 * (1 - tx)[..., None] + p10 * tx[..., None]
    bottom = p01 * (1 - tx)[..., None] + p11 * tx[..., None]
    return top * (1 - ty)[..., None] + bottom * ty[..., None]


def contour_polygon(contour: dict, image_size: tuple[int, int]) -> np.ndarray:
    w, h = image_size
    top = np.asarray(contour["top"], dtype=np.float64) * (w, h)
    right = np.asarray(contour["right"], dtype=np.float64) * (w, h)
    bottom = np.asarray(contour["bottom"], dtype=np.float64) * (w, h)
    left = np.asarray(contour["left"], dtype=np.float64) * (w, h)
    ordered = np.concatenate([top, right[1:], bottom[::-1][1:], left[::-1][1:-1]], axis=0)
    return ordered


def corner_quad(corners: dict, image_size: tuple[int, int]) -> np.ndarray:
    w, h = image_size
    order = ("top_left", "top_right", "bottom_right", "bottom_left")
    return np.asarray([corners[key] for key in order], dtype=np.float64) * (w, h)


def mask_iou(polygon_a: np.ndarray, polygon_b: np.ndarray, image_size: tuple[int, int]) -> float:
    w, h = image_size
    a = np.zeros((h, w), dtype=np.uint8)
    b = np.zeros((h, w), dtype=np.uint8)
    cv2.fillPoly(a, [np.round(polygon_a).astype(np.int32)], 1)
    cv2.fillPoly(b, [np.round(polygon_b).astype(np.int32)], 1)
    union = int(np.count_nonzero(a | b))
    if union == 0:
        return 1.0
    return float(np.count_nonzero(a & b)) / union


def control_point_error(
    contour: dict,
    flat_size: tuple[int, int],
    hmat: np.ndarray,
    image_size: tuple[int, int],
) -> float:
    """RMS px between GT top/bottom contour points and the 4-corner homography prediction.

    The prediction for each GT point is the homography applied to the same flat-page x, so a
    completely flat page scores exactly zero (no parameterisation bias from perspective).
    """
    w, h = image_size
    fw, fh = flat_size
    errors = []
    for edge_name, y in (("top", 0.0), ("bottom", fh - 1.0)):
        gt = np.asarray(contour[edge_name], dtype=np.float64) * (w, h)
        xs = np.linspace(0.0, fw - 1.0, len(gt))
        flat = np.stack([xs, np.full_like(xs, y)], axis=1)
        predicted = apply_homography(hmat, flat)
        errors.extend(np.linalg.norm(gt - predicted, axis=1).tolist())
    return float(np.sqrt(np.mean(np.square(errors))))


def mesh_sample_with_jacobian(mesh: np.ndarray, flat_size: tuple[int, int], x, y):
    """Bilinear sample of a flat->image mesh plus its two partial derivatives."""
    mesh = np.asarray(mesh, dtype=np.float64)
    grid = mesh.shape[0]
    fw, fh = float(flat_size[0] - 1), float(flat_size[1] - 1)
    x = np.asarray(x, dtype=np.float64)
    y = np.asarray(y, dtype=np.float64)
    gx = np.clip(x / fw * (grid - 1), 0.0, grid - 1.0)
    gy = np.clip(y / fh * (grid - 1), 0.0, grid - 1.0)
    x0 = np.minimum(np.floor(gx).astype(np.int64), grid - 2)
    y0 = np.minimum(np.floor(gy).astype(np.int64), grid - 2)
    tx = gx - x0
    ty = gy - y0
    p00 = mesh[y0, x0]
    p10 = mesh[y0, x0 + 1]
    p01 = mesh[y0 + 1, x0]
    p11 = mesh[y0 + 1, x0 + 1]
    top = p00 * (1 - tx)[..., None] + p10 * tx[..., None]
    bottom = p01 * (1 - tx)[..., None] + p11 * tx[..., None]
    point = top * (1 - ty)[..., None] + bottom * ty[..., None]
    dpdx = ((p10 - p00) * (1 - ty)[..., None] + (p11 - p01) * ty[..., None])
    dpdx = dpdx * ((grid - 1) / fw)
    dpdy = ((p01 - p00) * (1 - tx)[..., None] + (p11 - p10) * tx[..., None])
    dpdy = dpdy * ((grid - 1) / fh)
    return point, dpdx, dpdy


def invert_mesh_map(
    mesh: np.ndarray,
    flat_size: tuple[int, int],
    image_size: tuple[int, int],
    iterations: int = 10,
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Newton inversion of the bilinear ground-truth mesh (image px -> flat px).

    Used by the GT-consistency test: it lets the test warp the flat page into the image using
    *only* the emitted mesh, then compare with the renderer's own clean warped page.
    """
    w, h = image_size
    fw, fh = flat_size
    uu, vv = np.meshgrid(
        np.arange(w, dtype=np.float64), np.arange(h, dtype=np.float64), indexing="xy"
    )
    flat_corners = np.float32([[0, 0], [fw - 1, 0], [fw - 1, fh - 1], [0, fh - 1]])
    image_corners = np.float32([mesh[0, 0], mesh[0, -1], mesh[-1, -1], mesh[-1, 0]])
    hmat = cv2.getPerspectiveTransform(flat_corners, image_corners)
    hinv = np.linalg.inv(hmat)
    den = hinv[2, 0] * uu + hinv[2, 1] * vv + hinv[2, 2]
    den = np.where(np.abs(den) < 1e-12, 1e-12, den)
    x = (hinv[0, 0] * uu + hinv[0, 1] * vv + hinv[0, 2]) / den
    y = (hinv[1, 0] * uu + hinv[1, 1] * vv + hinv[1, 2]) / den
    x = np.clip(x, -0.25 * fw, 1.25 * fw)
    y = np.clip(y, -0.25 * fh, 1.25 * fh)
    max_step = 0.2 * min(fw, fh)
    for _ in range(iterations):
        point, dpdx, dpdy = mesh_sample_with_jacobian(mesh, flat_size, x, y)
        rx = point[..., 0] - uu
        ry = point[..., 1] - vv
        det = dpdx[..., 0] * dpdy[..., 1] - dpdx[..., 1] * dpdy[..., 0]
        det = np.where(np.abs(det) < 1e-9, 1e-9, det)
        dx = (dpdy[..., 1] * rx - dpdx[..., 1] * ry) / det
        dy = (-dpdy[..., 0] * rx + dpdx[..., 0] * ry) / det
        step = np.hypot(dx, dy)
        factor = np.minimum(1.0, max_step / np.maximum(step, 1e-9))
        x -= dx * factor
        y -= dy * factor
        x = np.clip(x, -0.25 * fw, 1.25 * fw)
        y = np.clip(y, -0.25 * fh, 1.25 * fh)
    point, _, _ = mesh_sample_with_jacobian(mesh, flat_size, x, y)
    residual = np.hypot(point[..., 0] - uu, point[..., 1] - vv)
    valid = (
        (residual < 1.5) & (x >= 0) & (x <= fw - 1) & (y >= 0) & (y <= fh - 1)
    )
    map_x = np.where(valid, x, -1.0).astype(np.float32)
    map_y = np.where(valid, y, -1.0).astype(np.float32)
    return map_x, map_y, valid


def find_tesseract() -> str | None:
    return shutil.which("tesseract")


def run_tesseract(image_rgb: np.ndarray, binary: str, psm: int = 6) -> str:
    with tempfile.TemporaryDirectory(prefix="synthgen-ocr-") as tmp:
        path = Path(tmp) / "crop.png"
        cv2.imwrite(str(path), cv2.cvtColor(image_rgb, cv2.COLOR_RGB2BGR))
        result = subprocess.run(
            [binary, str(path), "stdout", "--psm", str(psm)],
            capture_output=True,
            text=True,
            timeout=60,
            check=False,
        )
        return result.stdout


def levenshtein(a: str, b: str) -> int:
    if len(a) < len(b):
        a, b = b, a
    previous = list(range(len(b) + 1))
    for i, ca in enumerate(a, start=1):
        current = [i]
        for j, cb in enumerate(b, start=1):
            insert = current[j - 1] + 1
            delete = previous[j] + 1
            substitute = previous[j - 1] + (0 if ca == cb else 1)
            current.append(min(insert, delete, substitute))
        previous = current
    return previous[-1]


def normalise_ocr_text(text: str) -> str:
    return " ".join(text.split())
