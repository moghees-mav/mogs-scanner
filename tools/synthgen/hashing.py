"""Stable content hashing for the synthetic dataset.

Two hashes are maintained on purpose:

* **exact** (``sample_sha256`` / ``dataset_sha256``) covers canonical ground-truth JSON, the
  quantised mesh, and **raw RGB pixels**. It is a developer-machine check: glyph rasterisation
  (FreeType), SIMD paths inside OpenCV, and last-bit float differences make the pixels
  platform-specific, so this pin is only valid on the platform that produced it. The committed
  ``expected_hash.json`` is therefore a Windows pin; CI does **not** use it.
* **platform-independent** (``sample_platform_sha256`` / ``platform_dataset_sha256``) covers only
  values that survive platform differences: the config SHA-256 and the ground-truth contour and
  mesh coordinates, formatted to exactly 6 decimal places. CI compares this against the committed
  ``expected_platform.json``.

The mesh is already quantised to 1e-4 px and the contour to 1e-6, so formatting to 6 decimals
absorbs the remaining ~1e-13 libm differences between platforms. Formatting (rather than hashing
float32 bytes) also makes the representation endian- and float-width-independent, and ``-0.0`` is
normalised so the sign bit cannot change the digest.
"""

from __future__ import annotations

import hashlib

import numpy as np

from config import canonical_json_bytes

_SAMPLE_DOMAIN = b"mogs-synthgen-sample-v1\x00"
_DATASET_DOMAIN = b"mogs-synthgen-dataset-v1\x00"
_PLATFORM_SAMPLE_DOMAIN = b"mogs-synthgen-platform-sample-v1\x00"
_PLATFORM_DATASET_DOMAIN = b"mogs-synthgen-platform-dataset-v1\x00"

CONTOUR_EDGES = ("top", "bottom", "left", "right")
PLATFORM_DECIMALS = 6


def sample_sha256(image_rgb: np.ndarray, gt: dict, mesh: np.ndarray) -> str:
    h = hashlib.sha256()
    h.update(_SAMPLE_DOMAIN)
    h.update(canonical_json_bytes(gt))
    h.update(b"\x00mesh\x00")
    h.update(np.ascontiguousarray(mesh, dtype="<f4").tobytes())
    h.update(b"\x00rgb\x00")
    h.update(np.ascontiguousarray(image_rgb, dtype=np.uint8).tobytes())
    return h.hexdigest()


def dataset_sha256(config_hash: str, samples: list[tuple[str, str]]) -> str:
    h = hashlib.sha256()
    h.update(_DATASET_DOMAIN)
    h.update(config_hash.encode("ascii"))
    h.update(b"\x00")
    for sample_id, digest in samples:
        h.update(sample_id.encode("ascii"))
        h.update(b":")
        h.update(digest.encode("ascii"))
        h.update(b"\n")
    return h.hexdigest()


def _fixed(value: float) -> str:
    """Render a coordinate at the platform-independent precision."""
    number = float(value)
    if number == 0.0:
        # Collapse -0.0 to 0.0; the sign bit is not part of the value.
        number = 0.0
    return f"{number:.{PLATFORM_DECIMALS}f}"


def _update_coord(h, x: float, y: float) -> None:
    h.update(_fixed(x).encode("ascii"))
    h.update(b",")
    h.update(_fixed(y).encode("ascii"))
    h.update(b"\n")


def sample_platform_sha256(gt: dict, mesh: np.ndarray) -> str:
    """Hash only the platform-independent per-sample outputs (contour + mesh)."""
    h = hashlib.sha256()
    h.update(_PLATFORM_SAMPLE_DOMAIN)
    h.update(str(gt["id"]).encode("ascii"))
    h.update(b"\n")
    h.update(str(gt["tier"]).encode("ascii"))
    h.update(b"\n")
    h.update(str(int(gt["seed"])).encode("ascii"))
    h.update(b"\n")
    for edge in CONTOUR_EDGES:
        h.update(edge.encode("ascii"))
        h.update(b"\n")
        for x, y in gt["contour"][edge]:
            _update_coord(h, x, y)
    h.update(b"mesh\n")
    coords = np.asarray(mesh, dtype=np.float64)
    if coords.ndim != 3 or coords.shape[-1] != 2:
        raise ValueError(f"mesh must be (grid, grid, 2), got {coords.shape}")
    for x, y in coords.reshape(-1, 2):
        _update_coord(h, x, y)
    return h.hexdigest()


def platform_dataset_sha256(config_hash: str, samples: list[tuple[str, str]]) -> str:
    """Aggregate of the platform-independent per-sample digests (see module docstring)."""
    h = hashlib.sha256()
    h.update(_PLATFORM_DATASET_DOMAIN)
    h.update(config_hash.encode("ascii"))
    h.update(b"\x00")
    for sample_id, digest in samples:
        h.update(sample_id.encode("ascii"))
        h.update(b":")
        h.update(digest.encode("ascii"))
        h.update(b"\n")
    return h.hexdigest()
