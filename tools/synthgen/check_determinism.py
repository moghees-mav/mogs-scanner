"""Prove the generator is deterministic on the machine that runs the check.

CI cannot compare exact pixels against a pin produced on another OS, so it proves determinism the
other way round: render a small fixed subset twice in the same job and require identical hashes
and identical PNG bytes. That catches unseeded randomness or run-to-run drift on the runner, while
``expected_platform.json`` covers the cross-platform ground truth.

Usage:
    python tools/synthgen/check_determinism.py --per-tier 4
"""

from __future__ import annotations

import argparse
import sys
import tempfile
from pathlib import Path

from config import TIER_ORDER, load_config
from generate import DEFAULT_CONFIG, generate_dataset


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG)
    parser.add_argument("--per-tier", type=int, default=4,
                        help="samples per tier to render twice (default: 4, i.e. 12 samples)")
    args = parser.parse_args(argv)

    config = load_config(args.config)
    expected = sum(min(args.per_tier, config.counts[name]) for name in TIER_ORDER)

    with tempfile.TemporaryDirectory(prefix="mogs-synthgen-determinism-") as tmp:
        root = Path(tmp)
        first = generate_dataset(
            args.config, root / "first", per_tier=args.per_tier, verbose=False
        )
        second = generate_dataset(
            args.config, root / "second", per_tier=args.per_tier, verbose=False
        )

        failures: list[str] = []
        if first["sample_count"] != expected:
            failures.append(
                f"sample_count: expected {expected}, got {first['sample_count']}"
            )
        if first["dataset_sha256"] != second["dataset_sha256"]:
            failures.append(
                "dataset_sha256 differs between two runs on this machine: "
                f"{first['dataset_sha256']} != {second['dataset_sha256']}"
            )
        if first["platform_dataset_sha256"] != second["platform_dataset_sha256"]:
            failures.append(
                "platform_dataset_sha256 differs between two runs on this machine: "
                f"{first['platform_dataset_sha256']} != {second['platform_dataset_sha256']}"
            )
        for left, right in zip(first["samples"], second["samples"]):
            if left["sha256"] != right["sha256"]:
                failures.append(f"{left['id']}: per-sample hash differs between runs")
            if (root / "first" / left["image"]).read_bytes() != (
                root / "second" / right["image"]
            ).read_bytes():
                failures.append(f"{left['id']}: PNG bytes differ between runs")

    if failures:
        for failure in failures:
            print(f"error: {failure}", file=sys.stderr)
        return 1

    print(
        f"determinism check: OK ({expected} samples rendered twice, "
        "identical hashes and PNG bytes)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
