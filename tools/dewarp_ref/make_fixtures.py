"""Generate the five androidTest parity fixtures from the T-03 dataset.

The fixtures are small, committed test assets (never ``testdata/``): a 320x400 downscaled sample,
the contour the native test should use, the reference output PNG, and a reference map sample.
The Python reference is the oracle; regenerate only after a reviewed math change.

Usage:
    python tools/dewarp_ref/make_fixtures.py --data tools/synthgen/out/dataset \
        --out core/imaging/src/androidTest/assets/dewarp
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import cv2
import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

from evaluate_dewarp import jitter_contour  # noqa: E402
from reference_dewarp import ASPECT_AUTO, Contour, DewarpMap  # noqa: E402

FIXTURE_WIDTH = 320
FIXTURE_HEIGHT = 400
MAP_COLUMNS = 33
MAP_ROWS = 45

# One sample per tier plus two jittered samples, as required by T-04.
FIXTURES = (
    ("mild_clean", "0000_mild", False),
    ("moderate_clean", "0066_moderate", False),
    ("heavy_clean", "0133_heavy", False),
    ("moderate_jitter", "0067_moderate", True),
    ("heavy_jitter", "0134_heavy", True),
)


def _points(array: np.ndarray) -> list[list[float]]:
    return [[round(float(x), 8), round(float(y), 8)] for x, y in array]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset"
    )
    parser.add_argument(
        "--out", type=Path, default=TOOL_ROOT.parents[1] / "core/imaging/src/androidTest/assets/dewarp"
    )
    args = parser.parse_args(argv)

    args.out.mkdir(parents=True, exist_ok=True)
    manifest = []
    for name, sample_id, use_jitter in FIXTURES:
        gt_path = args.data / "gt" / f"{sample_id}.json"
        image_path = args.data / "images" / f"{sample_id}.png"
        if not gt_path.exists() or not image_path.exists():
            print(f"error: missing {gt_path} or {image_path}", file=sys.stderr)
            return 2

        gt = json.loads(gt_path.read_text(encoding="utf-8"))
        original = cv2.imread(str(image_path), cv2.IMREAD_COLOR)
        if original is None:
            print(f"error: cannot read {image_path}", file=sys.stderr)
            return 2
        source = cv2.resize(
            original, (FIXTURE_WIDTH, FIXTURE_HEIGHT), interpolation=cv2.INTER_AREA
        )
        cv2.imwrite(str(args.out / f"{name}.png"), source)

        if use_jitter:
            contour = jitter_contour(gt["contour"], tuple(gt["image_size"]), gt["id"])
        else:
            contour = Contour(**gt["contour"])

        page = DewarpMap(contour, (FIXTURE_WIDTH, FIXTURE_HEIGHT), ASPECT_AUTO)
        expected = page.render(source, strip_rows=256, interpolation=cv2.INTER_LINEAR)
        cv2.imwrite(str(args.out / f"{name}_expected.png"), expected)

        u = np.linspace(0.0, 1.0, MAP_COLUMNS)
        v = np.linspace(0.0, 1.0, MAP_ROWS)
        uu, vv = np.meshgrid(u, v, indexing="xy")
        map_pixels = page.eval(uu, vv)
        pieces = np.stack(
            [np.round(map_pixels[..., 0], 6), np.round(map_pixels[..., 1], 6)], axis=-1
        )

        payload = {
            "schema": 1,
            "id": sample_id,
            "tier": gt["tier"],
            "jittered": use_jitter,
            "imageSize": [FIXTURE_WIDTH, FIXTURE_HEIGHT],
            "outputSize": [page.output_size.width, page.output_size.height],
            "mapColumns": MAP_COLUMNS,
            "mapRows": MAP_ROWS,
            "contour": {
                "top": _points(contour.top),
                "bottom": _points(contour.bottom),
                "left": None if contour.left is None else _points(contour.left),
                "right": None if contour.right is None else _points(contour.right),
            },
            "mapPixels": pieces.reshape(-1, 2).tolist(),
        }
        (args.out / f"{name}.json").write_text(json.dumps(payload, indent=1), encoding="utf-8")
        manifest.append(
            {
                "name": name,
                "id": sample_id,
                "jittered": use_jitter,
                "output": list(payload["outputSize"]),
                "input_bytes": (args.out / f"{name}.png").stat().st_size,
                "expected_bytes": (args.out / f"{name}_expected.png").stat().st_size,
            }
        )
        print(f"{name}: {sample_id} jittered={use_jitter} output={payload['outputSize']}")

    (args.out / "manifest.json").write_text(
        json.dumps({"schema": 1, "fixtures": manifest}, indent=1), encoding="utf-8"
    )
    total = sum(item["input_bytes"] + item["expected_bytes"] for item in manifest)
    print(f"wrote {len(manifest)} fixtures to {args.out} ({total / 1024.0:.0f} KiB of PNG)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
