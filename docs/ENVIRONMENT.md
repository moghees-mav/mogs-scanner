# Environment

Detected at session start on 2026-12-03, after the project moved. Re-check at the start of every
session (AGENT_RULES Section 15).

## Host

| Item | Value |
|---|---|
| OS | Microsoft Windows 10 IoT Enterprise LTSC, 10.0.19044 (64-bit) |
| Shell | Windows PowerShell 5.1.19041.3031 (Desktop edition) — **not** pwsh 7, **not** bash |
| Gradle wrapper invocation | `.\gradlew.bat <tasks>` (bash-style `./gradlew` does not apply here) |
| Path separators | Native Windows form for commands; forward slashes in files and scripts |
| Repo path | `C:\Users\MAV-LAPTOP\Downloads\ANDROID APP DEV\mogs` |
| Repo path length | 50 characters, and it contains a space — native staging goes to `C:/b/mogs` (ADR 002) |
| RAM | ~15.8 GB (last recorded; WMI is blocked by the session sandbox) |
| Free space on `C:` | 16.5 GB at session start |
| PowerShell quirks | `&&` chaining is not available; run one command per line |

## Toolchain

| Item | Value |
|---|---|
| JDK | `C:\Program Files\Android\Android Studio\jbr` (Java 25.0.4.1) |
| `JAVA_HOME` | **Not set in the shell.** Set it per command: `$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'` before running Gradle |
| `java` on PATH | No — never assume `java` resolves |
| Android SDK | `C:\Users\MAV-LAPTOP\AppData\Local\Android\Sdk` (via `local.properties`, untracked) |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | Not set — use `local.properties` / `sdk.dir`, not env vars |
| Platform SDKs installed | android-36, android-37.0 |
| Build tools | 36.0.0, 36.1.0 |
| CMake (SDK) | 4.1.2 (`cmake;4.1.2`) |
| NDK (SDK) | 30.0.16248370 (r30, only one installed) |
| `cmdline-tools` | **Not installed** (`sdkmanager` unavailable) — request approval before installing |
| Emulator | AVD `Medium_Phone_API_36.1`, attached as `emulator-5554` (API 36, x86_64, 4 KB pages) |
| Emulator UI quirk | After instrumented runs (and sometimes on a fresh headless boot) Pixel Launcher/System UI ANRs, and its dialog covers the app; `uiautomator dump` also blocks while the live camera preview is animating. Workaround used in T-06: `am force-stop com.google.android.apps.nexuslauncher`, then `screencap` + `input tap` at coordinates read from the screenshot. A clean emulator reboot fixed it for the final UI smoke. |
| `adb` on PATH | No — use `C:\Users\MAV-LAPTOP\AppData\Local\Android\Sdk\platform-tools\adb.exe` |
| Physical device | **Xiaomi M2101K7BG** (`DAFYWCWGINK78DCA`), Android 12 / SDK 31, arm64-v8a — attached at the T-05 session (2026-12-04) |
| Device logcat quirk | MIUI **hides the app's own `Log.d` lines** from `adb logcat`; debug output on this phone must be read from the UI (e.g. `uiautomator dump`) or with `run-as` tooling |
| Device install quirk | MIUI accepts `adb install -r` for the **existing** `com.mogs.scanner` package, but rejects a **new** package (e.g. the library androidTest APK) with `INSTALL_FAILED_USER_RESTRICTED: Install canceled by user`; AGP's test engine then fails with a missing `INSTALL_GRANT_RUNTIME_PERMISSIONS`. Run connected tests with `ANDROID_SERIAL=emulator-5554`. |
| Device input quirk | `adb shell input tap/keyevent` fails (`SecurityException: Injecting to another application requires INJECT_EVENTS`), so the UI cannot be driven from the host; `uiautomator dump` still reads it. |
| Device rotation quirk | `settings put system user_rotation` is denied (`WRITE_SETTINGS`), but `adb shell wm user-rotation lock 0|1` / `free` works and is how the landscape measurements were taken. |
| Emulator camera | Virtual-scene camera; CameraX reports 4:3 `1280x960` max for the three-stream combination |
| Python | `python` 3.10.11; `py` 3.11.5 |
| Git | 2.52.0.windows.1 |

## Build system (pinned)

| Item | Value |
|---|---|
| Gradle | 9.6.0 (wrapper distribution pinned with SHA-256) |
| AGP | 9.5.3 |
| Kotlin | 2.2.10 (built-in Kotlin support in AGP 9; `org.jetbrains.kotlin.android` is not applied) |
| compileSdk / targetSdk | 37 |
| minSdk | 26 (spec 2.1, non-negotiable) |
| Java compile target | 11 |
| Gradle flags | configuration cache enabled in `gradle.properties` |

## Native build (T-02a)

| Item | Value |
|---|---|
| NDK | 30.0.16248370, used explicitly by `:core:imaging` (`ndkVersion`) |
| CMake | 4.1.2, selected by `:core:imaging` (`externalNativeBuild.cmake.version`) |
| C++ standard | C++17 |
| STL | `c++_shared` |
| Dev ABIs (debug) | `arm64-v8a`, `x86_64` |
| Release ABIs | `arm64-v8a`, `x86_64` (T-02b deviation from ADR 002 — see ADR 003; needs approval) |
| CMake staging (Windows) | `C:/b/mogs` (`externalNativeBuild.cmake.buildStagingDirectory`) |

## OpenCV build (T-02b)

| Item | Value |
|---|---|
| Pinned version | 4.14.0 (tag commit `0654a42e…`, archive SHA-256 pinned in the script) |
| Build script | `tools/build_opencv.py` (Python 3.10+; the only supported way to produce the libraries) |
| Artifacts | `third_party/opencv-android/4.14.0/<abi>/{include,lib,opencv-build.json}` (git-ignored) |
| OpenCV CMake staging | `C:/b/mogs/opencv-build/4.14.0` (short path, same reason as ADR 002) |
| Download cache | `third_party/opencv-android/downloads/opencv-4.14.0.zip` (96.6 MB, checksum-verified) |
| Windows note | the file sandbox denies writes outside the repo, so the OpenCV build needs escalated access to reach `C:/b` |

## Network

| Item | Value |
|---|---|
| `dl.google.com:443`, `github.com:443`, `codeload.github.com:443` | TCP reachable |
| Shell TLS (`git`, `Invoke-WebRequest`, `curl.exe`) | **broken on this host** — `git pull` fails with `schannel: AcquireCredentialsHandle failed: SEC_E_NO_CREDENTIALS` and `Invoke-WebRequest` fails on receive, so git network operations must be done by the human (Android Studio). |
| Python HTTPS (`urllib`) | **works** (OpenSSL, not schannel) — this is how `tools/build_opencv.py` downloads the archive. |
| Gradle dependencies | `dl.google.com` is reachable; the Gradle cache was cold for most Android/AndroidX artifacts, so first builds download dependencies. |

## Shell and script policy

- Project scripts must be Gradle tasks or Python (AGENT_RULES 15.3). Bash-only scripts are not
  acceptable on this host.
- No `&&`, `||`, `export`, or process substitution in documented commands.
- Use `Test-Path` rather than `ls`-style assumptions when checking for files.
