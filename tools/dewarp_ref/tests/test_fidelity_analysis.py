"""Unit tests for the T-04c fidelity analysis helpers and candidate models (ADR 006).

Run with:
    python -m unittest discover -s tools/dewarp_ref/tests -v

These tests encode the *math claims* of ADR 006 section 7, not tuned numbers: on a plane page
under a pinhole camera (no bend), C1 must reproduce the page exactly, C2 must fix only the
horizontal parameterisation, and C3 must fix only the vertical one.
"""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parents[1]
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import analysis as an  # noqa: E402
import evaluate_dewarp as ed  # noqa: E402
from candidates import (  # noqa: E402
    PerspectiveArcMap,
    ProjectiveRulingMap,
    RectifiedCoonsMap,
    _ReparameterizedEdge,
    build_map,
    four_point_homography,
    rectified_size_and_homography,
)
from fidelity import (  # noqa: E402
    border_margin_mask,
    fidelity_residuals,
    fidelity_ring_split,
    fidelity_stats,
    local_scale_maps,
    pearson,
)
from reference_dewarp import (  # noqa: E402
    Contour,
    DewarpMap,
    OutputSize,
    build_boundaries,
)


def _perspective_sample(
    flat_size: tuple[int, int] = (340, 470),
    image_size: tuple[int, int] = (400, 500),
) -> tuple[dict, np.ndarray, dict]:
    """A plane page (no bend, no gutter) under a pinhole camera, from the generator itself."""
    from config import WarpParams
    from warp import WarpModel

    params = WarpParams(
        bend=0.0, gutter=0.0, gutter_width=0.1, gutter_side=1,
        tilt_deg=14.0, yaw_deg=9.0, roll_deg=3.0,
    )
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
    ) * np.array(image_size, dtype=np.float64)
    gt = {
        "id": "unit_perspective",
        "tier": "heavy",
        "flat_size": list(flat_size),
        "image_size": list(image_size),
        "corners": {
            "top_left": corners[0] / np.array(image_size),
            "top_right": corners[1] / np.array(image_size),
            "bottom_right": corners[2] / np.array(image_size),
            "bottom_left": corners[3] / np.array(image_size),
        },
    }
    return gt, mesh, contour


def _predicted(page, gt: dict, mesh: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    flat, uv = an.flat_grid(gt)
    predicted, _ = an.invert_map_at_mesh(page, gt, mesh, uv)
    return predicted, flat


def _scale_cv(maps: dict[str, np.ndarray], key: str) -> float:
    values = np.asarray(maps[key], dtype=np.float64).ravel()
    return float(np.std(values) / abs(np.mean(values)))


class BorderMaskTests(unittest.TestCase):
    def test_two_outer_grid_lines_on_the_65_point_grid(self) -> None:
        mask = border_margin_mask((65, 65))
        self.assertEqual(int(np.count_nonzero(mask)), 504)
        rows = np.nonzero(mask.all(axis=1))[0].tolist()
        cols = np.nonzero(mask.all(axis=0))[0].tolist()
        self.assertEqual(rows, [0, 1, 63, 64])
        self.assertEqual(cols, [0, 1, 63, 64])
        # Index 2 sits at 2/64 = 3.1% > 2%, so it is interior.
        self.assertFalse(mask[2, 2])
        self.assertTrue(mask[1, 30])

    def test_majority_of_points_are_interior(self) -> None:
        mask = border_margin_mask((65, 65))
        self.assertGreater(int(np.count_nonzero(~mask)), 3500)


class FidelitySplitTests(unittest.TestCase):
    def setUp(self) -> None:
        grid = 65
        xs = np.linspace(0.0, 679.0, grid)
        ys = np.linspace(0.0, 939.0, grid)
        gx, gy = np.meshgrid(xs, ys, indexing="xy")
        self.reference = np.stack([gx, gy], axis=-1)

    def test_identity_grid_has_no_error(self) -> None:
        split = fidelity_ring_split(self.reference.copy(), self.reference)
        self.assertAlmostEqual(split.stats.rms_px, 0.0, places=12)
        self.assertAlmostEqual(split.stats.aspect_ratio, 1.0, places=12)
        self.assertAlmostEqual(split.rms_ring, 0.0, places=12)
        self.assertAlmostEqual(split.rms_interior, 0.0, places=12)
        self.assertAlmostEqual(split.ring_share, 0.0, places=12)
        self.assertEqual(split.ring_points, 504)

    def test_boundary_only_error_lands_in_the_ring(self) -> None:
        predicted = self.reference.copy()
        ring = border_margin_mask(predicted.shape[:2])
        predicted[ring, 0] += 30.0
        split = fidelity_ring_split(predicted, self.reference)
        # The global fit absorbs part of the shift, so the interior is not exactly zero; the
        # point is that the ring dominates the reported RMS.
        self.assertGreater(split.rms_ring, 3.0 * split.rms_interior)
        self.assertGreater(split.ring_share, 0.7)

    def test_split_keeps_the_global_fit(self) -> None:
        predicted = self.reference * np.array([1.02, 0.98])
        plain = fidelity_stats(predicted, self.reference)
        split = fidelity_ring_split(predicted, self.reference)
        self.assertAlmostEqual(plain.rms_px, split.stats.rms_px, places=12)
        self.assertAlmostEqual(plain.aspect_ratio, split.stats.aspect_ratio, places=12)
        self.assertAlmostEqual(plain.horizontal_scale_cv, split.stats.horizontal_scale_cv, places=12)

    def test_residuals_match_stats(self) -> None:
        predicted = self.reference * 1.01 + np.array([3.0, -2.0])
        residual, stats = fidelity_residuals(predicted, self.reference)
        direct = fidelity_stats(predicted, self.reference)
        self.assertEqual(residual.shape, predicted.shape)
        self.assertAlmostEqual(stats.rms_px, direct.rms_px, places=12)

    def test_local_scale_maps(self) -> None:
        maps = local_scale_maps(self.reference.copy(), self.reference)
        self.assertEqual(maps["sx"].shape, (65, 64))
        self.assertEqual(maps["sy"].shape, (64, 65))
        self.assertTrue(np.allclose(maps["sx"], 1.0))
        self.assertTrue(np.allclose(maps["sy"], 1.0))
        stretched = self.reference * np.array([1.5, 0.75])
        maps = local_scale_maps(stretched, self.reference)
        self.assertTrue(np.allclose(maps["sx"], 1.5))
        self.assertTrue(np.allclose(maps["sy"], 0.75))

    def test_pearson(self) -> None:
        a = np.linspace(-1.0, 1.0, 50)
        self.assertAlmostEqual(pearson(a, a), 1.0, places=9)
        self.assertAlmostEqual(pearson(a, -a), -1.0, places=9)
        self.assertEqual(pearson(a, np.ones_like(a)), 0.0)


class HomographyTests(unittest.TestCase):
    def test_maps_the_four_corners_exactly(self) -> None:
        corners = np.array([[12.0, 20.0], [610.0, 8.0], [640.0, 790.0], [5.0, 800.0]])
        output = OutputSize(width=646, height=805)
        h = four_point_homography(corners, output)
        expected = np.array([[0.0, 0.0], [645.0, 0.0], [645.0, 804.0], [0.0, 804.0]])
        mapped = np.array([h @ np.array([*point, 1.0]) for point in corners])
        mapped = mapped[:, :2] / mapped[:, 2:3]
        self.assertTrue(np.allclose(mapped, expected, atol=1e-9))

    def test_degenerate_corners_are_rejected(self) -> None:
        corners = np.array([[0.0, 0.0], [10.0, 0.0], [20.0, 0.0], [30.0, 0.0]])
        output = OutputSize(width=100, height=100)
        with self.assertRaises(Exception):
            four_point_homography(corners, output)


class CandidateMathTests(unittest.TestCase):
    """On a plane page C1 is exact, C2 fixes u only, C3 fixes v only (ADR 006 section 7)."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.gt, cls.mesh, cls.contour_dict = _perspective_sample()
        cls.contour = Contour(**cls.contour_dict)
        cls.image_size = tuple(cls.gt["image_size"])
        cls.maps = {
            name: build_map(name, cls.contour, cls.image_size)
            for name in ("c0", "c1", "c2", "c3")
        }

    def test_c1_reproduces_a_plane_page(self) -> None:
        predicted, flat = _predicted(self.maps["c1"], self.gt, self.mesh)
        stats = fidelity_stats(predicted, flat)
        # The GT mesh is stored at 1e-4 px (float32) and the contour at 1e-6 normalized, so the
        # control tolerance is the quantisation level, not machine precision.
        self.assertLess(stats.rms_px, 1e-3)
        self.assertLess(abs(stats.aspect_ratio - 1.0), 1e-4)
        self.assertLess(stats.horizontal_scale_cv, 1e-3)

    def test_c0_does_not_reproduce_a_plane_page(self) -> None:
        predicted, flat = _predicted(self.maps["c0"], self.gt, self.mesh)
        stats = fidelity_stats(predicted, flat)
        self.assertGreater(stats.rms_px, 1.0)

    def test_c2_fixes_only_the_horizontal_parameterisation(self) -> None:
        maps = an.scale_maps(self.maps["c2"], self.gt, self.mesh)
        c0_maps = an.scale_maps(self.maps["c0"], self.gt, self.mesh)
        # Rectified arc length is the page fraction on a plane page, so the Coons blend is exact
        # in both axes (see the ADR 006 results note on C2).
        self.assertLess(_scale_cv(maps, "sx"), 1e-3)
        self.assertLess(_scale_cv(maps, "sy"), 1e-3)
        self.assertGreater(_scale_cv(c0_maps, "sx"), 1e-2)

    def test_c3_fixes_only_the_vertical_parameterisation(self) -> None:
        maps = an.scale_maps(self.maps["c3"], self.gt, self.mesh)
        c0_maps = an.scale_maps(self.maps["c0"], self.gt, self.mesh)
        self.assertLess(_scale_cv(maps, "sy"), 1e-4)
        self.assertGreater(_scale_cv(maps, "sx"), 1e-2)
        self.assertGreater(_scale_cv(c0_maps, "sy"), 1e-2)

    def test_rectified_size_matches_the_c0_rule(self) -> None:
        output, homography = rectified_size_and_homography(self.contour, self.image_size)
        self.assertEqual(
            (output.width, output.height),
            (
                self.maps["c0"].output_size.width,
                self.maps["c0"].output_size.height,
            ),
        )
        edges = build_boundaries(self.contour, self.image_size)
        self.assertEqual(homography.shape, (3, 3))

    def test_rectified_edge_spacing_is_uniform_in_rectified_space(self) -> None:
        _, homography = rectified_size_and_homography(self.contour, self.image_size)
        edges = build_boundaries(self.contour, self.image_size)
        curve = _ReparameterizedEdge(edges.top, homography)
        points = curve.eval_u(np.linspace(0.0, 1.0, 129))
        rectified = np.array([homography @ np.array([*point, 1.0]) for point in points])
        rectified = rectified[:, :2] / rectified[:, 2:3]
        step = np.linalg.norm(np.diff(rectified, axis=0), axis=1)
        self.assertLess(float(np.std(step) / np.mean(step)), 1e-3)

    def test_c3_keeps_the_c0_output_size(self) -> None:
        self.assertEqual(
            (self.maps["c3"].output_size.width, self.maps["c3"].output_size.height),
            (self.maps["c0"].output_size.width, self.maps["c0"].output_size.height),
        )

    def test_every_map_exposes_the_same_interface(self) -> None:
        for name, page in self.maps.items():
            self.assertIsInstance(page, DewarpMap, name)
            self.assertEqual(page.coarse_mesh().shape, (112, 80, 2), name)
            uv, residual = page.invert(self.mesh.reshape(-1, 2)[:16])
            self.assertEqual(uv.shape, (16, 2), name)
            self.assertTrue(np.all(np.isfinite(uv)), name)
            self.assertTrue(np.all(np.isfinite(residual)), name)

    def test_candidate_classes_are_the_factory_output(self) -> None:
        self.assertIsInstance(self.maps["c1"], RectifiedCoonsMap)
        self.assertIsInstance(self.maps["c2"], PerspectiveArcMap)
        self.assertIsInstance(self.maps["c3"], ProjectiveRulingMap)


class JitterGeneralisationTests(unittest.TestCase):
    def test_nine_point_jitter_matches_the_frozen_model(self) -> None:
        contour = {
            "top": [[0.10 + 0.8 * t / 8.0, 0.15] for t in range(9)],
            "bottom": [[0.10 + 0.8 * t / 8.0, 0.85] for t in range(9)],
            "left": [[0.10, 0.15 + 0.7 * t / 8.0] for t in range(9)],
            "right": [[0.90, 0.15 + 0.7 * t / 8.0] for t in range(9)],
        }
        frozen = ed.jitter_contour(contour, (800, 1000), "unit_sample")
        edges = an.jitter_edges(
            {name: np.asarray(values) for name, values in contour.items()},
            (800, 1000),
            "unit_sample",
        )
        for name in an.EDGE_NAMES:
            self.assertTrue(
                np.allclose(edges[name], getattr(frozen, name), atol=0.0, rtol=0.0), name
            )

    def test_other_point_counts_keep_the_model(self) -> None:
        count = 5
        fraction = np.linspace(0.0, 1.0, count)
        edges = {
            "top": np.stack([0.1 + 0.8 * fraction, np.full(count, 0.15)], axis=1),
            "bottom": np.stack([0.1 + 0.8 * fraction, np.full(count, 0.85)], axis=1),
            "left": np.stack([np.full(count, 0.1), 0.15 + 0.7 * fraction], axis=1),
            "right": np.stack([np.full(count, 0.9), 0.15 + 0.7 * fraction], axis=1),
        }
        jittered = an.jitter_edges(edges, (800, 1000), "unit_sample_5")
        for name in an.EDGE_NAMES:
            self.assertEqual(jittered[name].shape, (count, 2))
            self.assertTrue(np.all(np.isfinite(jittered[name])))
        # The shared corners stay one physical point each.
        self.assertTrue(np.array_equal(jittered["left"][0], jittered["top"][0]))
        self.assertTrue(np.array_equal(jittered["right"][-1], jittered["bottom"][-1]))


class BoundaryMismatchTests(unittest.TestCase):
    def test_distance_to_a_square(self) -> None:
        square = np.array([[0.0, 0.0], [10.0, 0.0], [10.0, 10.0], [0.0, 10.0]])
        points = np.array([[5.0, 0.0], [5.0, -3.0], [10.0, 5.0], [0.0, 0.0]])
        distance, nearest, tangent = an.point_to_polyline(points, square)
        self.assertTrue(np.allclose(distance, [0.0, 3.0, 0.0, 0.0], atol=1e-9))
        self.assertEqual(tangent.shape, (4, 2))

    def test_rectangular_page_has_no_boundary_mismatch(self) -> None:
        width, height = 400, 500
        contour = {
            "top": np.stack([np.linspace(0.1, 0.9, 9), np.full(9, 0.1)], axis=1),
            "bottom": np.stack([np.linspace(0.1, 0.9, 9), np.full(9, 0.9)], axis=1),
            "left": np.stack([np.full(9, 0.1), np.linspace(0.1, 0.9, 9)], axis=1),
            "right": np.stack([np.full(9, 0.9), np.linspace(0.1, 0.9, 9)], axis=1),
        }
        page = DewarpMap(Contour(**contour), (width, height))
        xs = np.linspace(0.1 * width, 0.9 * width, 65)
        ys = np.linspace(0.1 * height, 0.9 * height, 65)
        gx, gy = np.meshgrid(xs, ys, indexing="xy")
        mesh = np.stack([gx, gy], axis=-1)
        result = an.boundary_mismatch(page, {"flat_size": [680, 940]}, mesh)
        self.assertLess(result["max_abs_px"], 1e-6)
        self.assertLess(result["mean_abs_px"], 1e-6)


class DecisionRuleTests(unittest.TestCase):
    def _table(self, candidate_rms: float, candidate_hcv: float, heavy_hcv: float) -> dict:
        row = lambda rms, hcv, straight: {  # noqa: E731
            "rms": rms,
            "hcv": hcv,
            "straight": straight,
        }
        table = {}
        for tier in ("mild", "moderate", "heavy", "overall"):
            table[tier] = {}
            for mode in ("clean", "jittered"):
                table[tier][mode] = {
                    "homography": row(10.0, 0.10, 2.0),
                    "c0": row(15.0, 0.15, 0.5),
                    "c1": row(
                        candidate_rms if tier == "heavy" else 5.0,
                        heavy_hcv if tier == "heavy" else candidate_hcv,
                        0.55,
                    ),
                }
        return table

    def test_candidate_that_misses_heavy_hcv_fails(self) -> None:
        from evaluate_candidates import check_decision_rule

        table = self._table(candidate_rms=5.0, candidate_hcv=0.05, heavy_hcv=0.12)
        result = check_decision_rule(table, ("c1",))["c1"]
        self.assertFalse(result["all_pass"])
        self.assertTrue(any("heavy/clean/hcv" in name for name in result["failing"]))

    def test_candidate_that_passes_every_condition_is_adopted(self) -> None:
        from evaluate_candidates import check_decision_rule

        table = self._table(candidate_rms=5.0, candidate_hcv=0.05, heavy_hcv=0.05)
        result = check_decision_rule(table, ("c1",))["c1"]
        self.assertTrue(result["all_pass"], result["failing"])

    def test_straightness_tolerance_is_point_one_pixel(self) -> None:
        from evaluate_candidates import check_decision_rule

        table = self._table(candidate_rms=5.0, candidate_hcv=0.05, heavy_hcv=0.05)
        for tier in ("mild", "moderate", "heavy", "overall"):
            for mode in ("clean", "jittered"):
                table[tier][mode]["c1"]["straight"] = 0.5 + 0.11
        result = check_decision_rule(table, ("c1",))["c1"]
        self.assertFalse(result["all_pass"])
        self.assertTrue(any("straight" in name for name in result["failing"]))


if __name__ == "__main__":
    unittest.main()
