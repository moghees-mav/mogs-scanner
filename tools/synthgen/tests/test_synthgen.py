"""Unit tests for the synthetic generator, its ground truth, and the metric harness.

Run with:
    python -m unittest discover -s tools/synthgen/tests -v
"""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np

TOOL_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOL_ROOT))

from config import WarpParams, load_config, sample_specs  # noqa: E402
from generate import generate_dataset  # noqa: E402
from harness import evaluate_sample  # noqa: E402
from hashing import platform_dataset_sha256, sample_platform_sha256  # noqa: E402
from metrics import (  # noqa: E402
    contour_polygon,
    corner_quad,
    invert_mesh_map,
    mask_iou,
    straightness_rms_px,
)
from render import generate_scene  # noqa: E402
from warp import WarpModel  # noqa: E402

MAIN_CONFIG = TOOL_ROOT / "configs" / "dataset.json"


def _small_config(tmp: Path, master_seed: int = 42) -> Path:
    raw = json.loads(MAIN_CONFIG.read_text(encoding="utf-8"))
    raw["master_seed"] = master_seed
    raw["image_width"] = 360
    raw["image_height"] = 440
    raw["flat_width"] = 300
    raw["flat_height"] = 410
    raw["mesh_grid"] = 33
    raw["counts"] = {"mild": 1, "moderate": 1, "heavy": 1}
    path = tmp / "config.json"
    path.write_text(json.dumps(raw), encoding="utf-8")
    return path


class DeterminismTest(unittest.TestCase):
    def test_same_seed_is_byte_identical(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            config = _small_config(tmp)
            a = generate_dataset(config, tmp / "a", verbose=False)
            b = generate_dataset(config, tmp / "b", verbose=False)
            self.assertEqual(a["dataset_sha256"], b["dataset_sha256"])
            self.assertEqual(a["sample_count"], 3)
            for left, right in zip(a["samples"], b["samples"]):
                self.assertEqual(
                    (tmp / "a" / left["image"]).read_bytes(),
                    (tmp / "b" / right["image"]).read_bytes(),
                )
                self.assertEqual(left["sha256"], right["sha256"])

    def test_different_seed_changes_hash(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            a = generate_dataset(_small_config(tmp, 42), tmp / "a", verbose=False)
            b = generate_dataset(_small_config(tmp, 43), tmp / "b", verbose=False)
            self.assertNotEqual(a["dataset_sha256"], b["dataset_sha256"])


class GroundTruthTest(unittest.TestCase):
    def test_mesh_reproduces_clean_warp_within_tolerance(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            config = load_config(_small_config(Path(tmp)))
            spec = sample_specs(config)[0]
            scene = generate_scene(spec, config)
            h, w = config.image_height, config.image_width
            map_x, map_y, valid = invert_mesh_map(
                scene.mesh, (config.flat_width, config.flat_height), (w, h)
            )
            warped = cv2.remap(
                scene.flat,
                map_x,
                map_y,
                interpolation=cv2.INTER_LINEAR,
                borderMode=cv2.BORDER_CONSTANT,
                borderValue=(255, 255, 255),
            )
            mask = cv2.erode(
                (valid & scene.page_mask.astype(bool)).astype(np.uint8),
                np.ones((5, 5), np.uint8),
            ) > 0
            self.assertGreater(int(mask.sum()), 2000)
            diff = np.abs(warped.astype(np.int16) - scene.clean_warped.astype(np.int16))[mask]
            self.assertLess(float(diff.mean()), 2.0)
            self.assertLess(float(np.percentile(diff, 99)), 10.0)

    def test_contour_is_normalised_with_enough_points(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            config = load_config(_small_config(Path(tmp)))
            spec = sample_specs(config)[0]
            scene = generate_scene(spec, config)
            self.assertGreaterEqual(len(scene.contour["top"]), 5)
            self.assertGreaterEqual(len(scene.contour["bottom"]), 5)
            for edge in ("top", "bottom", "left", "right"):
                pts = np.asarray(scene.contour[edge], dtype=np.float64)
                self.assertTrue(np.all(pts >= 0.0) and np.all(pts <= 1.0), edge)
            self.assertEqual(scene.mesh.shape, (config.mesh_grid, config.mesh_grid, 2))
            self.assertTrue(np.all(np.isfinite(scene.mesh)))


class MetricsSanityTest(unittest.TestCase):
    def test_perfectly_flat_page_scores_zero(self) -> None:
        config = load_config(MAIN_CONFIG)
        model = WarpModel(
            WarpParams.flat(),
            config.flat_width,
            config.flat_height,
            config.image_width,
            config.image_height,
        )
        mesh = model.mesh(config.mesh_grid)
        contour = model.contour(points=9)
        corners = {
            "top_left": contour["top"][0],
            "top_right": contour["top"][-1],
            "bottom_right": contour["bottom"][-1],
            "bottom_left": contour["bottom"][0],
        }
        gt = {
            "id": "flat",
            "tier": "mild",
            "seed": 1,
            "image_size": [config.image_width, config.image_height],
            "flat_size": [config.flat_width, config.flat_height],
            "contour": contour,
            "corners": corners,
            "text_lines": [
                {"x0": 80, "x1": 600, "y": 250, "text": "a"},
                {"x0": 80, "x1": 600, "y": 450, "text": "b"},
                {"x0": 80, "x1": 600, "y": 650, "text": "c"},
            ],
            "text_region": [70, 200, 620, 700],
            "gt_text": "a b c",
        }
        image = np.zeros((config.image_height, config.image_width, 3), dtype=np.uint8)
        result = evaluate_sample(gt, mesh, image, tesseract=None, ocr_enabled=False)
        self.assertLess(result["straightness_rms_px"], 0.1)
        self.assertLess(result["control_point_rms_px"], 0.1)
        gt_poly = contour_polygon(contour, (config.image_width, config.image_height))
        quad = corner_quad(corners, (config.image_width, config.image_height))
        self.assertGreater(mask_iou(gt_poly, quad, (config.image_width, config.image_height)), 0.995)

    def test_straightness_rejects_a_bow(self) -> None:
        x = np.linspace(0.0, 100.0, 21)
        straight = np.stack([x, np.full_like(x, 10.0)], axis=1)
        self.assertLess(straightness_rms_px(straight), 1e-9)
        bowed = np.stack([x, 10.0 + 0.01 * (x - 50.0) ** 2], axis=1)
        self.assertGreater(straightness_rms_px(bowed), 1.0)


class PlatformHashTest(unittest.TestCase):
    """The CI pin must survive float noise and endian/float-width changes, not real edits."""

    @staticmethod
    def _gt(contour: dict) -> dict:
        return {"id": "0000_mild", "tier": "mild", "seed": 123, "contour": contour}

    def test_ignores_noise_below_rounding_precision(self) -> None:
        contour = {
            edge: [[0.1, 0.2], [0.3456784, 0.9]] for edge in ("top", "bottom", "left", "right")
        }
        mesh = np.array(
            [[[0.1234564, 10.0000004], [2.5, 3.0]]], dtype=np.float32
        )
        base = sample_platform_sha256(self._gt(contour), mesh)

        noisy_contour = {
            edge: [[x + 1e-9, y - 1e-9] for x, y in points]
            for edge, points in contour.items()
        }
        noisy_mesh = mesh.astype(np.float64) + 1e-9
        self.assertEqual(base, sample_platform_sha256(self._gt(noisy_contour), noisy_mesh))

    def test_detects_a_real_ground_truth_change(self) -> None:
        contour = {edge: [[0.1, 0.2]] for edge in ("top", "bottom", "left", "right")}
        mesh = np.array([[[1.0, 2.0], [3.0, 4.0]]], dtype=np.float32)
        base = sample_platform_sha256(self._gt(contour), mesh)
        moved = {**contour, "top": [[0.1, 0.2001]]}
        self.assertNotEqual(base, sample_platform_sha256(self._gt(moved), mesh))
        self.assertNotEqual(base, sample_platform_sha256(self._gt(contour), mesh + 0.001))

    def test_negative_zero_and_dtype_do_not_change_the_hash(self) -> None:
        contour = {edge: [[0.0, 1.0]] for edge in ("top", "bottom", "left", "right")}
        with_negative_zero = np.array([[[0.0, -0.0], [1.0, 2.0]]], dtype=np.float32)
        with_positive_zero = np.array([[[0.0, 0.0], [1.0, 2.0]]], dtype=np.float64)
        self.assertEqual(
            sample_platform_sha256(self._gt(contour), with_negative_zero),
            sample_platform_sha256(self._gt(contour), with_positive_zero),
        )

    def test_aggregate_is_sensitive_to_a_sample_digest(self) -> None:
        first = platform_dataset_sha256("cfg", [("0000_mild", "a")])
        second = platform_dataset_sha256("cfg", [("0000_mild", "b")])
        self.assertNotEqual(first, second)


if __name__ == "__main__":
    unittest.main()
