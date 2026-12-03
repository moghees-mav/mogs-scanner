"""Addendum 1 of T-04c: more control points, and the GT-border check (ADR 006 section 6).

Part 1 (section 6.3): are the stored GT contour points and the 65-point GT mesh border exactly on
the analytic border rebuilt from the sample's own stored warp parameters? Reported per tier, in
image px. The generator is not modified.

Part 2 (section 6.2): re-run C0 with 5, 9, 13 and 17 points per edge, taken from that analytic
border, clean and jittered, and report straightness, fidelity (with and without the ring), aspect,
hcv and the boundary mismatch per tier.

Usage (shard across processes; multiprocessing pipes are blocked in this sandbox):
    python tools/dewarp_ref/evaluate_point_counts.py --data ... --shard 0 7 --json out/pc_0.json
    python tools/dewarp_ref/evaluate_point_counts.py --merge out/pc_*.json --json out/point_counts.json
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import analysis as an  # noqa: E402
import evaluate_dewarp as ed  # noqa: E402
from reference_dewarp import DewarpError, DewarpMap  # noqa: E402

POINT_COUNTS = (5, 9, 13, 17)
ROW_FIELDS = (
    "rms",
    "asp",
    "hcv",
    "rms_ring",
    "rms_interior",
    "ring_share",
    "hcv_int",
    "straight",
    "boundary_max",
    "boundary_mean",
    "boundary_signed_mean",
    "boundary_outward_max",
    "invert_residual",
)


def border_check(gt: dict, mesh: np.ndarray) -> dict:
    """Distance of the stored artifacts from the analytic border (ADR 006 section 6.3)."""
    stored = {
        name: np.asarray(gt["contour"][name], dtype=np.float64) * np.array(gt["image_size"])
        for name in an.EDGE_NAMES
    }
    analytic9 = an.analytic_border(gt, 9)
    analytic65 = an.analytic_border(gt, 65)
    mesh_border = {
        "top": mesh[0, :, :],
        "bottom": mesh[-1, :, :],
        "left": mesh[:, 0, :],
        "right": mesh[:, -1, :],
    }
    stored_distance = np.concatenate(
        [np.linalg.norm(stored[name] - analytic9[name], axis=1) for name in an.EDGE_NAMES]
    )
    mesh_distance = np.concatenate(
        [np.linalg.norm(mesh_border[name] - analytic65[name], axis=1) for name in an.EDGE_NAMES]
    )
    return {
        "id": gt["id"],
        "tier": gt["tier"],
        "stored_max_px": float(np.max(stored_distance)),
        "stored_mean_px": float(np.mean(stored_distance)),
        "mesh_max_px": float(np.max(mesh_distance)),
        "mesh_mean_px": float(np.mean(mesh_distance)),
    }


def check_identical(gt: dict, image_size) -> dict:
    """For 9 points the analytic border must reproduce the stored contour, clean and jittered."""
    stored = {
        name: np.asarray(gt["contour"][name], dtype=np.float64) for name in an.EDGE_NAMES
    }
    analytic = {
        name: values / np.array(image_size)
        for name, values in an.analytic_border(gt, 9).items()
    }
    scale = np.array(image_size, dtype=np.float64)
    clean_delta = max(
        float(np.max(np.abs(analytic[name] - stored[name]) * scale)) for name in an.EDGE_NAMES
    )
    jitter_stored = an.jitter_edges(stored, image_size, gt["id"])
    jitter_analytic = an.jitter_edges(analytic, image_size, gt["id"])
    jitter_delta = max(
        float(np.max(np.abs(jitter_analytic[name] - jitter_stored[name]) * scale))
        for name in an.EDGE_NAMES
    )
    return {
        "id": gt["id"],
        "clean_max_delta_px": clean_delta,
        "jitter_max_delta_px": jitter_delta,
    }


def evaluate_sample(dataset: Path, sample_id: str) -> tuple[list[dict], dict, dict]:
    gt, mesh = an.load_sample(dataset, sample_id)
    image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))
    tier = gt["tier"]
    check = border_check(gt, mesh)
    identity = check_identical(gt, image_size)

    rows = []
    for count in POINT_COUNTS:
        edges = {
            name: values / np.array(image_size)
            for name, values in an.analytic_border(gt, count).items()
        }
        jittered = an.jitter_edges(edges, image_size, gt["id"])
        for mode, edge_set in (("clean", edges), ("jittered", jittered)):
            row = {
                "id": gt["id"],
                "tier": tier,
                "mode": mode,
                "points": int(count),
                "error": None,
            }
            try:
                page = DewarpMap(an.contour_from_edges(edge_set), image_size)
                split, detail = an.fidelity_of(page, gt, mesh)
                straight, _ = ed.dewarp_straightness(page, gt, mesh)
                boundary = an.boundary_mismatch(page, gt, mesh)
            except DewarpError as exc:
                # A folded Coons patch at a low point count is a result, not a crash: record it
                # and keep the other counts for this sample.
                row["error"] = str(exc)
                rows.append(row)
                continue
            row.update(
                {
                    "rms": split.stats.rms_px,
                    "asp": split.stats.aspect_ratio,
                    "hcv": split.stats.horizontal_scale_cv,
                    "rms_ring": split.rms_ring,
                    "rms_interior": split.rms_interior,
                    "ring_share": split.ring_share,
                    "hcv_int": split.horizontal_scale_cv_interior,
                    "straight": float(straight),
                    "boundary_max": boundary["max_abs_px"],
                    "boundary_mean": boundary["mean_abs_px"],
                    "boundary_signed_mean": boundary["signed_mean_px"],
                    "boundary_outward_max": boundary["signed_max_outward_px"],
                    "invert_residual": detail["max_invert_residual_px"],
                }
            )
            rows.append(row)
    return rows, check, identity


def _worker(task: tuple[Path, str]) -> tuple:
    dataset, sample_id = task
    try:
        return ("ok", evaluate_sample(dataset, sample_id))
    except (DewarpError, ValueError, RuntimeError) as exc:  # pragma: no cover - defensive
        return ("error", sample_id, f"{type(exc).__name__}: {exc}")


def summarise(rows: list[dict]) -> dict:
    table: dict[str, dict[str, dict[str, dict]]] = {}
    for tier in an.TIER_ORDER + ("overall",):
        for mode in ("clean", "jittered"):
            for count in POINT_COUNTS:
                subset = [
                    r
                    for r in rows
                    if r["mode"] == mode
                    and r["points"] == count
                    and (tier == "overall" or r["tier"] == tier)
                ]
                if not subset:
                    continue
                ok = [r for r in subset if r.get("rms") is not None]
                entry = {"n": len(ok), "failed": len(subset) - len(ok)}
                for field in ROW_FIELDS:
                    values = [r[field] for r in ok if r.get(field) is not None]
                    if values:
                        entry[field] = float(np.mean(values))
                table.setdefault(tier, {}).setdefault(mode, {})[str(count)] = entry
    return table


def print_tables(table: dict, rows: list[dict]) -> None:
    for mode in ("clean", "jittered"):
        print()
        print(f"=== C0 with N points per edge, {mode} contour ===")
        header = (
            f"{'tier':<9} {'N':>3} {'straight':>9} {'rms':>8} {'rms_ring':>9} "
            f"{'rms_int':>8} {'asp':>7} {'hcv':>7} {'bnd_max':>8} {'bnd_mean':>9}"
        )
        print(header)
        print("-" * len(header))
        for tier in an.TIER_ORDER + ("overall",):
            if tier not in table or mode not in table[tier]:
                continue
            for count in POINT_COUNTS:
                entry = table[tier][mode].get(str(count))
                if entry is None or 'rms' not in entry:
                    continue
                print(
                    f"{tier:<9} {count:>3} {entry['straight']:>9.3f} {entry['rms']:>8.3f} "
                    f"{entry['rms_ring']:>9.3f} {entry['rms_interior']:>8.3f} "
                    f"{entry['asp']:>7.4f} {entry['hcv']:>7.3f} "
                    f"{entry['boundary_max']:>8.3f} {entry['boundary_mean']:>9.3f}"
                    + (f"  FAILED {entry['failed']}" if entry.get("failed") else "")
                )
    failed_rows = [r for r in rows if r.get("error")]
    if failed_rows:
        print()
        print(f"fold rejections ({len(failed_rows)} rows were not evaluated):")
        for row in failed_rows:
            print(f"  {row['id']} N={row['points']} {row['mode']}: {row['error']}")


def print_checks(checks: list[dict], identities: list[dict], count: int) -> None:
    print()
    print(f"=== GT border check, {count} samples (image px) ===")
    for label, key_max, key_mean in (
        ("stored 9-pt contour vs analytic", "stored_max_px", "stored_mean_px"),
        ("65-pt GT mesh border vs analytic", "mesh_max_px", "mesh_mean_px"),
    ):
        for tier in an.TIER_ORDER + ("overall",):
            subset = checks if tier == "overall" else [c for c in checks if c["tier"] == tier]
            if not subset:
                continue
            print(
                f"  {label:<34} {tier:<9} n={len(subset):>3} "
                f"max {max(c[key_max] for c in subset):.6f}  "
                f"mean {np.mean([c[key_mean] for c in subset]):.6f}"
            )
    if identities:
        print(
            "  9-point analytic border vs stored contour: "
            f"max {max(i['clean_max_delta_px'] for i in identities):.3e} px (normalized draw), "
            "jittered reproduction max "
            f"{max(i['jitter_max_delta_px'] for i in identities):.3e} px"
        )


def _report(
    rows: list[dict],
    checks: list[dict],
    identities: list[dict],
    json_path: Path | None,
    failures: int = 0,
) -> int:
    table = summarise(rows)
    print_tables(table, rows)
    print_checks(checks, identities, len({row["id"] for row in rows}))
    print(f"\nrows: {len(rows)}  samples: {len({row['id'] for row in rows})}  failures: {failures}")
    if json_path is not None:
        payload = {
            "schema": 1,
            "protocol": "docs/adr/006-fidelity-analysis.md section 6.2",
            "point_counts": list(POINT_COUNTS),
            "summary": table,
            "border_checks": checks,
            "identity_checks": identities,
            "samples": rows,
            "failures": failures,
        }
        json_path.parent.mkdir(parents=True, exist_ok=True)
        json_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        print(f"wrote {json_path}")
    return 1 if failures else 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset")
    parser.add_argument("--limit", type=int, default=None)
    parser.add_argument("--ids", nargs="+", default=None, help="restrict to these sample ids")
    parser.add_argument(
        "--shard", nargs=2, type=int, default=None, metavar=("INDEX", "COUNT")
    )
    parser.add_argument("--merge", nargs="+", type=Path, default=None)
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.merge:
        rows, checks, identities = [], [], []
        for path in args.merge:
            payload = json.loads(path.read_text(encoding="utf-8"))
            rows.extend(payload["samples"])
            checks.extend(payload["border_checks"])
            identities.extend(payload["identity_checks"])
        return _report(rows, checks, identities, args.json)

    sample_paths = sorted((args.data / "gt").glob("*.json"))
    if not sample_paths:
        print(f"error: no samples under {args.data}", file=sys.stderr)
        return 2
    sample_ids = [path.stem for path in sample_paths]
    if args.limit is not None:
        sample_ids = sample_ids[: args.limit]
    if args.ids:
        wanted = set(args.ids)
        sample_ids = [sample_id for sample_id in sample_ids if sample_id in wanted]
    if args.shard is not None:
        index, count = int(args.shard[0]), int(args.shard[1])
        if not (0 <= index < count):
            print("error: --shard requires 0 <= INDEX < COUNT", file=sys.stderr)
            return 2
        sample_ids = sample_ids[index::count]

    rows, checks, identities = [], [], []
    failures = 0
    for position, sample_id in enumerate(sample_ids, start=1):
        result = _worker((args.data, sample_id))
        if result[0] == "ok":
            sample_rows, check, identity = result[1]
            rows.extend(sample_rows)
            checks.append(check)
            identities.append(identity)
        else:
            failures += 1
            print(f"error: {result[1]}: {result[2]}", file=sys.stderr)
        if position % 10 == 0 or position == len(sample_ids):
            print(f"  {position}/{len(sample_ids)} samples", file=sys.stderr)

    if not rows:
        print("error: nothing evaluated", file=sys.stderr)
        return 1
    return _report(rows, checks, identities, args.json, failures)


if __name__ == "__main__":
    raise SystemExit(main())
