# Environment

Detected at the first session (2026-12-03). Re-check at the start of every session
(AGENT_RULES Section 15).

## Host

| Item | Value |
|---|---|
| OS | Microsoft Windows 10 IoT Enterprise LTSC, 10.0.19044 |
| Shell | Windows PowerShell 5.1.19041.3031 (Desktop edition) — **not** pwsh 7, **not** bash |
| Gradle wrapper invocation | `.\gradlew.bat <tasks>` (bash-style `./gradlew` does not apply here) |
| Path separators | Native Windows form for commands; forward slashes in files and scripts |
| Repo path | `C:\android_dev\mogs` (short path; keep it) |
| RAM | 15.8 GB |
| Free space on `C:` | ~12 GB at session start (watch this: OpenCV/NDK/emulator downloads are large) |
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
| CMake (SDK) | 4.1.2 |
| NDK (SDK) | 30.0.16248370 (only one installed) |
| `cmdline-tools` | **Not installed** (`sdkmanager` unavailable) — request approval before installing |
| Emulator system images | android-36.1 |
| Physical device | None attached at session start (`adb devices` empty) |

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

## Network

`dl.google.com:443` reachable; the Gradle cache was cold for most Android/AndroidX artifacts, so
the first builds download dependencies.

## Shell and script policy

- Project scripts must be Gradle tasks or Python (AGENT_RULES 15.3). Bash-only scripts are not
  acceptable on this host.
- No `&&`, `||`, `export`, or process substitution in documented commands.
- Use `Test-Path` rather than `ls`-style assumptions when checking for files.
