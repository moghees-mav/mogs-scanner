"""Generate the seeded synthetic curved-page dataset and verify its content hash."""

from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

import cv2
import numpy as np

from config import TIER_ORDER, load_config, sample_specs
from hashing import (
    dataset_sha256,
    platform_dataset_sha256,
    sample_platform_sha256,
    sample_sha256,
)
from render import generate_scene

TOOL_ROOT = Path(__file__).resolve().parent
DEFAULT_CONFIG = TOOL_ROOT / "configs" / "dataset.json"
DEFAULT_EXPECTED = TOOL_ROOT / "expected_hash.json"
DEFAULT_PLATFORM_EXPECTED = TOOL_ROOT / "expected_platform.json"


def _write_json(path: Path, payload) -> None:
    path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def generate_dataset(
    config_path: Path,
    out_dir: Path,
    limit: int | None = None,
    tiers: tuple[str, ...] | None = None,
    per_tier: int | None = None,
    keep_clean: bool = False,
    verbose: bool = True,
) -> dict:
    config = load_config(config_path)
    specs = sample_specs(config)
    if tiers:
        unknown = sorted(set(tiers) - set(TIER_ORDER))
        if unknown:
            raise ValueError(f"unknown tiers: {unknown}")
        specs = [s for s in specs if s.tier in tiers]
    if per_tier is not None:
        if per_tier < 1:
            raise ValueError("per_tier must be >= 1")
        seen = {name: 0 for name in TIER_ORDER}
        selected = []
        for spec in specs:
            if seen[spec.tier] < int(per_tier):
                selected.append(spec)
                seen[spec.tier] += 1
        specs = selected
    if limit is not None:
        specs = specs[: int(limit)]
    if not specs:
        raise ValueError("no samples selected")

    out_dir = Path(out_dir)
    (out_dir / "images").mkdir(parents=True, exist_ok=True)
    (out_dir / "gt").mkdir(parents=True, exist_ok=True)
    (out_dir / "mesh").mkdir(parents=True, exist_ok=True)
    if keep_clean:
        (out_dir / "clean").mkdir(parents=True, exist_ok=True)

    started = time.perf_counter()
    sample_entries: list[dict] = []
    hash_pairs: list[tuple[str, str]] = []
    platform_pairs: list[tuple[str, str]] = []
    for position, spec in enumerate(specs, start=1):
        scene = generate_scene(spec, config)
        sample_id = spec.sample_id
        image_rel = f"images/{sample_id}.png"
        gt_rel = f"gt/{sample_id}.json"
        mesh_rel = f"mesh/{sample_id}.npz"
        bgr = cv2.cvtColor(scene.image, cv2.COLOR_RGB2BGR)
        if not cv2.imwrite(str(out_dir / image_rel), bgr):
            raise RuntimeError(f"failed to write {out_dir / image_rel}")
        _write_json(out_dir / gt_rel, scene.gt)
        np.savez_compressed(
            out_dir / mesh_rel,
            flat_to_image=scene.mesh,
            flat_size=np.array([config.flat_width, config.flat_height], dtype=np.int32),
            image_size=np.array([config.image_width, config.image_height], dtype=np.int32),
        )
        if keep_clean:
            cv2.imwrite(
                str(out_dir / f"clean/{sample_id}.png"),
                cv2.cvtColor(scene.clean_warped, cv2.COLOR_RGB2BGR),
            )
        digest = sample_sha256(scene.image, scene.gt, scene.mesh)
        platform_digest = sample_platform_sha256(scene.gt, scene.mesh)
        hash_pairs.append((sample_id, digest))
        platform_pairs.append((sample_id, platform_digest))
        sample_entries.append(
            {
                "id": sample_id,
                "tier": spec.tier,
                "seed": spec.seed,
                "image": image_rel,
                "gt": gt_rel,
                "mesh": mesh_rel,
                "sha256": digest,
                "platform_sha256": platform_digest,
            }
        )
        if verbose and (position % 10 == 0 or position == len(specs)):
            elapsed = time.perf_counter() - started
            print(f"[{position:3d}/{len(specs)}] {sample_id}  ({elapsed:6.1f}s)", flush=True)

    config_hash = config.sha256()
    aggregate = dataset_sha256(config_hash, hash_pairs)
    platform_aggregate = platform_dataset_sha256(config_hash, platform_pairs)
    manifest = {
        "schema": 1,
        "config_sha256": config_hash,
        "master_seed": config.master_seed,
        "image_size": [config.image_width, config.image_height],
        "flat_size": [config.flat_width, config.flat_height],
        "mesh_grid": config.mesh_grid,
        "sample_count": len(sample_entries),
        "dataset_sha256": aggregate,
        "platform_dataset_sha256": platform_aggregate,
        "samples": sample_entries,
    }
    _write_json(out_dir / "manifest.json", manifest)
    elapsed = time.perf_counter() - started
    if verbose:
        print(f"dataset: {len(sample_entries)} samples in {elapsed:.1f}s")
        print(f"config  sha256: {config_hash}")
        print(f"dataset sha256: {aggregate}")
        print(f"platform dataset sha256: {platform_aggregate}")
    return manifest


def _check_expected(manifest: dict, expected_path: Path) -> bool:
    if not expected_path.exists():
        print(f"error: expected hash file missing: {expected_path}", file=sys.stderr)
        return False
    expected = json.loads(expected_path.read_text(encoding="utf-8"))
    ok = True
    for field in ("config_sha256", "dataset_sha256", "sample_count"):
        want = expected.get(field)
        got = manifest.get(field)
        if want != got:
            print(f"error: {field} mismatch: expected {want!r}, got {got!r}", file=sys.stderr)
            ok = False
    if ok:
        print("hash check: OK (dataset matches tools/synthgen/expected_hash.json)")
    return ok


def _check_platform_expected(manifest: dict, expected_path: Path) -> bool:
    if not expected_path.exists():
        print(f"error: expected platform hash file missing: {expected_path}", file=sys.stderr)
        return False
    expected = json.loads(expected_path.read_text(encoding="utf-8"))
    ok = True
    for field in ("config_sha256", "platform_dataset_sha256", "sample_count"):
        want = expected.get(field)
        got = manifest.get(field)
        if want != got:
            print(
                f"error: {field} mismatch: expected {want!r}, got {got!r}",
                file=sys.stderr,
            )
            ok = False
    if ok:
        print(
            "platform hash check: OK "
            "(contour + mesh match tools/synthgen/expected_platform.json)"
        )
    return ok


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG)
    parser.add_argument("--out", type=Path, default=TOOL_ROOT / "out" / "dataset")
    parser.add_argument("--limit", type=int, default=None,
                        help="render only the first N samples (debug; cannot write a hash pin)")
    parser.add_argument("--tiers", nargs="+", choices=TIER_ORDER, default=None,
                        help="restrict to tiers (debug; cannot write a hash pin)")
    parser.add_argument("--per-tier", type=int, default=None,
                        help="render the first N samples of each tier (debug; cannot write a pin)")
    parser.add_argument("--keep-clean", action="store_true",
                        help="also write clean warped pages (debug only)")
    parser.add_argument("--check-hash", action="store_true",
                        help="fail unless the dataset matches expected_hash.json "
                             "(exact pixels; developer machine only, platform-specific)")
    parser.add_argument("--write-hash", action="store_true",
                        help="update expected_hash.json from this run (review the diff first)")
    parser.add_argument("--check-platform-hash", action="store_true",
                        help="fail unless the platform-independent contour/mesh hash matches "
                             "expected_platform.json (the check CI runs)")
    parser.add_argument("--write-platform-hash", action="store_true",
                        help="update expected_platform.json from this run (review the diff first)")
    parser.add_argument("--expected", type=Path, default=DEFAULT_EXPECTED)
    parser.add_argument("--expected-platform", type=Path, default=DEFAULT_PLATFORM_EXPECTED)
    args = parser.parse_args(argv)

    subset = args.limit is not None or args.tiers is not None or args.per_tier is not None
    if (args.write_hash or args.write_platform_hash) and subset:
        print("error: writing a hash pin requires the full dataset", file=sys.stderr)
        return 2

    manifest = generate_dataset(
        args.config,
        args.out,
        limit=args.limit,
        tiers=tuple(args.tiers) if args.tiers else None,
        per_tier=args.per_tier,
        keep_clean=args.keep_clean,
    )

    if args.write_hash:
        _write_json(
            args.expected,
            {
                "schema": 1,
                "config_sha256": manifest["config_sha256"],
                "dataset_sha256": manifest["dataset_sha256"],
                "sample_count": manifest["sample_count"],
            },
        )
        print(f"wrote {args.expected}")

    if args.write_platform_hash:
        _write_json(
            args.expected_platform,
            {
                "schema": 1,
                "config_sha256": manifest["config_sha256"],
                "platform_dataset_sha256": manifest["platform_dataset_sha256"],
                "sample_count": manifest["sample_count"],
            },
        )
        print(f"wrote {args.expected_platform}")

    if args.check_hash and not _check_expected(manifest, args.expected):
        return 1
    if args.check_platform_hash and not _check_platform_expected(
        manifest, args.expected_platform
    ):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
