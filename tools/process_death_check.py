#!/usr/bin/env python3
"""Real process-death check for the T-06 storage slice.

The T-06 acceptance criterion is "kill the process mid-edit; relaunch restores pages and
contours". There is no editor yet, so the same property is proven at the storage boundary with a
real process kill rather than an in-process reopen:

1. build and install the app and its androidTest APK;
2. run ``ProcessDeathSeedTest`` (three pages plus one edited contour, real repository, real files);
3. ``adb shell am force-stop com.mogs.scanner`` and assert the process is gone;
4. relaunch ``MainActivity`` and assert it is resumed (a fresh process);
5. force-stop again, then run ``ProcessDeathVerifyTest`` in a new process and assert the pages,
   ids, order, contours and files are all restored.

Usage (from the repo root, JDK provided through JAVA_HOME as documented in docs/ENVIRONMENT.md):

    python tools/process_death_check.py --serial emulator-5554 \
        --adb "$ANDROID_HOME/platform-tools/adb.exe"

On Windows the Gradle wrapper is ``gradlew.bat``; on other platforms it is ``./gradlew``. Pass
``--skip-build`` to reuse already installed APKs.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

APP_ID = "com.mogs.scanner"
TEST_APP_ID = "com.mogs.scanner.test"
RUNNER = f"{TEST_APP_ID}/androidx.test.runner.AndroidJUnitRunner"
SEED_CLASS = "com.mogs.scanner.storage.ProcessDeathSeedTest"
VERIFY_CLASS = "com.mogs.scanner.storage.ProcessDeathVerifyTest"


class CheckFailure(RuntimeError):
    pass


def run(
    command: list[str],
    *,
    cwd: Path,
    env: dict[str, str],
    check: bool = True,
    echo: bool = True,
) -> str:
    print("+ " + " ".join(command), flush=True)
    result = subprocess.run(
        command,
        cwd=str(cwd),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if echo:
        print(result.stdout, end="", flush=True)
    if check and result.returncode != 0:
        raise CheckFailure(f"command failed with exit code {result.returncode}: {' '.join(command)}")
    return result.stdout


def adb(
    args: list[str],
    *,
    adb_path: str,
    serial: str | None,
    cwd: Path,
    env: dict[str, str],
    check: bool = True,
    echo: bool = True,
) -> str:
    command = [adb_path]
    if serial:
        command += ["-s", serial]
    command += args
    return run(command, cwd=cwd, env=env, check=check, echo=echo)


def pid_of(adb_path: str, serial: str | None, cwd: Path, env: dict[str, str]) -> str:
    # `pidof` exits 1 when no process matches, which is the normal "process is dead" answer.
    output = adb(
        ["shell", "pidof", APP_ID],
        adb_path=adb_path,
        serial=serial,
        cwd=cwd,
        env=env,
        check=False,
        echo=False,
    ).strip()
    return output


def instrument(
    test_class: str,
    *,
    adb_path: str,
    serial: str | None,
    cwd: Path,
    env: dict[str, str],
) -> None:
    output = adb(
        [
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "class",
            test_class,
            RUNNER,
        ],
        adb_path=adb_path,
        serial=serial,
        cwd=cwd,
        env=env,
    )
    if "OK (" not in output or "FAILURES!!!" in output or "INSTRUMENTATION_FAILED" in output:
        raise CheckFailure(f"{test_class} did not pass; see the instrumentation output above")
    print(f"OK: {test_class} passed", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--adb", default="adb", help="path to adb (default: adb on PATH)")
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"), help="device serial")
    parser.add_argument("--java-home", default=None, help="JAVA_HOME for the Gradle build")
    parser.add_argument("--skip-build", action="store_true", help="reuse the installed APKs")
    parser.add_argument(
        "--gradle",
        default=None,
        help="Gradle wrapper to run (default: gradlew.bat on Windows, ./gradlew elsewhere)",
    )
    args = parser.parse_args()

    root = Path(__file__).resolve().parent.parent
    env = os.environ.copy()
    if args.java_home:
        env["JAVA_HOME"] = args.java_home
    if args.serial:
        env["ANDROID_SERIAL"] = args.serial

    gradle = args.gradle
    if gradle is None:
        gradle = str(root / ("gradlew.bat" if os.name == "nt" else "gradlew"))

    try:
        devices = run([args.adb, "devices"], cwd=root, env=env)
        if args.serial and args.serial not in devices:
            raise CheckFailure(f"device {args.serial} is not attached")

        if not args.skip_build:
            run(
                [gradle, ":app:assembleDebug", ":app:assembleDebugAndroidTest", "--no-daemon", "--console=plain"],
                cwd=root,
                env=env,
            )
        app_apk = root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        test_apk = root / "app" / "build" / "outputs" / "apk" / "androidTest" / "debug" / "app-debug-androidTest.apk"
        for apk in (app_apk, test_apk):
            if not apk.is_file():
                raise CheckFailure(f"missing APK: {apk}")
        if not args.skip_build:
            adb(["install", "-r", "-t", str(app_apk)], adb_path=args.adb, serial=args.serial, cwd=root, env=env)
            adb(["install", "-r", "-t", str(test_apk)], adb_path=args.adb, serial=args.serial, cwd=root, env=env)

        print("\n[1/4] seeding three pages in the first process", flush=True)
        instrument(SEED_CLASS, adb_path=args.adb, serial=args.serial, cwd=root, env=env)

        print("\n[2/4] force-stopping the app (real process death)", flush=True)
        adb(["shell", "am", "force-stop", APP_ID], adb_path=args.adb, serial=args.serial, cwd=root, env=env)
        if pid_of(args.adb, args.serial, root, env):
            raise CheckFailure("the app process is still alive after force-stop")
        print("process is gone after force-stop", flush=True)

        print("\n[3/4] relaunching MainActivity", flush=True)
        start_output = adb(
            ["shell", "am", "start", "-W", "-n", f"{APP_ID}/.MainActivity"],
            adb_path=args.adb,
            serial=args.serial,
            cwd=root,
            env=env,
        )
        if "Status: ok" not in start_output:
            raise CheckFailure("MainActivity did not start")
        resumed = adb(
            ["shell", "dumpsys", "activity", "activities"],
            adb_path=args.adb,
            serial=args.serial,
            cwd=root,
            env=env,
            echo=False,
        )
        if f"{APP_ID}/.MainActivity" not in resumed:
            raise CheckFailure("MainActivity is not in the activity dump after relaunch")
        relaunched_pid = pid_of(args.adb, args.serial, root, env)
        if not relaunched_pid:
            raise CheckFailure("the relaunched app has no process id")
        print(f"relaunched app pid: {relaunched_pid}", flush=True)
        adb(["shell", "am", "force-stop", APP_ID], adb_path=args.adb, serial=args.serial, cwd=root, env=env)

        print("\n[4/4] verifying the restored pages in a new process", flush=True)
        instrument(VERIFY_CLASS, adb_path=args.adb, serial=args.serial, cwd=root, env=env)

        print(
            "\nPASS: three pages and their contours (including the edited contour) survived a real "
            "process kill",
            flush=True,
        )
        return 0
    except CheckFailure as failure:
        print(f"\nFAIL: {failure}", file=sys.stderr, flush=True)
        return 1


if __name__ == "__main__":
    sys.exit(main())
