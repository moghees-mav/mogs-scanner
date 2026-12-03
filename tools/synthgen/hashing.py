"""Stable content hashing for the synthetic dataset.

The hash deliberately ignores container bytes (PNG/zlib) and timestamps. It covers:

* canonical ground-truth JSON (sorted keys, compact separators),
* the quantised ground-truth mesh as little-endian float32,
* raw RGB image pixels.

Float values in ``gt`` are already rounded by the renderer. The mesh is rounded to 1e-4 px, so
tiny libm differences between platforms cannot change the hash.
"""

from __future__ import annotations

import hashlib

import numpy as np

from config import canonical_json_bytes

_SAMPLE_DOMAIN = b"mogs-synthgen-sample-v1\x00"
_DATASET_DOMAIN = b"mogs-synthgen-dataset-v1\x00"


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
