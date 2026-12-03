#!/usr/bin/env python3
"""Download and build the pinned, trimmed, static OpenCV Android libraries (T-02b).

What this produces
------------------
For each requested ABI, `<out>/<version>/<abi>/` contains:

* `include/opencv2/...` - the public OpenCV headers for the enabled modules.
* `lib/*.a`             - static archives: the three OpenCV modules plus the bundled
                          third-party codecs (libjpeg-turbo, libpng, zlib) they need.
* `opencv-build.json`   - version, tag commit, archive digest, ABI, flags, and sizes.
                          Used by CI and by docs/PROGRESS.md to record size numbers.

The build is deliberately narrow (spec 2.1 and 2.5): only `core`, `imgproc`, and
`imgcodecs`, static, Release, `-Os`, LTO. Nothing else is configured or downloaded.

Reproducibility
---------------
* The source is the official OpenCV GitHub release tag archive, pinned by version and
  by the tag's commit SHA from the GitHub API.
* The archive SHA-256 is pinned in `OPENCV_ARCHIVE_SHA256` and verified on every run,
  so a swapped or corrupted download fails before anything is compiled.
* The output is git-ignored. This script is the only way to produce it, and CI caches
  the result keyed on the OpenCV version plus this file's own hash.

Usage
-----
    python tools/build_opencv.py                # download (if needed) + build both dev ABIs
    python tools/build_opencv.py --check        # exit 0 only if every artifact already exists
    python tools/build_opencv.py --download-only
    python tools/build_opencv.py --verify-only  # re-verify the cached archive digest, no network
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

# --- Pinned inputs -------------------------------------------------------------------

OPENCV_VERSION = "4.14.0"
# GitHub API: /repos/opencv/opencv/tags -> the commit this release tag points at.
OPENCV_TAG_COMMIT = "0654a42e19215ef25b1d367d822f3c630447e7c7"
OPENCV_ARCHIVE_URL = (
    f"https://github.com/opencv/opencv/archive/refs/tags/{OPENCV_VERSION}.zip"
)
# SHA-256 of the tag archive we downloaded from the URL above. OpenCV publishes no
# checksum for auto-generated source archives, so the digest is pinned here after the
# first verified download and enforced from then on (see docs/adr/003-opencv-android.md).
OPENCV_ARCHIVE_SHA256 = "831375584ff7a680cbb4efbb242cf949d14a37a3c37cb029c503672fe035abb6"

# Only these modules, per spec 2.1 ("custom-built with only core, imgproc, imgcodecs").
OPENCV_MODULES = ("core", "imgproc", "imgcodecs")
DEFAULT_ABIS = ("arm64-v8a", "x86_64")
ANDROID_API = 26

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_OUT = REPO_ROOT / "third_party" / "opencv-android"

# CMake 4.x removed compatibility with projects that request policies below 3.5.
# OpenCV 4.14 vendors third-party CMakeLists that still ask for 2.8, so this is passed
# when needed; see docs/adr/003-opencv-android.md.
POLICY_MINIMUM = "3.5"


class BuildError(RuntimeError):
    pass


# --- SDK and toolchain discovery -----------------------------------------------------


def _local_properties_sdk() -> str | None:
    props = REPO_ROOT / "local.properties"
    if not props.is_file():
        return None
    for line in props.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        if key.strip() == "sdk.dir":
            # Properties files escape the Windows separator.
            return value.strip().replace("\\\\", "\\").replace("\\:", ":")
    return None


def find_sdk(explicit: str | None) -> Path:
    candidates = [
        explicit,
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        _local_properties_sdk(),
    ]
    if platform.system() == "Windows":
        candidates.append(str(Path.home() / "AppData" / "Local" / "Android" / "Sdk"))
    else:
        candidates.append(str(Path.home() / "Android" / "Sdk"))
    for candidate in candidates:
        if not candidate:
            continue
        path = Path(candidate).expanduser()
        if (path / "ndk").is_dir() and (path / "cmake").is_dir():
            return path
    raise BuildError(
        "Android SDK not found. Pass --sdk or set ANDROID_HOME; it must contain ndk/ and cmake/."
    )


def pick_sdk_subdir(sdk: Path, kind: str, wanted: str | None) -> Path:
    root = sdk / kind
    if wanted:
        path = root / wanted
        if not path.is_dir():
            raise BuildError(f"{kind} {wanted} is not installed in {root}")
        return path
    versions = sorted(
        (entry for entry in root.iterdir() if entry.is_dir()),
        key=lambda entry: _version_key(entry.name),
    )
    if not versions:
        raise BuildError(f"no {kind} installed under {root}")
    if kind == "ndk":
        if len(versions) > 1:
            print(
                f"note: {len(versions)} NDKs installed, using {versions[-1].name} "
                f"(pin one with --ndk)",
                file=sys.stderr,
            )
        return versions[-1]
    # Prefer the newest CMake that ships ninja next to it.
    for candidate in reversed(versions):
        if (candidate / "bin" / _exe("ninja")).is_file():
            return candidate
    return versions[-1]


def _version_key(name: str) -> tuple:
    parts: list[object] = []
    for chunk in name.replace("-", ".").split("."):
        parts.append(int(chunk) if chunk.isdigit() else -1)
    return tuple(parts)


def _exe(stem: str) -> str:
    return f"{stem}.exe" if platform.system() == "Windows" else stem


def tool_path(prefix: Path, stem: str) -> Path:
    for candidate in (prefix / "bin" / _exe(stem), prefix / _exe(stem)):
        if candidate.is_file():
            return candidate
    raise BuildError(f"{stem} not found under {prefix}")


# --- Download and verification -------------------------------------------------------


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def archive_path(out_root: Path) -> Path:
    return out_root / "downloads" / f"opencv-{OPENCV_VERSION}.zip"


def verify_archive(path: Path) -> str:
    if OPENCV_ARCHIVE_SHA256 == "PENDING_FIRST_DOWNLOAD":
        raise BuildError(
            "OPENCV_ARCHIVE_SHA256 is not pinned yet; refusing to use an unverified archive."
        )
    actual = sha256_file(path)
    if actual != OPENCV_ARCHIVE_SHA256:
        raise BuildError(
            f"checksum mismatch for {path.name}\n  expected {OPENCV_ARCHIVE_SHA256}\n  actual   {actual}"
        )
    return actual


def download_archive(out_root: Path, force: bool = False) -> Path:
    target = archive_path(out_root)
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and not force:
        print(f"archive already present: {target}")
        return target
    if target.is_file() and force:
        target.unlink()

    print(f"downloading {OPENCV_ARCHIVE_URL}")
    temporary = target.with_suffix(".zip.part")
    request = urllib.request.Request(
        OPENCV_ARCHIVE_URL,
        headers={"User-Agent": f"mogs-scanner-build/{OPENCV_VERSION}"},
    )
    with urllib.request.urlopen(request, timeout=120) as response:  # noqa: S310 - pinned https URL
        expected = response.headers.get("Content-Length")
        written = 0
        with temporary.open("wb") as handle:
            while True:
                block = response.read(1024 * 1024)
                if not block:
                    break
                handle.write(block)
                written += len(block)
                if written % (16 * 1024 * 1024) < 1024 * 1024:
                    total = f" of {int(expected)}" if expected else ""
                    print(f"  {written // (1024 * 1024)} MB{'' if not expected else total}")
    if expected and int(expected) != written:
        temporary.unlink()
        raise BuildError(f"truncated download: {written} of {expected} bytes")
    temporary.replace(target)
    print(f"downloaded {written / (1024 * 1024):.1f} MB -> {target}")
    return target


def unpack_archive(archive: Path, build_root: Path) -> Path:
    """Extract into <build_root>/src once; return the OpenCV source directory."""
    marker = build_root / "src" / "CMakeLists.txt"
    if marker.is_file():
        print(f"source already extracted: {build_root / 'src'}")
        return build_root / "src"
    if not zipfile.is_zipfile(archive):
        raise BuildError(f"{archive} is not a valid zip archive")
    staging = build_root / "src-extract"
    if staging.exists():
        shutil.rmtree(staging)
    staging.mkdir(parents=True, exist_ok=True)
    print(f"extracting {archive.name} ...")
    with zipfile.ZipFile(archive) as bundle:
        bundle.extractall(staging)  # noqa: S202 - trusted, checksum-verified archive
    roots = [entry for entry in staging.iterdir() if entry.is_dir()]
    if len(roots) != 1 or not (roots[0] / "CMakeLists.txt").is_file():
        raise BuildError(f"unexpected archive layout under {staging}")
    source = roots[0]
    if source.name != f"opencv-{OPENCV_VERSION}":
        raise BuildError(f"expected opencv-{OPENCV_VERSION}, found {source.name}")
    destination = build_root / "src"
    if destination.exists():
        shutil.rmtree(destination)
    source.rename(destination)
    shutil.rmtree(staging, ignore_errors=True)
    return destination


# --- CMake build ---------------------------------------------------------------------


def cmake_arguments(
    source: Path,
    build_dir: Path,
    abi: str,
    toolchain_file: Path,
    *,
    lto: bool,
    policy_minimum: bool,
) -> list[str]:
    optimisation = "-Os -g0 -DNDEBUG -ffunction-sections -fdata-sections -fvisibility=hidden"
    if lto:
        # Passed explicitly: OpenCV's cmake_minimum_required(3.5.1) leaves CMP0069 OLD, and
        # with OLD behaviour CMAKE_INTERPROCEDURAL_OPTIMIZATION emits no -flto at all (verified
        # in build.ninja). Explicit flags keep LTO independent of policy state.
        optimisation += " -flto"
    arguments = [
        f"-DCMAKE_TOOLCHAIN_FILE={toolchain_file.as_posix()}",
        f"-DANDROID_ABI={abi}",
        f"-DANDROID_PLATFORM=android-{ANDROID_API}",
        "-DANDROID_STL=c++_shared",
        "-DCMAKE_BUILD_TYPE=Release",
        f"-DCMAKE_C_FLAGS_RELEASE={optimisation}",
        f"-DCMAKE_CXX_FLAGS_RELEASE={optimisation}",
        # Trimmed module set (spec 2.1).
        "-DBUILD_LIST=" + ",".join(OPENCV_MODULES),
        "-DBUILD_SHARED_LIBS=OFF",
        "-DBUILD_opencv_world=OFF",
        # Nothing that is not needed to produce the three static archives.
        "-DBUILD_TESTS=OFF",
        "-DBUILD_PERF_TESTS=OFF",
        "-DBUILD_EXAMPLES=OFF",
        "-DBUILD_DOCS=OFF",
        "-DBUILD_opencv_apps=OFF",
        "-DBUILD_opencv_java=OFF",
        "-DBUILD_JAVA=OFF",
        "-DBUILD_opencv_python3=OFF",
        "-DBUILD_opencv_js=OFF",
        "-DBUILD_ANDROID_PROJECTS=OFF",
        "-DBUILD_ANDROID_EXAMPLES=OFF",
        "-DWITH_IPP=OFF",
        "-DWITH_OPENCL=OFF",
        "-DWITH_ITT=OFF",
        "-DWITH_ADE=OFF",
        "-DWITH_QUIRC=OFF",
        "-DWITH_FFMPEG=OFF",
        "-DWITH_GSTREAMER=OFF",
        "-DWITH_OPENEXR=OFF",
        "-DWITH_TIFF=OFF",
        "-DWITH_WEBP=OFF",
        "-DWITH_JASPER=OFF",
        "-DWITH_OPENJPEG=OFF",
        "-DWITH_AVIF=OFF",
        "-DCV_TRACE=OFF",
        "-DWITH_JPEG=ON",
        "-DWITH_PNG=ON",
        "-DBUILD_ZLIB=ON",
        "-DENABLE_PRECOMPILED_HEADERS=OFF",
        "-DOPENCV_ENABLE_NONFREE=OFF",
        "-DBUILD_WITH_DEBUG_INFO=OFF",
        # Keep the generated headers/version.hpp consistent with the pinned source.
        "-DOPENCV_GENERATE_PKGCONFIG=OFF",
    ]
    if policy_minimum:
        arguments.append(f"-DCMAKE_POLICY_VERSION_MINIMUM={POLICY_MINIMUM}")
    return arguments


def run(log_path: Path, command: list[str], what: str) -> None:
    print(f"{what}: {' '.join(command[:3])} ... ({len(command)} args)")
    log_path.parent.mkdir(parents=True, exist_ok=True)
    with log_path.open("w", encoding="utf-8", errors="replace") as log:
        log.write(f"# {what}\n# {json.dumps(command)}\n\n")
        log.flush()
        completed = subprocess.run(  # noqa: S603 - fixed toolchain, argument list
            command,
            stdout=log,
            stderr=subprocess.STDOUT,
            check=False,
        )
    if completed.returncode != 0:
        tail = log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-40:]
        print("\n".join(tail), file=sys.stderr)
        raise BuildError(f"{what} failed with exit code {completed.returncode}; log: {log_path}")


def collect_archives(build_dir: Path) -> dict[str, Path]:
    archives: dict[str, Path] = {}
    for folder in ("lib", "3rdparty/lib", "sdk/native/staticlibs"):
        root = build_dir / folder
        if not root.is_dir():
            continue
        for candidate in root.rglob("*.a"):
            archives.setdefault(candidate.name, candidate)
    return archives


def build_abi(
    args: argparse.Namespace,
    source: Path,
    build_root: Path,
    out_root: Path,
    abi: str,
    cmake: Path,
    ninja: Path,
    toolchain_file: Path,
) -> dict:
    build_dir = build_root / abi
    install_dir = build_root / abi / "install"
    log_dir = build_root / "logs"
    metadata: dict = {
        "opencvVersion": OPENCV_VERSION,
        "opencvTagCommit": OPENCV_TAG_COMMIT,
        "archiveUrl": OPENCV_ARCHIVE_URL,
        "abi": abi,
        "androidApi": ANDROID_API,
        "modules": list(OPENCV_MODULES),
        "buildType": "Release",
        "optimisation": "-Os",
        "lto": not args.no_lto,
        "policyMinimum": POLICY_MINIMUM if args.policy_minimum else None,
    }
    configure = [
        str(cmake),
        "-G",
        "Ninja",
        f"-DCMAKE_MAKE_PROGRAM={ninja}",
        "-S",
        str(source),
        "-B",
        str(build_dir),
        *cmake_arguments(
            source,
            build_dir,
            abi,
            toolchain_file,
            lto=not args.no_lto,
            policy_minimum=args.policy_minimum,
        ),
    ]
    run(log_dir / f"{abi}-configure.log", configure, f"configure {abi}")
    if args.configure_only:
        return metadata

    build = [str(cmake), "--build", str(build_dir), "--target", "install", "--", f"-j{args.jobs}"]
    # A reused build tree can still hold archives from a previous configuration (for example
    # after a codec was switched off), and install() never deletes stale files. Clear it so the
    # output can only contain what this configuration produced.
    if install_dir.exists():
        shutil.rmtree(install_dir)
    run(log_dir / f"{abi}-build.log", build, f"build {abi}")

    # Normalise the layout: install() puts headers and static libs in Android-specific
    # subdirectories, so copy whichever set exists into <abi>/include and <abi>/lib.
    abi_out = out_root / OPENCV_VERSION / abi
    include_out = abi_out / "include"
    lib_out = abi_out / "lib"
    for folder in (include_out, lib_out):
        if folder.exists():
            shutil.rmtree(folder)
        folder.mkdir(parents=True, exist_ok=True)

    install_headers = (
        {path.parent.parent for path in install_dir.rglob("opencv2/core.hpp")}
        if install_dir.is_dir()
        else set()
    )
    build_headers = {path.parent.parent for path in build_dir.rglob("opencv2/core.hpp")}
    # Prefer the installed header set; it is the canonical OpenCV include root.
    header_roots = sorted(install_headers or build_headers, key=lambda path: len(path.parts))
    if not header_roots:
        raise BuildError(f"no opencv2/core.hpp found for {abi}")
    merged = header_roots[0]
    shutil.copytree(merged, include_out, dirs_exist_ok=True)

    # The install tree is authoritative: it is cleared before every install, so it cannot hold
    # archives from an earlier configuration. The build tree is only a fallback for a build that
    # installs nothing.
    installed = {path.name: path for path in install_dir.rglob("*.a")} if install_dir.is_dir() else {}
    archives = installed or collect_archives(build_dir)
    for name, path in archives.items():
        shutil.copy2(path, lib_out / name)
    if not any(name.startswith("libopencv_core") for name in archives):
        raise BuildError(f"libopencv_core.a was not produced for {abi}")

    sizes = {path.name: path.stat().st_size for path in sorted(lib_out.glob("*.a"))}
    metadata["libs"] = sizes
    metadata["archivesTotalBytes"] = sum(sizes.values())
    (abi_out / "opencv-build.json").write_text(
        json.dumps(metadata, indent=2) + "\n", encoding="utf-8"
    )
    print(
        f"{abi}: {len(sizes)} static archives, {sum(sizes.values()) / (1024 * 1024):.2f} MB total"
    )
    return metadata


def expected_artifacts(out_root: Path, abis: tuple[str, ...]) -> list[Path]:
    wanted: list[Path] = []
    for abi in abis:
        base = out_root / OPENCV_VERSION / abi
        wanted.extend(
            [
                base / "include" / "opencv2" / "core.hpp",
                base / "include" / "opencv2" / "imgproc.hpp",
                base / "include" / "opencv2" / "imgcodecs.hpp",
                base / "lib" / "libopencv_core.a",
                base / "lib" / "libopencv_imgproc.a",
                base / "lib" / "libopencv_imgcodecs.a",
                base / "opencv-build.json",
            ]
        )
    return wanted


# --- Entry point ---------------------------------------------------------------------


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Download, verify, and build trimmed static OpenCV for Android.",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    parser.add_argument("--abi", default=",".join(DEFAULT_ABIS), help="comma-separated ABIs")
    parser.add_argument(
        "--version", action="version", version=OPENCV_VERSION, help="print the pinned OpenCV version"
    )
    parser.add_argument("--out", default=str(DEFAULT_OUT), help="output root (git-ignored)")
    parser.add_argument("--build-dir", default=None, help="CMake build root (default: see below)")
    parser.add_argument("--sdk", default=None, help="Android SDK root")
    parser.add_argument("--ndk", default=None, help="NDK version directory name")
    parser.add_argument("--cmake-dir", default=None, help="SDK CMake version directory name")
    parser.add_argument("--jobs", type=int, default=max(1, (os.cpu_count() or 4)), help="build jobs")
    parser.add_argument("--check", action="store_true", help="only verify artifacts exist")
    parser.add_argument("--download-only", action="store_true", help="download and verify, do not build")
    parser.add_argument("--verify-only", action="store_true", help="re-verify the cached archive")
    parser.add_argument("--configure-only", action="store_true", help="stop after CMake configure")
    parser.add_argument("--rebuild", action="store_true", help="wipe each ABI build directory first")
    parser.add_argument("--force-download", action="store_true", help="re-download the archive")
    parser.add_argument(
        "--record-checksum",
        action="store_true",
        help="bootstrap only: download and print the SHA-256 to pin, without verifying it",
    )
    parser.add_argument("--no-lto", action="store_true", help="disable LTO (diagnosis only)")
    parser.add_argument(
        "--policy-minimum",
        action="store_true",
        help=f"pass -DCMAKE_POLICY_VERSION_MINIMUM={POLICY_MINIMUM} (CMake 4.x vs old 3rdparty)",
    )
    parser.add_argument("--print-config", action="store_true", help="print resolved paths and exit")
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    abis = tuple(abi.strip() for abi in args.abi.split(",") if abi.strip())
    out_root = Path(args.out).expanduser().resolve()

    print(f"OpenCV   {OPENCV_VERSION} (tag commit {OPENCV_TAG_COMMIT})")
    print(f"output   {out_root}")

    if args.check:
        missing = [path for path in expected_artifacts(out_root, abis) if not path.is_file()]
        if missing:
            for path in missing:
                print(f"MISSING {path}")
            print(f"FAIL: {len(missing)} artifact(s) missing; run tools/build_opencv.py")
            return 1
        print(f"OK: {len(expected_artifacts(out_root, abis))} artifacts present for {', '.join(abis)}")
        return 0

    sdk = find_sdk(args.sdk)
    ndk_dir = pick_sdk_subdir(sdk, "ndk", args.ndk)
    cmake_dir = pick_sdk_subdir(sdk, "cmake", args.cmake_dir)
    cmake = tool_path(cmake_dir, "cmake")
    ninja = tool_path(cmake_dir, "ninja")
    toolchain_file = ndk_dir / "build" / "cmake" / "android.toolchain.cmake"
    if not toolchain_file.is_file():
        raise BuildError(f"NDK toolchain file missing: {toolchain_file}")

    default_build = Path("C:/b/mogs/opencv-build") if platform.system() == "Windows" else out_root / "build"
    build_root = Path(args.build_dir).expanduser().resolve() if args.build_dir else default_build
    build_root = build_root / OPENCV_VERSION

    print(f"sdk      {sdk}")
    print(f"ndk      {ndk_dir.name}")
    print(f"cmake    {cmake} ({cmake_dir.name})")
    print(f"ninja    {ninja}")
    print(f"build    {build_root}")
    if args.print_config:
        return 0

    archive = archive_path(out_root)
    if args.verify_only:
        digest = verify_archive(archive)
        print(f"OK: {archive.name} sha256 {digest} matches the pinned value")
        return 0

    if not archive.is_file() or args.force_download:
        archive = download_archive(out_root, force=args.force_download)
    if args.record_checksum:
        digest = sha256_file(archive)
        print(f"sha256({archive.name}) = {digest}")
        print("pin this value in OPENCV_ARCHIVE_SHA256 (tools/build_opencv.py) and ADR 003")
        return 0
    digest = verify_archive(archive)
    print(f"verified {archive.name} sha256 {digest}")
    if args.download_only:
        return 0

    build_root.mkdir(parents=True, exist_ok=True)
    source = unpack_archive(archive, build_root)

    if args.rebuild:
        for abi in abis:
            target = build_root / abi
            if target.exists():
                print(f"removing {target}")
                shutil.rmtree(target)

    summary = []
    for abi in abis:
        metadata = build_abi(
            args, source, build_root, out_root, abi, cmake, ninja, toolchain_file
        )
        summary.append(metadata)
    if args.configure_only:
        print(f"\nconfigured {', '.join(abis)} (no build requested)")
        return 0

    print("\nartifacts:")
    missing = [path for path in expected_artifacts(out_root, abis) if not path.is_file()]
    for abi in abis:
        base = out_root / OPENCV_VERSION / abi
        total = sum(path.stat().st_size for path in (base / "lib").glob("*.a"))
        print(f"  {abi}: {base} ({total / (1024 * 1024):.2f} MB of static archives)")
    if missing:
        for path in missing:
            print(f"MISSING {path}")
        return 1
    print(f"OK: {len(expected_artifacts(out_root, abis))} expected artifacts present")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except BuildError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        sys.exit(1)
    except KeyboardInterrupt:
        print("interrupted", file=sys.stderr)
        sys.exit(130)
