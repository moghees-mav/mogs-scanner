"""Candidate dewarp models for the T-04c geometric-fidelity analysis.

Everything here is analysis tooling; it never ships in the app and it is **not** a port. The math
for each model is frozen in ``docs/adr/006-fidelity-analysis.md`` section 7 *before* it is run.

Models (all take the same ``Contour`` + image size as the shipped reference map):

- ``c0``  — the shipped reference: image-space arc-length boundaries + Coons patch.
- ``c0r`` — diagnostic: ``c0`` evaluated in ruled-only mode (side points suppressed).
- ``c1``  — ADR 006 C1: homography pre-rectification, the unmodified Coons map built in rectified
            space, composed back to image pixels.
- ``c2``  — ADR 006 C2: image-space Coons patch whose boundaries are reparameterised by *rectified*
            arc length (the ``u``/``v`` correspondence is the rectified page fraction).
- ``c3``  — ADR 006 C3: image-space arc length kept for ``u``; ``v`` is the projective parameter
            along the straight image ruling, through the same homography.

No model reads the GT mesh, the GT flat grid, or text lines: the only inputs are the contour points
and the image size.
"""

from __future__ import annotations

import cv2
import numpy as np

from reference_dewarp import (
    ASPECT_AUTO,
    Contour,
    DewarpError,
    DewarpMap,
    OutputSize,
    build_boundaries,
    compute_output_size,
)

RECTIFIED_ARC_SAMPLES = 257


def apply_homography(h: np.ndarray, points: np.ndarray) -> np.ndarray:
    """Apply a 3x3 homography to points of shape ``(..., 2)`` in double precision."""
    arr = np.asarray(points, dtype=np.float64)
    flat = arr.reshape(-1, 2)
    out = cv2.perspectiveTransform(flat.reshape(-1, 1, 2), np.asarray(h, dtype=np.float64))
    return out.reshape(arr.shape)


def four_point_homography(corners: np.ndarray, output_size) -> np.ndarray:
    """Exact projectivity mapping four image-px corners to the rectangle ``output_size``.

    ``corners`` are in the order ``top-left, top-right, bottom-right, bottom-left``. The 8x8 DLT is
    solved in double precision (OpenCV's helper is single precision), so the residual on the four
    correspondences is at the 1e-13 level rather than 1e-7.
    """
    src = np.asarray(corners, dtype=np.float64).reshape(4, 2)
    width = float(output_size.width - 1)
    height = float(output_size.height - 1)
    dst = np.array([[0.0, 0.0], [width, 0.0], [width, height], [0.0, height]], dtype=np.float64)

    rows = []
    for (x, y), (u, v) in zip(src, dst, strict=True):
        rows.append([x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u])
        rows.append([0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v])
    system = np.asarray(rows, dtype=np.float64)
    solution, _, rank, _ = np.linalg.lstsq(system[:, :8], system[:, 8], rcond=None)
    if rank < 8:
        raise DewarpError("four corner points are degenerate; cannot build a rectification")
    h = np.array(
        [
            [solution[0], solution[1], solution[2]],
            [solution[3], solution[4], solution[5]],
            [solution[6], solution[7], 1.0],
        ],
        dtype=np.float64,
    )
    if abs(h[2, 2]) < 1e-12:
        raise DewarpError("rectification homography has a vanishing scale")
    return h / h[2, 2]


def rectified_size_and_homography(
    contour: Contour,
    image_size: tuple[int, int],
    aspect: str = ASPECT_AUTO,
    target_dpi: int = 0,
) -> tuple[object, np.ndarray]:
    """AUTO output size from the **image-space** boundary lengths, plus the corner homography.

    The size rule is the ADR 005 section 5 rule applied by ``compute_output_size``: the same one
    ``c0`` uses, so ``c1`` differs in where the model is built, not in the size convention.
    """
    edges = build_boundaries(contour, image_size)
    output = compute_output_size(
        edges.top.length,
        edges.bottom.length,
        edges.left.length,
        edges.right.length,
        aspect,
        target_dpi,
    )
    homography = four_point_homography(
        np.array([edges.p00, edges.p10, edges.p11, edges.p01]), output
    )
    return output, homography


def contour_to_dict(contour: Contour) -> dict[str, np.ndarray]:
    return {
        "top": np.asarray(contour.top, dtype=np.float64),
        "bottom": np.asarray(contour.bottom, dtype=np.float64),
        "left": None if contour.left is None else np.asarray(contour.left, dtype=np.float64),
        "right": None if contour.right is None else np.asarray(contour.right, dtype=np.float64),
    }


def ruled_only_contour(contour: Contour) -> Contour:
    """The same top/bottom edges with the side points suppressed (c0r diagnostic)."""
    return Contour(contour.top, contour.bottom, None, None)


class _ReparameterizedEdge:
    """Wraps an edge curve and drives it by the arc length of its image under a homography."""

    def __init__(self, base, homography: np.ndarray, samples: int = RECTIFIED_ARC_SAMPLES) -> None:
        self.base = base
        parameter = np.linspace(0.0, 1.0, int(samples))
        points = np.asarray(base.eval_u(parameter), dtype=np.float64).reshape(-1, 2)
        mapped = apply_homography(homography, points)
        chord = np.linalg.norm(np.diff(mapped, axis=0), axis=1)
        self._parameter = parameter
        self._cumulative = np.concatenate([[0.0], np.cumsum(chord)])
        self._length = float(self._cumulative[-1])
        if not np.isfinite(self._length) or self._length <= 1e-9:
            raise DewarpError(f"{getattr(base, 'name', 'edge')}: rectified edge has no length")

    @property
    def length(self) -> float:
        return self._length

    def eval_u(self, u) -> np.ndarray:
        u_arr = np.asarray(u, dtype=np.float64)
        target = np.clip(u_arr, 0.0, 1.0) * self._length
        index = np.clip(
            np.searchsorted(self._cumulative, target, side="right") - 1,
            0,
            self._cumulative.size - 2,
        )
        span = self._cumulative[index + 1] - self._cumulative[index]
        span = np.where(span > 0.0, span, 1.0)
        fraction = (target - self._cumulative[index]) / span
        parameter = self._parameter[index] + fraction * (
            self._parameter[index + 1] - self._parameter[index]
        )
        return np.asarray(self.base.eval_u(parameter), dtype=np.float64).reshape(
            u_arr.shape + (2,)
        )


class RectifiedCoonsMap(DewarpMap):
    """C1: the stock Coons map built in rectified space and composed back to image pixels.

    ``eval`` returns **image** pixels (``H^-1(M_r(u, v))``), so ``invert``, ``coarse_mesh`` and
    ``render`` all work in image space as usual. ``top``/``bottom``/``left``/``right`` and
    ``boundary()`` are the **rectified-space** curves (that is the map the model is built from);
    sample image-space boundaries through ``eval`` (``eval(u, 0)``, ``eval(u, 1)``,
    ``eval(0, v)``, ``eval(1, v)``).
    """

    def __init__(
        self,
        contour: Contour,
        image_size: tuple[int, int],
        aspect: str = ASPECT_AUTO,
        target_dpi: int = 0,
    ) -> None:
        output, homography = rectified_size_and_homography(contour, image_size, aspect, target_dpi)
        self._image_homography = homography
        self._image_homography_inverse = np.linalg.inv(homography)

        edges = contour_to_dict(contour)
        image_scale = np.array([float(image_size[0]), float(image_size[1])], dtype=np.float64)
        scale = np.array([float(output.width), float(output.height)], dtype=np.float64)
        rectified: dict[str, object] = {}
        for name, points in edges.items():
            if points is None:
                rectified[name] = None
            else:
                # H acts on image pixels; the Contour stores normalized coordinates.
                rectified[name] = apply_homography(homography, points * image_scale) / scale
        rectified_contour = Contour(**rectified)
        super().__init__(rectified_contour, (output.width, output.height), aspect, target_dpi)
        # ``eval`` is image space from here on; the rectified coarse mesh is no longer the map.
        self._mesh = None
        self.image_size = (int(image_size[0]), int(image_size[1]))

    @property
    def rectified_output_size(self):
        return self._output

    def eval(self, u, v) -> np.ndarray:
        rectified = super().eval(u, v)
        return apply_homography(self._image_homography_inverse, rectified)


class PerspectiveArcMap(DewarpMap):
    """C2: image-space Coons patch, all four boundaries parameterised by rectified arc length."""

    def __init__(
        self,
        contour: Contour,
        image_size: tuple[int, int],
        aspect: str = ASPECT_AUTO,
        target_dpi: int = 0,
    ) -> None:
        super().__init__(contour, image_size, aspect, target_dpi)
        homography = four_point_homography(
            np.array([self.p00, self.p10, self.p11, self.p01]), self._output
        )
        self.top = _ReparameterizedEdge(self.top, homography)
        self.bottom = _ReparameterizedEdge(self.bottom, homography)
        self.left = _ReparameterizedEdge(self.left, homography)
        self.right = _ReparameterizedEdge(self.right, homography)
        self._output = compute_output_size(
            self.top.length,
            self.bottom.length,
            self.left.length,
            self.right.length,
            self.aspect,
            target_dpi,
        )
        self._mesh = None
        self._check_coarse_mesh()


class ProjectiveRulingMap(DewarpMap):
    """C3: image-space arc length for ``u``; the projective parameter along the ruling for ``v``.

    The page is modelled as a developable surface whose straight rulings project to straight image
    lines, so the point for ``(u, v)`` is ``H^-1((1-v) H(T(u)) + v H(B(u)))``. The side points are
    not used (that is the model), which is why ``c0r`` is measured alongside it.
    """

    def __init__(
        self,
        contour: Contour,
        image_size: tuple[int, int],
        aspect: str = ASPECT_AUTO,
        target_dpi: int = 0,
    ) -> None:
        # H must exist before the base constructor runs the coarse-mesh fold check, which calls
        # ``eval`` (this override). It is the same homography C1 uses: the AUTO size from the
        # image-space boundary lengths, corners to rectangle.
        _, homography = rectified_size_and_homography(contour, image_size, aspect, target_dpi)
        self._homography = homography
        self._homography_inverse = np.linalg.inv(homography)
        super().__init__(contour, image_size, aspect, target_dpi)
        self._mesh = None
        self._check_coarse_mesh()

    def eval(self, u, v) -> np.ndarray:
        u_arr, v_arr = np.broadcast_arrays(
            np.asarray(u, dtype=np.float64), np.asarray(v, dtype=np.float64)
        )
        top = np.asarray(self.top.eval_u(u_arr), dtype=np.float64)
        bottom = np.asarray(self.bottom.eval_u(u_arr), dtype=np.float64)
        a = apply_homography(self._homography, top)
        b = apply_homography(self._homography, bottom)
        mixed = (1.0 - v_arr)[..., None] * a + v_arr[..., None] * b
        return apply_homography(self._homography_inverse, mixed)


MAP_NAMES = ("c0", "c0r", "c1", "c2", "c3")
CANDIDATE_NAMES = ("c1", "c2", "c3")


def build_map(name: str, contour: Contour, image_size: tuple[int, int]) -> DewarpMap:
    """Construct one of :data:`MAP_NAMES` (AUTO aspect; the evaluation only uses AUTO)."""
    key = str(name).lower()
    if key == "c0":
        return DewarpMap(contour, image_size)
    if key == "c0r":
        return DewarpMap(ruled_only_contour(contour), image_size)
    if key == "c1":
        return RectifiedCoonsMap(contour, image_size)
    if key == "c2":
        return PerspectiveArcMap(contour, image_size)
    if key == "c3":
        return ProjectiveRulingMap(contour, image_size)
    raise DewarpError(f"unknown map {name!r}; expected one of {MAP_NAMES}")
