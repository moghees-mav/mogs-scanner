#!/usr/bin/env python3
"""Check that every ELF shared library has 16 KB-aligned PT_LOAD segments.

Android 15+ devices may use 16 KB pages. Every shipped .so must have LOAD segments aligned to
16 KB (0x4000); the NDK linker flag -Wl,-z,max-page-size=16384 enforces this, and this script
verifies the actual output. Parses ELF directly so it works on Windows and Linux without
readelf.
"""

from __future__ import annotations

import argparse
import struct
import sys
from pathlib import Path

PT_LOAD = 1


class ElfError(ValueError):
    pass


def load_alignments(path: Path) -> list[int]:
    data = path.read_bytes()
    if len(data) < 52 or data[:4] != b"\x7fELF":
        raise ElfError("not an ELF file")

    elf_class = data[4]
    data_encoding = data[5]
    if elf_class not in (1, 2):
        raise ElfError(f"unsupported ELF class {elf_class}")
    if data_encoding == 1:
        endian = "<"
    elif data_encoding == 2:
        endian = ">"
    else:
        raise ElfError(f"unsupported ELF data encoding {data_encoding}")

    if elf_class == 1:
        program_offset = struct.unpack_from(endian + "I", data, 0x1C)[0]
        entry_size = struct.unpack_from(endian + "H", data, 0x2A)[0]
        entry_count = struct.unpack_from(endian + "H", data, 0x2C)[0]
        type_offset = 0
        align_offset = 0x1C
        align_format = endian + "I"
    else:
        program_offset = struct.unpack_from(endian + "Q", data, 0x20)[0]
        entry_size = struct.unpack_from(endian + "H", data, 0x36)[0]
        entry_count = struct.unpack_from(endian + "H", data, 0x38)[0]
        type_offset = 0
        align_offset = 0x30
        align_format = endian + "Q"

    if entry_size < align_offset + struct.calcsize(align_format):
        raise ElfError("program header entry is too small")

    alignments: list[int] = []
    for index in range(entry_count):
        offset = program_offset + index * entry_size
        if offset + entry_size > len(data):
            raise ElfError("truncated program header table")
        segment_type = struct.unpack_from(endian + "I", data, offset + type_offset)[0]
        if segment_type != PT_LOAD:
            continue
        alignments.append(struct.unpack_from(align_format, data, offset + align_offset)[0])

    if not alignments:
        raise ElfError("no PT_LOAD segments")
    return alignments


def is_power_of_two(value: int) -> bool:
    return value > 0 and (value & (value - 1)) == 0


def collect_shared_libraries(paths: list[Path]) -> list[Path]:
    libraries: list[Path] = []
    for path in paths:
        if path.is_file():
            if path.suffix == ".so":
                libraries.append(path)
        elif path.is_dir():
            libraries.extend(sorted(path.rglob("*.so")))
        else:
            raise FileNotFoundError(f"path does not exist: {path}")
    return libraries


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "paths",
        nargs="*",
        type=Path,
        default=[Path("app/build/intermediates/merged_native_libs")],
        help="files or directories to scan (default: the packaged app native libs)",
    )
    parser.add_argument(
        "--require-any",
        action="store_true",
        help="fail when no .so files are found",
    )
    parser.add_argument(
        "--min-align",
        type=lambda value: int(value, 0),
        default=16384,
        help="minimum LOAD alignment in bytes (default: 16384)",
    )
    args = parser.parse_args()

    try:
        libraries = collect_shared_libraries(args.paths)
    except FileNotFoundError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1

    if not libraries:
        message = "no .so files found"
        print(f"{'FAIL' if args.require_any else 'SKIP'}: {message}")
        return 1 if args.require_any else 0

    failures = 0
    for library in libraries:
        try:
            alignments = load_alignments(library)
        except (ElfError, OSError) as error:
            print(f"FAIL {library}: {error}")
            failures += 1
            continue

        bad = [align for align in alignments if align < args.min_align or not is_power_of_two(align)]
        if bad:
            rendered = ", ".join(hex(align) for align in bad)
            print(f"FAIL {library}: LOAD alignment {rendered} < {hex(args.min_align)}")
            failures += 1
        else:
            rendered = ", ".join(hex(align) for align in alignments)
            print(f"PASS {library}: LOAD alignment {rendered}")

    print(f"{len(libraries) - failures}/{len(libraries)} libraries pass 16 KB alignment")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
