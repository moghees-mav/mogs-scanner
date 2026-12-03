"""Step 3 of T-04c: evaluate the candidate dewarp models on all 200 samples (ADR 006 section 7).

For every sample and every model the script reports the frozen A1 fidelity numbers (RMS, fitted
aspect, local horizontal-scale CV), the ring split, straightness, and the boundary mismatch, for
clean and jittered contours, next to C0 and the 4-corner homography. It then applies the frozen
decision rule (ADR 006 section 3) mechanically and prints the outcome.

Usage:
    python tools/dewarp_ref/evaluate_candidates.py --data tools/synthgen/out/dataset \
        --json tools/dewarp_ref/out/candidates.json --workers 6
"""

from __future__ import annotations

import argparse
import json
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np

TOOL_ROOT = Path(__file__).resolve().parent
SYNTHGEN_ROOT = TOOL_ROOT.parent / "synthgen"
sys.path.insert(0, str(TOOL_ROOT))
sys.path.insert(0, str(SYNTHGEN_ROOT))

import analysis as an  # noqa: E402
import evaluate_dewarp as ed  # noqa: E402
from candidates import CANDIDATE_NAMES, MAP_NAMES, build_map  # noqa: E402
from fidelity import fidelity_ring_split  # noqa: E402
from reference_dewarp import DewarpError  # noqa: E402

MODEL_LABELS = {
    "homography": "homography",
    "c0": "c0",
    "c0r": "c0 ruled-only",
    "c1": "c1 rectified",
    "c2": "c2 persp. u",
    "c3": "c3 proj. v",
}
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


def _row(
    sample_id: str,
    tier: str,
    mode: str,
    model: str,
    *,
    split=None,
    straight=None,
    boundary=None,
    invert_residual=None,
) -> dict:
    row = {
        "id": sample_id,
        "tier": tier,
        "mode": mode,
        "model": model,
        "rms": None,
        "asp": None,
        "hcv": None,
        "rms_ring": None,
        "rms_interior": None,
        "ring_share": None,
        "hcv_int": None,
        "straight": None,
        "boundary_max": None,
        "boundary_mean": None,
        "boundary_signed_mean": None,
        "boundary_outward_max": None,
        "invert_residual": None,
    }
    if split is not None:
        row.update(
            {
                "rms": split.stats.rms_px,
                "asp": split.stats.aspect_ratio,
                "hcv": split.stats.horizontal_scale_cv,
                "rms_ring": split.rms_ring,
                "rms_interior": split.rms_interior,
                "ring_share": split.ring_share,
                "hcv_int": split.horizontal_scale_cv_interior,
            }
        )
    if straight is not None:
        row["straight"] = float(straight)
    if boundary is not None:
        row.update(
            {
                "boundary_max": boundary["max_abs_px"],
                "boundary_mean": boundary["mean_abs_px"],
                "boundary_signed_mean": boundary["signed_mean_px"],
                "boundary_outward_max": boundary["signed_max_outward_px"],
            }
        )
    if invert_residual is not None:
        row["invert_residual"] = float(invert_residual)
    return row


def evaluate_sample(dataset: Path, sample_id: str, maps: tuple[str, ...]) -> list[dict]:
    gt, mesh = an.load_sample(dataset, sample_id)
    image_size = (int(gt["image_size"][0]), int(gt["image_size"][1]))
    tier = gt["tier"]

    clean_edges = {
        "top": np.asarray(gt["contour"]["top"], dtype=np.float64),
        "bottom": np.asarray(gt["contour"]["bottom"], dtype=np.float64),
        "left": np.asarray(gt["contour"]["left"], dtype=np.float64),
        "right": np.asarray(gt["contour"]["right"], dtype=np.float64),
    }
    jittered_edges = an.jitter_edges(clean_edges, image_size, gt["id"])
    contours = {
        "clean": an.contour_from_edges(clean_edges),
        "jittered": an.contour_from_edges(jittered_edges),
    }
    jittered_corners = np.array(
        [
            jittered_edges["top"][0],
            jittered_edges["top"][-1],
            jittered_edges["bottom"][-1],
            jittered_edges["bottom"][0],
        ]
    )
    corners = {"clean": None, "jittered": jittered_corners}

    rows = []
    for mode in ("clean", "jittered"):
        # Homography baseline: GT corners for clean input, the same jittered corners for jittered.
        flat, _ = an.flat_grid(gt)
        predicted = an.homography_prediction(gt, mesh, corners[mode])
        split = fidelity_ring_split(predicted, flat)
        straight = ed.baseline_straightness(gt, mesh, corners[mode])
        rows.append(_row(sample_id, tier, mode, "homography", split=split, straight=straight))

        for name in maps:
            page = build_map(name, contours[mode], image_size)
            split, detail = an.fidelity_of(page, gt, mesh)
            straight, _ = ed.dewarp_straightness(page, gt, mesh)
            boundary = an.boundary_mismatch(page, gt, mesh)
            rows.append(
                _row(
                    sample_id,
                    tier,
                    mode,
                    name,
                    split=split,
                    straight=straight,
                    boundary=boundary,
                    invert_residual=detail["max_invert_residual_px"],
                )
            )
    return rows


def _worker(task: tuple[Path, str, tuple[str, ...]]) -> tuple:
    dataset, sample_id, maps = task
    try:
        return ("ok", evaluate_sample(dataset, sample_id, maps))
    except (DewarpError, ValueError, RuntimeError) as exc:  # pragma: no cover - defensive
        return ("error", sample_id, f"{type(exc).__name__}: {exc}")


def group_summary(rows: list[dict], models: tuple[str, ...]) -> dict:
    table: dict[str, dict[str, dict]] = {}
    for tier in an.TIER_ORDER + ("overall",):
        for mode in ("clean", "jittered"):
            for model in models:
                subset = [
                    r
                    for r in rows
                    if r["model"] == model
                    and r["mode"] == mode
                    and (tier == "overall" or r["tier"] == tier)
                ]
                if not subset:
                    continue
                entry = {"n": len(subset)}
                for field in ROW_FIELDS:
                    values = [r[field] for r in subset if r.get(field) is not None]
                    if values:
                        entry[field] = float(np.mean(values))
                table.setdefault(tier, {}).setdefault(mode, {})[model] = entry
    return table


def _fmt(value) -> str:
    return "     -" if value is None else f"{value:6.3f}"


def print_tables(table: dict, models: tuple[str, ...]) -> None:
    for mode in ("clean", "jittered"):
        print()
        print(f"=== straightness RMS (flat px, lower is better), {mode} contour ===")
        header = f"{'tier':<9} {'n':>4} " + " ".join(f"{MODEL_LABELS[m]:>18}" for m in models)
        print(header)
        print("-" * len(header))
        for tier in an.TIER_ORDER + ("overall",):
            if tier not in table or mode not in table[tier]:
                continue
            cells = " ".join(
                f"{_fmt(table[tier][mode][m]['straight']):>18}" for m in models
            )
            print(f"{tier:<9} {table[tier][mode][models[0]]['n']:>4} {cells}")

        print()
        print(f"=== A1 fidelity, {mode} contour (rms / asp / hcv) ===")
        header = f"{'tier':<9} " + " ".join(f"{MODEL_LABELS[m]:>26}" for m in models)
        print(header)
        print("-" * len(header))
        for tier in an.TIER_ORDER + ("overall",):
            if tier not in table or mode not in table[tier]:
                continue
            cells = " ".join(
                f"{table[tier][mode][m]['rms']:>7.3f}/{table[tier][mode][m]['asp']:>6.4f}"
                f"/{table[tier][mode][m]['hcv']:>6.3f}"
                for m in models
            )
            print(f"{tier:<9} {cells}")

        print()
        print(f"=== ring split, {mode} contour ===")
        header = (
            f"{'tier':<9} {'model':<16} {'rms':>8} {'rms_ring':>9} {'rms_int':>8} "
            f"{'ring_share':>11} {'hcv_int':>8} {'bnd_max':>8} {'bnd_mean':>9}"
        )
        print(header)
        print("-" * len(header))
        for tier in an.TIER_ORDER + ("overall",):
            if tier not in table or mode not in table[tier]:
                continue
            for model in models:
                entry = table[tier][mode].get(model)
                if entry is None:
                    continue
                boundary_max = entry.get("boundary_max")
                boundary_mean = entry.get("boundary_mean")
                print(
                    f"{tier:<9} {MODEL_LABELS[model]:<16} {entry['rms']:>8.3f} "
                    f"{entry['rms_ring']:>9.3f} {entry['rms_interior']:>8.3f} "
                    f"{entry['ring_share']:>11.3f} {entry['hcv_int']:>8.3f} "
                    f"{(f'{boundary_max:.3f}' if boundary_max is not None else '-'):>8} "
                    f"{(f'{boundary_mean:.3f}' if boundary_mean is not None else '-'):>9}"
                )


def check_decision_rule(table: dict, candidates: tuple[str, ...]) -> dict:
    """Apply ADR 006 section 3 mechanically; returns per-candidate conditions and verdict."""
    results = {}
    for candidate in candidates:
        if not all(tier in table for tier in ("moderate", "heavy")):
            results[candidate] = {
                "conditions": {},
                "all_pass": None,
                "failing": ["moderate/heavy tiers were not evaluated"],
            }
            continue
        conditions = {}
        for mode in ("clean", "jittered"):
            for tier in ("moderate", "heavy"):
                cand = table[tier][mode][candidate]
                c0 = table[tier][mode]["c0"]
                homography = table[tier][mode]["homography"]
                conditions[f"{tier}/{mode}/rms<min(c0,homog)"] = (
                    cand["rms"] < c0["rms"] and cand["rms"] < homography["rms"]
                )
                conditions[f"{tier}/{mode}/hcv<min(c0,homog)"] = (
                    cand["hcv"] < c0["hcv"] and cand["hcv"] < homography["hcv"]
                )
            for tier in an.TIER_ORDER + ("overall",):
                cand = table[tier][mode][candidate]
                c0 = table[tier][mode]["c0"]
                conditions[f"{tier}/{mode}/straight<=c0+0.1"] = (
                    cand["straight"] <= c0["straight"] + 0.1
                )
        results[candidate] = {
            "conditions": conditions,
            "all_pass": all(conditions.values()),
            "failing": [name for name, ok in conditions.items() if not ok],
        }
    return results


def print_decision(results: dict, table: dict) -> None:
    print()
    print("=== frozen decision rule (ADR 006 section 3) ===")
    for candidate, result in results.items():
        if result["all_pass"] is None:
            print(f"\n{candidate}: INCOMPLETE — {result['failing'][0]}")
            continue
        verdict = "MEETS the rule" if result["all_pass"] else "does NOT meet the rule"
        print(f"\n{candidate}: {verdict}")
        for name, ok in result["conditions"].items():
            if not ok:
                tier, mode, _ = name.split("/")
                cand = table[tier][mode][candidate]
                c0 = table[tier][mode]["c0"]
                homography = table[tier][mode]["homography"]
                print(
                    f"  FAIL {name}: candidate {cand['rms']:.3f}/{cand['hcv']:.4f}"
                    f"/{cand['straight']:.3f}  c0 {c0['rms']:.3f}/{c0['hcv']:.4f}"
                    f"/{c0['straight']:.3f}  homography {homography['rms']:.3f}"
                    f"/{homography['hcv']:.4f}/{homography['straight']:.3f}"
                )
        if result["all_pass"]:
            print(f"  all {len(result['conditions'])} conditions pass")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=SYNTHGEN_ROOT / "out" / "dataset")
    parser.add_argument("--maps", nargs="+", default=list(MAP_NAMES), choices=MAP_NAMES)
    parser.add_argument("--limit", type=int, default=None)
    parser.add_argument("--workers", type=int, default=1)
    parser.add_argument(
        "--shard",
        nargs=2,
        type=int,
        default=None,
        metavar=("INDEX", "COUNT"),
        help="evaluate only samples with index %% COUNT == INDEX (run several shards as separate "
        "processes; the sandbox here blocks multiprocessing pipes)",
    )
    parser.add_argument(
        "--merge",
        nargs="+",
        type=Path,
        default=None,
        help="merge per-shard JSON files and re-print the summary instead of evaluating",
    )
    parser.add_argument("--json", type=Path, default=None)
    args = parser.parse_args(argv)

    if args.merge:
        rows = []
        for path in args.merge:
            payload = json.loads(path.read_text(encoding="utf-8"))
            rows.extend(payload["samples"])
        models = ("homography",) + tuple(args.maps)
        return _report(rows, models, len(args.merge), args.json)

    sample_paths = sorted((args.data / "gt").glob("*.json"))
    if not sample_paths:
        print(f"error: no samples under {args.data}", file=sys.stderr)
        return 2
    if args.limit is not None:
        sample_paths = sample_paths[: args.limit]
    sample_ids = [path.stem for path in sample_paths]
    if args.shard is not None:
        index, count = int(args.shard[0]), int(args.shard[1])
        if not (0 <= index < count):
            print("error: --shard requires 0 <= INDEX < COUNT", file=sys.stderr)
            return 2
        sample_ids = sample_ids[index::count]
    maps = tuple(args.maps)

    rows: list[dict] = []
    failures = 0
    if args.workers > 1:
        tasks = [(args.data, sample_id, maps) for sample_id in sample_ids]
        with ProcessPoolExecutor(max_workers=args.workers) as executor:
            for index, result in enumerate(executor.map(_worker, tasks), start=1):
                if result[0] == "ok":
                    rows.extend(result[1])
                else:
                    failures += 1
                    print(f"error: {result[1]}: {result[2]}", file=sys.stderr)
                if index % 20 == 0 or index == len(sample_ids):
                    print(f"  {index}/{len(sample_ids)} samples", file=sys.stderr)
    else:
        for index, sample_id in enumerate(sample_ids, start=1):
            result = _worker((args.data, sample_id, maps))
            if result[0] == "ok":
                rows.extend(result[1])
            else:
                failures += 1
                print(f"error: {result[1]}: {result[2]}", file=sys.stderr)
            if index % 20 == 0 or index == len(sample_ids):
                print(f"  {index}/{len(sample_ids)} samples", file=sys.stderr)

    if not rows:
        print("error: nothing evaluated", file=sys.stderr)
        return 1

    models = ("homography",) + maps
    return _report(rows, models, len(sample_ids), args.json, failures)


def _report(
    rows: list[dict],
    models: tuple[str, ...],
    sample_count: int,
    json_path: Path | None,
    failures: int = 0,
) -> int:
    table = group_summary(rows, models)
    print_tables(table, models)
    decision = check_decision_rule(table, tuple(m for m in models if m in CANDIDATE_NAMES))
    print_decision(decision, table)
    unique = len({row["id"] for row in rows})
    print(
        f"\nsamples: {unique}  modes: 2  models: {len(models)}  "
        f"rows: {len(rows)}  failures: {failures}"
    )

    if json_path is not None:
        payload = {
            "schema": 1,
            "protocol": "docs/adr/006-fidelity-analysis.md",
            "dataset": "tools/synthgen/out/dataset",
            "models": list(models),
            "summary": table,
            "decision": decision,
            "samples": rows,
            "failures": failures,
        }
        json_path.parent.mkdir(parents=True, exist_ok=True)
        json_path.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        print(f"wrote {json_path}")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
