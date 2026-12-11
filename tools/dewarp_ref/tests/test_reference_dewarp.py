"""Unit tests for the Python dewarp reference.

Run with:
    python -m unittest discover -s tools/dewarp_ref/tests -v
"""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

import cv2
import numpy as np

TOOL_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOL_ROOT))

from fidelity import fidelity_stats  # noqa: E402
from reference_dewarp import (  # noqa: E402
    ASPECT_A4,
    ASPECT_AUTO,
    COARSE_COLS,
    COARSE_ROWS,
    Contour,
    DewarpError,
    DewarpMap,
    EdgeCurve,
    compute_output_size,
    build_map,
)


def _bowed_contour(top_amp: float = 0.05, bottom_amp: float = 0.03) -> dict:
    t = np.linspace(0.0, 1.0, 9)
    top = np.stack([0.10 + 0.80 * t, 0.15 + top_amp * np.sin(np.pi * t)], axis=1)
    bottom = np.stack([0.10 + 0.80 * t, 0.85 + bottom_amp * np.sin(np.pi * t)], axis=1)
    v = np.linspace(0.0, 1.0, 7)
    left = np.stack([np.full_like(v, top[0, 0]), top[0, 1] + (bottom[0, 1] - top[0, 1]) * v], axis=1)
    right = np.stack(
        [np.full_like(v, top[-1, 0]), top[-1, 1] + (bottom[-1, 1] - top[-1, 1]) * v], axis=1
    )
    return {"top": top, "bottom": bottom, "left": left, "right": right}


def _spacing_cv(curve, count: int = 129) -> float:
    points = curve.sample_uniform(count)
    step = np.linalg.norm(np.diff(points, axis=0), axis=1)
    return float(np.std(step) / np.mean(step))


def _rotated_rectangle_contour(angle_deg: float) -> dict:
    """Rectangle turned about the image centre; its edges are not axis-aligned."""
    angle = np.deg2rad(angle_deg)
    cos_a, sin_a = np.cos(angle), np.sin(angle)
    cx, cy = 0.5, 0.5
    half_w, half_h = 0.18, 0.18
    n = 6
    top_local = np.stack(
        [np.linspace(-half_w, half_w, n), np.full(n, -half_h)], axis=1
    )
    bottom_local = np.stack(
        [np.linspace(-half_w, half_w, n), np.full(n, half_h)], axis=1
    )

    def rotate(points: np.ndarray) -> np.ndarray:
        x = cx + cos_a * points[:, 0] - sin_a * points[:, 1]
        y = cy + sin_a * points[:, 0] + cos_a * points[:, 1]
        return np.stack([x, y], axis=1)

    return {"top": rotate(top_local), "bottom": rotate(bottom_local)}


def _triangle_identity(predicted: np.ndarray, reference: np.ndarray) -> None:
    stats = fidelity_stats(predicted, reference)
    np.testing.assert_allclose(stats.aspect_ratio, 1.0, atol=1e-9)
    np.testing.assert_allclose(stats.rms_px, 0.0, atol=1e-9)
    np.testing.assert_allclose(stats.horizontal_scale_cv, 0.0, atol=1e-12)


class ArcLengthTest(unittest.TestCase):
    def test_semicircle_spacing_is_uniform_within_one_percent(self) -> None:
        angles = np.linspace(-np.pi / 2.0, np.pi / 2.0, 9)
        points = np.stack([100.0 + 100.0 * np.cos(angles), 200.0 + 100.0 * np.sin(angles)], axis=1)
        curve = EdgeCurve(points, "semicircle")

        self.assertLess(_spacing_cv(curve), 0.01, "semicircle arc-length spacing is not uniform")

    def test_wavy_edge_spacing_is_uniform_within_one_percent(self) -> None:
        t = np.linspace(0.0, 1.0, 9)
        points = np.stack([20.0 + 700.0 * t, 100.0 + 60.0 * np.sin(2.5 * np.pi * t)], axis=1)
        curve = EdgeCurve(points, "wavy")

        self.assertLess(_spacing_cv(curve), 0.01, "wavy edge arc-length spacing is not uniform")

    def test_straight_edge_spacing_is_exact(self) -> None:
        points = np.array([[10.0, 20.0], [110.0, 20.0], [210.0, 20.0], [310.0, 20.0]])
        curve = EdgeCurve(points, "straight")
        step = np.linalg.norm(np.diff(curve.sample_uniform(200), axis=0), axis=1)

        self.assertAlmostEqual(float(step.mean()), 300.0 / 199.0, places=9)
        self.assertLess(_spacing_cv(curve, 200), 1e-9)

    def test_arc_length_matches_analytic_semicircle(self) -> None:
        angles = np.linspace(-np.pi / 2.0, np.pi / 2.0, 9)
        points = np.stack([100.0 + 100.0 * np.cos(angles), 200.0 + 100.0 * np.sin(angles)], axis=1)
        curve = EdgeCurve(points, "semicircle")

        # Catmull-Rom through 9 circle points is slightly shorter than the true arc.
        self.assertAlmostEqual(curve.length / (np.pi * 100.0), 1.0, delta=0.01)


class FlatPageTest(unittest.TestCase):
    def setUp(self) -> None:
        self.width, self.height = 200, 260
        rows = np.arange(self.height, dtype=np.float32)[:, None]
        cols = np.arange(self.width, dtype=np.float32)[None, :]
        self.source = np.stack(
            [
                np.broadcast_to(cols, (self.height, self.width)),
                np.broadcast_to(rows, (self.height, self.width)),
                np.broadcast_to(0.5 * (cols + rows), (self.height, self.width)),
            ],
            axis=2,
        ).astype(np.uint8)
        xs = np.array([10.0, 70.0, 130.0, 190.0])
        top = np.stack([xs / self.width, np.full_like(xs, 20.0 / self.height)], axis=1)
        bottom = np.stack([xs / self.width, np.full_like(xs, 240.0 / self.height)], axis=1)
        self.contour = Contour(top, bottom)

    def test_flat_page_is_returned_unchanged_within_one_grey_level(self) -> None:
        page = DewarpMap(self.contour, (self.width, self.height), ASPECT_AUTO)
        self.assertEqual((page.output_size.width, page.output_size.height), (181, 221))

        rendered = page.render(self.source, strip_rows=128, interpolation=cv2.INTER_LINEAR)
        expected = self.source[20:241, 10:191]

        self.assertEqual(rendered.shape, expected.shape)
        difference = np.abs(rendered.astype(np.int16) - expected.astype(np.int16))
        self.assertLessEqual(int(difference.max()), 1, "flat page changed by more than 1 grey level")
        self.assertLess(float(difference.mean()), 0.01)

    def test_map_is_exactly_affine_for_a_rectangle(self) -> None:
        page = DewarpMap(self.contour, (self.width, self.height), ASPECT_AUTO)
        for u, v in ((0.0, 0.0), (0.25, 0.5), (1.0, 1.0), (0.75, 0.2)):
            point = page.eval(u, v)
            np.testing.assert_allclose(
                point,
                (10.0 + 180.0 * u, 20.0 + 220.0 * v),
                atol=1e-9,
                err_msg=f"affine map wrong at ({u}, {v})",
            )


class CoonsTest(unittest.TestCase):
    def test_identity_with_side_points_equals_ruled_only(self) -> None:
        bowed = _bowed_contour()
        with_sides = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        ruled = DewarpMap(
            Contour(bowed["top"], bowed["bottom"]), (800, 1000), ASPECT_AUTO
        )

        self.assertTrue(ruled.ruled_only)
        u = np.random.default_rng(7).random((20, 20))
        v = np.random.default_rng(8).random((20, 20))
        np.testing.assert_allclose(with_sides.eval(u, v), ruled.eval(u, v), atol=1e-9)

    def test_ruled_patch_matches_boundary_curves(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(bowed["top"], bowed["bottom"]), (800, 1000), ASPECT_AUTO)

        u = np.linspace(0.0, 1.0, 37)
        np.testing.assert_allclose(page.eval(u, 0.0), page.top.eval_u(u), atol=1e-12)
        np.testing.assert_allclose(page.eval(u, 1.0), page.bottom.eval_u(u), atol=1e-12)

    def test_coons_patch_respects_side_curves(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)

        v = np.linspace(0.0, 1.0, 23)
        np.testing.assert_allclose(page.eval(0.0, v), page.left.eval_u(v), atol=1e-12)
        np.testing.assert_allclose(page.eval(1.0, v), page.right.eval_u(v), atol=1e-12)

    def test_corner_consistency(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)

        np.testing.assert_allclose(page.eval(0.0, 0.0), page.p00, atol=1e-12)
        np.testing.assert_allclose(page.eval(1.0, 0.0), page.p10, atol=1e-12)
        np.testing.assert_allclose(page.eval(0.0, 1.0), page.p01, atol=1e-12)
        np.testing.assert_allclose(page.eval(1.0, 1.0), page.p11, atol=1e-12)

    def test_coarse_mesh_shape_and_corners(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        mesh = page.coarse_mesh()

        self.assertEqual(mesh.shape, (COARSE_ROWS, COARSE_COLS, 2))
        np.testing.assert_allclose(mesh[0, 0], page.p00, atol=1e-12)
        np.testing.assert_allclose(mesh[0, -1], page.p10, atol=1e-12)
        np.testing.assert_allclose(mesh[-1, 0], page.p01, atol=1e-12)
        np.testing.assert_allclose(mesh[-1, -1], page.p11, atol=1e-12)


class ValidationTest(unittest.TestCase):
    def test_rejects_too_few_top_points(self) -> None:
        top = np.array([[0.1, 0.2], [0.5, 0.2], [0.9, 0.2]])
        bottom = np.array([[0.1, 0.8], [0.5, 0.8], [0.9, 0.8]])
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_rejects_too_few_bottom_points(self) -> None:
        top = np.array([[0.1, 0.2], [0.5, 0.2], [0.9, 0.2], [0.95, 0.2]])
        bottom = np.array([[0.1, 0.8], [0.5, 0.8], [0.9, 0.8]])
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_rejects_non_monotonic_top(self) -> None:
        top = np.array([[0.1, 0.2], [0.3, 0.21], [0.25, 0.22], [0.9, 0.2]])
        bottom = np.array([[0.1, 0.8], [0.4, 0.8], [0.6, 0.8], [0.9, 0.8]])
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_rejects_duplicate_points(self) -> None:
        top = np.array([[0.1, 0.2], [0.1, 0.2], [0.5, 0.2], [0.9, 0.2]])
        bottom = np.array([[0.1, 0.8], [0.4, 0.8], [0.6, 0.8], [0.9, 0.8]])
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_accepts_the_maximum_edge_point_count(self) -> None:
        x = np.linspace(0.1, 0.9, 64)
        top = np.stack([x, np.full_like(x, 0.2)], axis=1)
        bottom = np.stack([x, np.full_like(x, 0.8)], axis=1)
        contour = Contour(top, bottom)
        self.assertEqual(contour.top.shape[0], 64)

    def test_rejects_more_than_the_maximum_edge_point_count(self) -> None:
        x = np.linspace(0.1, 0.9, 65)
        top = np.stack([x, np.full_like(x, 0.2)], axis=1)
        bottom = np.stack([np.linspace(0.1, 0.9, 4), np.full(4, 0.8)], axis=1)
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_rejects_more_than_the_maximum_side_point_count(self) -> None:
        left = np.stack(
            [np.full(65, 0.1), np.linspace(0.2, 0.8, 65)],
            axis=1,
        )
        with self.assertRaises(DewarpError):
            Contour(
                [[0.1, 0.2], [0.4, 0.2], [0.6, 0.2], [0.9, 0.2]],
                [[0.1, 0.8], [0.4, 0.8], [0.6, 0.8], [0.9, 0.8]],
                left=left,
            )

    def test_rejects_self_looping_edge(self) -> None:
        # The edge walks forward, doubles back, then continues: projection on the chord reverses.
        top = np.array(
            [[0.10, 0.20], [0.30, 0.20], [0.70, 0.22], [0.40, 0.24], [0.90, 0.20]]
        )
        bottom = np.array([[0.10, 0.80], [0.40, 0.80], [0.70, 0.80], [0.90, 0.80]])
        with self.assertRaises(DewarpError):
            Contour(top, bottom)

    def test_accepts_contour_rotated_60_degrees(self) -> None:
        contour = Contour(**_rotated_rectangle_contour(60.0))
        page = DewarpMap(contour, (800, 1000), ASPECT_AUTO)
        self.assertGreater(page.output_size.width, 1)
        self.assertGreater(page.output_size.height, 1)

    def test_accepts_contour_rotated_90_degrees(self) -> None:
        # A 90-degree page has a top edge that is vertical: x is constant, y increases.
        contour = Contour(**_rotated_rectangle_contour(90.0))
        page = DewarpMap(contour, (800, 1000), ASPECT_AUTO)
        self.assertGreater(page.output_size.width, 1)
        self.assertGreater(page.output_size.height, 1)

    def test_rejects_folded_contour(self) -> None:
        # Top is flat; bottom rises through it, so the coarse cells near the right flip sign.
        top = np.array([[0.10, 0.50], [0.40, 0.50], [0.70, 0.50], [0.90, 0.50]])
        bottom = np.array([[0.10, 0.80], [0.40, 0.62], [0.70, 0.42], [0.90, 0.25]])
        with self.assertRaises(DewarpError):
            DewarpMap(Contour(top, bottom), (800, 1000), ASPECT_AUTO)

    def test_min_cell_area_ratio_is_reported_for_a_valid_page(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)

        ratio = page.min_cell_area_ratio
        self.assertGreaterEqual(ratio, 0.0)
        self.assertLessEqual(ratio, 1.0)
        self.assertGreater(ratio, 0.1, "ordinary bowed page should not be near-degenerate")

    def test_side_endpoint_within_tolerance_is_snapped(self) -> None:
        bowed = _bowed_contour()
        left = np.array(bowed["left"], copy=True)
        left[0] = left[0] + np.array([5e-4, 5e-4])
        contour = Contour(bowed["top"], bowed["bottom"], left, bowed["right"])

        np.testing.assert_array_equal(contour.left[0], contour.top[0])

    def test_side_endpoint_outside_tolerance_is_rejected(self) -> None:
        bowed = _bowed_contour()
        left = np.array(bowed["left"], copy=True)
        left[0] = left[0] + np.array([2e-3, 0.0])
        with self.assertRaises(DewarpError):
            Contour(bowed["top"], bowed["bottom"], left, bowed["right"])

    def test_rejects_unknown_aspect(self) -> None:
        with self.assertRaises(DewarpError):
            compute_output_size(100.0, 100.0, 140.0, 140.0, aspect="b5")

    def test_rejects_bad_strip_rows(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        with self.assertRaises(DewarpError):
            page.render(np.zeros((1000, 800, 3), np.uint8), strip_rows=8)


class OutputSizeTest(unittest.TestCase):
    def test_auto_uses_measured_lengths(self) -> None:
        size = compute_output_size(100.0, 100.0, 140.0, 140.0, ASPECT_AUTO)
        self.assertEqual((size.width, size.height), (101, 141))

    def test_a4_at_200_dpi(self) -> None:
        size = compute_output_size(100.0, 100.0, 140.0, 140.0, ASPECT_A4, target_dpi=200)
        self.assertEqual((size.width, size.height), (1654, 2339))

    def test_a4_at_200_dpi_landscape(self) -> None:
        size = compute_output_size(200.0, 200.0, 100.0, 100.0, ASPECT_A4, target_dpi=200)
        self.assertEqual((size.width, size.height), (2339, 1654))

    def test_paper_override_without_dpi_keeps_measured_short_side(self) -> None:
        size = compute_output_size(100.0, 100.0, 140.0, 140.0, ASPECT_A4)
        self.assertEqual(size.width, 101)
        self.assertEqual(size.height, round(101 * 297 / 210))

    def test_rejects_absurd_output(self) -> None:
        with self.assertRaises(DewarpError):
            compute_output_size(1e9, 1e9, 1e9, 1e9, ASPECT_AUTO)

    def test_rejects_non_finite_measurements_before_rounding(self) -> None:
        for bad in (float("nan"), float("inf"), -float("inf")):
            with self.subTest(value=bad), self.assertRaises(DewarpError):
                compute_output_size(bad, 100.0, 140.0, 140.0, ASPECT_AUTO)

    def test_rejects_extent_above_the_output_side_limit(self) -> None:
        with self.assertRaises(DewarpError):
            compute_output_size(20001.0, 100.0, 140.0, 140.0, ASPECT_AUTO)


class InvertTest(unittest.TestCase):
    def test_invert_round_trip(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        rng = np.random.default_rng(11)
        u = rng.uniform(0.05, 0.95, 200)
        v = rng.uniform(0.05, 0.95, 200)
        points = page.eval(u, v)

        uv, residual = page.invert(points)

        self.assertLess(float(residual.max()), 1e-6)
        np.testing.assert_allclose(uv[:, 0], u, atol=1e-6)
        np.testing.assert_allclose(uv[:, 1], v, atol=1e-6)

    def test_invert_reports_large_residual_outside_page(self) -> None:
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        _, residual = page.invert(np.array([[-5000.0, -5000.0]]))

        self.assertGreater(float(residual[0]), 1.0)

    def test_invert_points_just_inside_the_boundary(self) -> None:
        # Regression: points within a few pixels of an edge used to strand Newton on the clamped
        # boundary because the forward difference in u was identically zero there (4.6 px
        # residual in sample 0148_heavy). One-sided differences fixed it.
        bowed = _bowed_contour()
        page = DewarpMap(Contour(**bowed), (800, 1000), ASPECT_AUTO)
        u = np.array([1.0 - 1e-4, 1.0 - 1e-5, 1e-5, 1e-4, 0.5])
        v = np.full_like(u, 0.25)
        points = page.eval(u, v)

        uv, residual = page.invert(points)

        self.assertLess(float(residual.max()), 1e-9)
        np.testing.assert_allclose(uv[:, 0], u, atol=1e-7)


class FidelityTest(unittest.TestCase):
    @staticmethod
    def _grid(rows: int = 65, cols: int = 65) -> np.ndarray:
        gx, gy = np.meshgrid(
            np.linspace(0.0, 100.0, cols), np.linspace(0.0, 140.0, rows), indexing="xy"
        )
        return np.stack([gx, gy], axis=-1)

    def test_identity_has_zero_error_and_unit_aspect(self) -> None:
        grid = self._grid()
        _triangle_identity(grid, grid)

    def test_detects_global_anisotropic_stretch(self) -> None:
        reference = self._grid()
        predicted = reference * np.array([1.2, 0.9]) + np.array([3.0, -2.0])

        stats = fidelity_stats(predicted, reference)

        np.testing.assert_allclose(stats.rms_px, 0.0, atol=1e-9)
        np.testing.assert_allclose(stats.aspect_ratio, 1.2 / 0.9, rtol=1e-12)
        np.testing.assert_allclose(stats.horizontal_scale_cv, 0.0, atol=1e-12)

    def test_detects_nonuniform_horizontal_scale(self) -> None:
        reference = self._grid()
        predicted = reference.copy()
        # Smooth compression/expansion along x: local scale varies, global fit stays ~1.
        predicted[..., 0] = reference[..., 0] + 8.0 * np.sin(
            2.0 * np.pi * reference[..., 0] / 100.0
        )

        stats = fidelity_stats(predicted, reference)

        self.assertGreater(stats.horizontal_scale_cv, 0.15)
        # The global fit absorbs some of the ripple, but stays in the unit-scale neighbourhood;
        # the point of the metric is that the local CV sees what a global fit cannot.
        self.assertAlmostEqual(stats.aspect_ratio, 1.0, delta=0.2)


class FixtureTest(unittest.TestCase):
    """The committed androidTest fixtures must still reproduce from the current reference."""

    FIXTURE_DIR = TOOL_ROOT.parents[1] / "core/imaging/src/androidTest/assets/dewarp"

    def test_fixtures_match_the_reference(self) -> None:
        manifest = json.loads((self.FIXTURE_DIR / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(len(manifest["fixtures"]), 5)
        for fixture in manifest["fixtures"]:
            name = fixture["name"]
            with self.subTest(fixture=name):
                payload = json.loads((self.FIXTURE_DIR / f"{name}.json").read_text(encoding="utf-8"))
                contour = Contour(
                    np.asarray(payload["contour"]["top"], dtype=np.float64),
                    np.asarray(payload["contour"]["bottom"], dtype=np.float64),
                    None if payload["contour"]["left"] is None
                    else np.asarray(payload["contour"]["left"], dtype=np.float64),
                    None if payload["contour"]["right"] is None
                    else np.asarray(payload["contour"]["right"], dtype=np.float64),
                )
                page = DewarpMap(contour, tuple(payload["imageSize"]), ASPECT_AUTO)
                self.assertEqual(
                    [page.output_size.width, page.output_size.height], payload["outputSize"]
                )

                columns = payload["mapColumns"]
                rows = payload["mapRows"]
                u, v = np.meshgrid(
                    np.linspace(0.0, 1.0, columns), np.linspace(0.0, 1.0, rows), indexing="xy"
                )
                expected = np.asarray(page.eval(u, v)).reshape(-1, 2)
                stored = np.asarray(payload["mapPixels"], dtype=np.float64)
                np.testing.assert_allclose(stored, expected, atol=2e-6)

                image = cv2.imread(str(self.FIXTURE_DIR / f"{name}_expected.png"))
                self.assertIsNotNone(image)
                self.assertEqual(image.shape[0], page.output_size.height)
                self.assertEqual(image.shape[1], page.output_size.width)


if __name__ == "__main__":
    unittest.main()
