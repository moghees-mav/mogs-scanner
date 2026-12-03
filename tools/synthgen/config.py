"""Configuration and deterministic per-sample parameter sampling for synthgen.

All difficulty ranges live in the committed JSON config. This module only validates them and
turns them into per-sample parameters using a stable seed derivation.
"""

from __future__ import annotations

import hashlib
import json
import random
from dataclasses import dataclass
from pathlib import Path

TIER_ORDER = ("mild", "moderate", "heavy")


@dataclass(frozen=True)
class Tier:
    bend: tuple[float, float]
    gutter: tuple[float, float]
    gutter_width: tuple[float, float]
    tilt_deg: tuple[float, float]
    yaw_deg: tuple[float, float]
    roll_deg: tuple[float, float]
    noise_sigma: tuple[float, float]
    blur_sigma: tuple[float, float]
    shadow: tuple[float, float]
    light: tuple[float, float]
    vignette: tuple[float, float]
    fingers: tuple[int, int]
    finger_prob: float
    clutter: tuple[int, int]


@dataclass(frozen=True)
class Config:
    schema: int
    master_seed: int
    image_width: int
    image_height: int
    flat_width: int
    flat_height: int
    mesh_grid: int
    counts: dict[str, int]
    tiers: dict[str, Tier]
    font_regular: str
    font_bold: str
    raw: dict

    @property
    def root(self) -> Path:
        return Path(__file__).resolve().parent

    @property
    def total(self) -> int:
        return sum(self.counts.values())

    def font_paths(self) -> tuple[Path, Path]:
        return self.root / self.font_regular, self.root / self.font_bold

    def sha256(self) -> str:
        return hashlib.sha256(canonical_json_bytes(self.raw)).hexdigest()


def canonical_json_bytes(value) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8")


def load_config(path: str | Path) -> Config:
    path = Path(path)
    raw = json.loads(path.read_text(encoding="utf-8"))
    required = {
        "schema",
        "master_seed",
        "image_width",
        "image_height",
        "flat_width",
        "flat_height",
        "mesh_grid",
        "counts",
        "font_regular",
        "font_bold",
        "tiers",
    }
    missing = sorted(required - set(raw))
    if missing:
        raise ValueError(f"{path}: missing keys {missing}")
    if int(raw["schema"]) != 1:
        raise ValueError(f"{path}: unsupported schema {raw['schema']!r}")

    counts = {str(k): int(v) for k, v in raw["counts"].items()}
    if set(counts) != set(TIER_ORDER):
        raise ValueError(f"{path}: counts must name exactly {TIER_ORDER}")
    if sum(counts.values()) < 1:
        raise ValueError(f"{path}: empty dataset")
    if int(raw["mesh_grid"]) < 5:
        raise ValueError(f"{path}: mesh_grid must be >= 5")
    if int(raw["image_width"]) < 64 or int(raw["image_height"]) < 64:
        raise ValueError(f"{path}: image is too small")
    if int(raw["flat_width"]) < 64 or int(raw["flat_height"]) < 64:
        raise ValueError(f"{path}: flat page is too small")

    tiers: dict[str, Tier] = {}
    for name in TIER_ORDER:
        if name not in raw["tiers"]:
            raise ValueError(f"{path}: missing tier {name!r}")
        tiers[name] = Tier(**raw["tiers"][name])

    return Config(
        schema=int(raw["schema"]),
        master_seed=int(raw["master_seed"]),
        image_width=int(raw["image_width"]),
        image_height=int(raw["image_height"]),
        flat_width=int(raw["flat_width"]),
        flat_height=int(raw["flat_height"]),
        mesh_grid=int(raw["mesh_grid"]),
        counts=counts,
        tiers=tiers,
        font_regular=str(raw["font_regular"]),
        font_bold=str(raw["font_bold"]),
        raw=raw,
    )


@dataclass(frozen=True)
class WarpParams:
    bend: float
    gutter: float
    gutter_width: float
    gutter_side: int
    tilt_deg: float
    yaw_deg: float
    roll_deg: float

    @classmethod
    def sample(cls, rng: random.Random, tier: Tier) -> "WarpParams":
        return cls(
            bend=rng.uniform(*tier.bend),
            gutter=rng.uniform(*tier.gutter),
            gutter_width=rng.uniform(*tier.gutter_width),
            gutter_side=rng.choice((-1, 1)),
            tilt_deg=rng.uniform(*tier.tilt_deg),
            yaw_deg=rng.uniform(*tier.yaw_deg),
            roll_deg=rng.uniform(*tier.roll_deg),
        )

    @classmethod
    def flat(cls) -> "WarpParams":
        """A page with no curvature at all (used by the metrics-sanity test)."""
        return cls(bend=0.0, gutter=0.0, gutter_width=0.1, gutter_side=1, tilt_deg=6.0,
                   yaw_deg=3.0, roll_deg=1.0)


@dataclass(frozen=True)
class SampleSpec:
    index: int
    tier: str
    seed: int
    warp: WarpParams
    noise_sigma: float
    blur_sigma: float
    shadow: float
    light: float
    vignette: float
    finger_count: int
    clutter: int

    @property
    def sample_id(self) -> str:
        return f"{self.index:04d}_{self.tier}"


def seed_for(master_seed: int, index: int, tier: str) -> int:
    digest = hashlib.sha256(f"{master_seed}:{index}:{tier}".encode("ascii")).digest()
    return int.from_bytes(digest[:8], "little", signed=False)


def sample_specs(config: Config) -> list[SampleSpec]:
    specs: list[SampleSpec] = []
    index = 0
    for tier_name in TIER_ORDER:
        tier = config.tiers[tier_name]
        for _ in range(config.counts[tier_name]):
            seed = seed_for(config.master_seed, index, tier_name)
            rng = random.Random(seed)
            warp = WarpParams.sample(rng, tier)
            finger_count = rng.randint(*tier.fingers)
            if rng.random() > tier.finger_prob:
                finger_count = 0
            specs.append(
                SampleSpec(
                    index=index,
                    tier=tier_name,
                    seed=seed,
                    warp=warp,
                    noise_sigma=rng.uniform(*tier.noise_sigma),
                    blur_sigma=rng.uniform(*tier.blur_sigma),
                    shadow=rng.uniform(*tier.shadow),
                    light=rng.uniform(*tier.light),
                    vignette=rng.uniform(*tier.vignette),
                    finger_count=finger_count,
                    clutter=rng.randint(*tier.clutter),
                )
            )
            index += 1
    return specs
