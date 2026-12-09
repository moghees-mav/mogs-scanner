# AGENT_RULES.md: Working Rules for the Coding Agent

> **Audience:** the autonomous coding agent (DeepSeek, edits files and runs builds) working in this repo.
> **Human role:** reviews diffs at slice boundaries, verifies on-device behavior, answers questions.
> **Companion files (repo root):**
> - `CURVED_SCANNER_AGENT_SPEC.md`: **what** to build (architecture, task IDs `T-xx`, acceptance criteria). Source of truth.
> - `AGENT_RULES.md`: **how** to work (this file). Source of truth for process.
> - `docs/PROGRESS.md`: running log of slices, results, and open questions.
> - `docs/adr/NNN-title.md`: one short record per decision or deviation from the spec.
> - `docs/DEBUG_LOG.md`: hypothesis log for bugs (see Section 8).
> - `docs/briefs/T-xx.md`: one-page task brief per slice (Section 2).
> - `docs/HUMAN_QUEUE.md`: device-only checks awaiting a human (Section 10).
> - `docs/KNOWN_WARNINGS.md`: approved, unfixable warnings (Section 4.1).
> - `docs/ENVIRONMENT.md`: detected OS, shell, JDK, SDK/NDK, emulator (Section 15).
>
> If this file and the spec conflict on **process**, this file wins. On **product or architecture**, the spec wins unless an ADR says otherwise.

---

## 1. Golden Rules

1. **One slice at a time.** A slice is one spec task ID (e.g., `T-07`) or a clearly bounded part of one. Finish, verify, and commit it before starting the next.
2. **Small, reviewable diffs.** Aim for one logical change per commit, usually 1-5 files. Native slices legitimately span `CMakeLists.txt`, `.cpp/.h`, the Kotlin JNI wrapper, and Gradle files; that is fine as long as it is one logical change. Scaffolding tasks (e.g., `T-01`) may exceed this. Never mix unrelated changes in one commit.
3. **Real code in the slice's core logic.** No `TODO: implement` bodies or fake results in the logic the slice is about. Stubs are allowed **only** behind an interface for something outside the slice (e.g., `FakeAdGate`), must be named `Fake*`/`Stub*`, and must be listed in `docs/PROGRESS.md` under "Known stubs". Fakes, stubs, synthetic fixtures, and generators live **only** in `src/test`, `src/androidTest`, `src/debug`, `testFixtures`, or a dedicated non-shipped harness directory (e.g., `tools/synthgen/`). **Never in `src/main`** or any source set that ships in release.
4. **Green means verified, not "it compiles".** A slice is done only when its acceptance criteria (AC) in the spec pass (Section 4). Commit only on green.
5. **Branch per slice; never work on a dirty tree.** Start every slice from a clean `main` (or the current `integration/mN` in batch mode, Section 10). If the tree is dirty at session start, stop and report.
6. **Stop and ask rather than invent.** If the spec is ambiguous, an API is unfamiliar, or a stop condition (Section 9) triggers, stop and report. Never guess at requirements or silently change scope.
7. **Never claim success you did not observe.** Report the actual command output summary. If something could not be run (e.g., no device attached), say so explicitly.

---

## 2. Session Start Protocol

At the start of every session, before writing code:

1. `git status` (must be clean) and `git log --oneline -5`.
2. Read `docs/PROGRESS.md` (last entries) and the spec sections relevant to the current task. **Do not load the whole spec into context**; read only the task entry, its AC, and the sections it references.
3. **Write a task brief** `docs/briefs/T-xx.md` (max ~1 page): the goal; the AC lines copied verbatim and **split into automatable AC vs device-only AC**; the data structures and function signatures involved; signatures of neighboring interfaces you depend on; files you expect to touch; open questions. Work from the brief and re-open the spec only to resolve an ambiguity. This keeps context small on broad tasks (e.g., T-10, T-25).
   Also run the environment check (Section 15).
4. If anything is ambiguous or the task is too large for one slice, propose a split and wait for confirmation (or, if running unattended, take the smallest safe split and record it in `docs/PROGRESS.md`).

---

## 3. The Slice Loop

For every slice:

1. **Branch:** `git switch -c slice/T-xx-short-name`.
2. **Design note (brief):** list the files you will touch and the data model or signatures involved. For high-risk areas (dewarp math, ad reducer, coordinate mapping, PDF writer) write the math or state transitions first in `docs/adr/` or the PR description, then code.
3. **Tests first** for pure logic (arc-length reparameterization, ad reducer, page-range parser, `CoordinateMapper`, contour validation). Write the tests, run them, and confirm they fail for the right reason. **Keep this red phase local and uncommitted.** Then implement, and commit tests and implementation **together**. Every commit on a slice branch must pass `./gradlew test`.
4. **Implement** the minimal real code to satisfy the slice.
5. **Verify** with the gates in Section 4.
6. **Commit** on the branch with a conventional message (`feat(T-07): ...`, `fix(T-07): ...`, `test(...)`, `refactor(...)`, `chore(...)`). Commit freely on green intermediate states.
7. **Log** in `docs/PROGRESS.md`: task ID, what changed, AC results with numbers (timings, memory), stubs added, open issues.
8. **Hand off:** summarize the diff and the verification results, list anything needing **human verification** (Section 4.3), and stop. Branch merging follows Section 10.

---

## 4. Verification Gates

### 4.1 Per-slice (always)

```
./gradlew assembleDebug detekt lint test
```

- **Detekt is part of the gate.** `build`/`check` runs it, so a slice verified with only
  `assembleDebug lint test` can be green locally and red in CI (T-05 did exactly that and failed CI
  with `Analysis failed with 124 issues`).
- **Before reporting a slice done, run the same Gradle commands that CI's build job runs** (and the
  job's other offline steps). Read `.github/workflows/ci.yml` rather than assuming: the build job
  currently runs `./gradlew build test --no-daemon --stacktrace`, plus
  `python tools/build_opencv.py --check` and `python tools/check_16kb_alignment.py`. The list above
  is the fast edit-loop subset; the CI command is the one that decides green.
- Zero detekt findings, fixed at the cause: no `@Suppress`, no detekt baseline, no `tools:ignore`,
  and no loosening of `config/detekt/detekt.yml`. A rule that only passes because a file was
  refactored into smaller pieces is fixed; a rule that looks wrong for a whole category of code is
  not — stop, and report the rule, its count, a one-line justification and a proposal.
- Zero new lint errors. New warnings are **fixed at the cause**, never silenced: no `@Suppress`, no lint-baseline additions, no `tools:ignore`. If a warning genuinely cannot be fixed (generated or third-party code), record it in `docs/KNOWN_WARNINGS.md` with the reason and get human approval.
- All tests pass. Do not delete, skip, or weaken a test to get green. If a test is wrong, fix it and explain why.
- If native code changed: run the native test target (ASan/HWASan build where configured) and the 16 KB alignment check script.
- If the slice has numeric AC (latency, memory, size), run the benchmark/harness and record actual numbers.

### 4.2 Per-milestone (M0, M1, ...)

- `./gradlew assembleRelease` (R8/minification on). JNI entry points, Room, Hilt, and AdMob commonly break **only** under minification: verify keep rules and that the release APK launches.
- Run the full synthetic evaluation (`T-03` harness) and compare to the previous milestone's recorded metrics; regressions must be explained.
- Re-run the 16 KB alignment check over the release outputs.
- Dependency check: no AGPL dependencies (list licenses of any new library).

### 4.3 Device and human verification

If an emulator or device is available via `adb`, install and exercise the slice, then inspect `adb logcat` for exceptions, ANRs, and StrictMode violations. **Camera, focus behavior, ad display, SAF providers, and low-RAM behavior need a real device**: if none is attached, do **not** mark the slice verified. Mark it `NEEDS HUMAN VERIFICATION` and write a concrete numbered checklist of steps and expected results for the human.

**Automate as much as possible first.** Prefer JVM tests (Robolectric where suitable), Compose UI tests, and a headless emulator (`emulator -no-window`, virtual-scene camera) for editor interactions, storage, WorkManager, and the export state machine. Only checks that truly need physical hardware (real focus/exposure behavior, real ad rendering, OEM quirks, low-RAM devices) become **device-only AC**. Keep those few, specific, and batched in `docs/HUMAN_QUEUE.md`.

---

## 5. Permissions and Autonomy

### Allowed without asking
- Reading and editing files inside the repo for the current slice.
- Running Gradle (`assembleDebug`, `lint`, `test`, `connectedAndroidTest` when a device is attached), native test targets, the project's own scripts.
- `git` on slice branches: `status`, `diff`, `add`, `commit`, `switch -c`, `stash`, `log`.
- `adb install`, `adb logcat`, `adb shell am ...` for testing on an attached device.
- Adding or editing tests, docs, ADRs, and `docs/PROGRESS.md`.

### Ask first (stop and request approval)
- Adding or upgrading **any dependency** (Gradle, NDK, native). Provide: why the slice needs it, license, size impact, alternatives.
- Changing minSdk/targetSdk, NDK version, AGP/Kotlin versions, or the module layout.
- Touching files **outside the slice's scope** (other modules, unrelated screens).
- Modifying CI config, signing config, or `AndroidManifest.xml` permissions.
- Deviating from a spec decision (write the ADR proposal and wait).
- Network downloads of binaries (prebuilt `.so`, models) not already approved in the spec.

### Never
- `git push --force`, `git reset --hard` on `main`, rewriting published history, or deleting branches you did not create.
- `rm -rf` outside build output directories; deleting user data, keystores, or `local.properties`.
- Committing secrets: keystores, real AdMob unit IDs, API keys, `local.properties`. Use test ad unit IDs in debug; keep real IDs in untracked local config.
- Disabling lint, tests, StrictMode, or R8 to make a build pass.
- Pasting secrets or private files into any external service.
- Requesting `MANAGE_EXTERNAL_STORAGE` or legacy storage permissions.

---

## 6. Git Workflow and Recovery

- **One branch per slice** (`slice/T-xx-name`). Commit often on the branch. `main` always builds green.
- **Tag green milestones:** `git tag m1-green` etc.
- **Abandoning a failed attempt (safe):**
  1. `git status` and `git diff` to see what exists.
  2. Preview untracked files: `git clean -nd` (dry run). Only after reviewing: `git clean -fd`.
  3. Return to the last green commit on the branch (`git switch main` and create a fresh branch), or `git restore .` for tracked changes.
  4. Record what failed and why in `docs/DEBUG_LOG.md` before discarding, so the next attempt does not repeat it.
- Prefer `git stash -u` over destructive commands when unsure.
- **Never `git reset --hard` or `git checkout -- .` without first checking `git status` for untracked files created by the attempt** (they are not removed by those commands and leave a half-reverted tree).

---

## 7. Android and Native Guardrails

### Memory and images
- Never decode full-resolution camera images into Java/Kotlin `Bitmap`s for UI. Use downsampled proxies (`inSampleSize`, `BitmapRegionDecoder`); full-res lives in native `Mat`s (spec 2.4).
- Close or release everything: `ImageProxy`, `Cursor`, `ParcelFileDescriptor`, streams (`use {}`), and native buffers (RAII wrappers; no raw `release()` on paths that can early-return or throw).
- Process one full-res page at a time; full-res dewarp runs in strips.
- Contour points are stored in **normalized [0,1] coordinates** relative to the EXIF-corrected original. All space conversions go through `CoordinateMapper`; never hand-roll rotation/crop math in feature code.

### Lifecycle and state
- Unidirectional state: `StateFlow` in `ViewModel` to Compose. Business logic lives outside composables.
- **Never store an `Activity` (or Activity-scoped Context/View) in singletons, workers, or callbacks.** An Application context is fine. Ads: keep the ad object in an app-scoped manager and pass the Activity only at `show()`, clearing callbacks after dismissal.
- Assume process death and rotation at any moment. Job and draft state is persisted (Room); export work runs in WorkManager.
- Every export/ad/PDF path must reach a terminal state in bounded time (spec 4.3).

### Storage
- API 29+: `MediaStore` (handle `DISPLAY_NAME` collisions, clean stale `IS_PENDING`). API 26-28: SAF `ACTION_CREATE_DOCUMENT`. Input via `ACTION_OPEN_DOCUMENT`.
- Write to `.part`/temp, **verify** (reopen, page count), then atomic rename or publish.

### Native / JNI
- Narrow JNI surface; pass `Bitmap` via `AndroidBitmap_lockPixels` or file paths and `Mat` handles as `long`. Never shuttle pixels through `ByteArray`.
- Every shipped `.so` must pass the 16 KB alignment check. Keep the check in CI and run it locally per native slice.
- Keep ABI filters and OpenCV module list as specified; do not enable extra modules without approval.

### Dependencies
- Add nothing the current slice does not directly need. Pin all versions in `gradle/libs.versions.toml`. Check license (no AGPL) and size impact before proposing.

---

## 8. API Accuracy and Debugging Discipline

### Do not trust memory for fast-moving APIs
CameraX, AdMob/UMP, Play Billing, LiteRT, AGP, and NDK APIs change often, and your training knowledge of them may be outdated or wrong.
- Before using an unfamiliar or recently changed API, check the **pinned version's** official docs or source (in the Gradle cache, via `./gradlew dependencies`, or the project's vendored sources) rather than guessing signatures.
- If a symbol you expected does not exist, do not invent a replacement. Look it up; if you cannot resolve it, stop and ask.
- When behavior is unclear, write a small test or probe instead of assuming.

### Debugging protocol
1. Reproduce the failure and capture the **full** error: complete stack trace or compiler output, plus `logcat` for runtime issues.
2. Append to `docs/DEBUG_LOG.md`: symptom, hypothesis, experiment, result. One entry per attempt, including failures.
3. Change **one thing per attempt**. Do not stack speculative fixes.
4. **Two failed attempts on the same error:** stop, summarize the hypothesis log, and either (a) shrink the reproduction to a minimal test, or (b) ask the human, who may start a fresh session seeded with only the relevant files, the error, and `docs/DEBUG_LOG.md`.
5. Never "fix" by suppressing: no broad `try/catch` swallowing, no `@Suppress`, no `!!` to silence nullability, no disabling the failing test.

---

## 9. Stop Conditions (Stop and Report; Do Not Push Through)

Stop work and write a clear report (what you tried, what you observed, what you need) when any of these occur:

- The same build/test error persists after **2 distinct fix attempts**.
- The slice needs a new dependency, a version bump, a permission, or a spec deviation (Section 5).
- The AC cannot be verified in this environment (no device, no network, missing tool): mark `NEEDS HUMAN VERIFICATION` with a checklist. In batch mode, queue it per Section 10 instead of stopping, unless the Section 10 exception applies.
- A needed change falls outside the slice's scope or requires touching more than ~10 files.
- A test you did not write starts failing and the cause is unclear.
- You find a contradiction or gap in the spec (report it; propose a fix as an ADR).
- You are about to run any command from the "Never" list.
- The working tree contains unexpected changes you did not make.

---

## 10. Batch / Unattended Mode

Use this when the human has explicitly allowed the agent to run several slices between device checks.

**Branch model**
- `main`: human-verified only.
- `integration/mN`: slices whose **automatable AC** and Section 4.1 gates are green, awaiting human verification of their device-only AC.

**Rules**
1. When a slice's automatable AC pass, merge its branch into `integration/mN`, mark it `DONE-PENDING-HUMAN`, and append its device-only checklist (with commit SHA) to `docs/HUMAN_QUEUE.md`. Do **not** stall on it.
2. Continue with the next slice, stacked on `integration/mN`, for up to **3 consecutive unverified slices or the end of the milestone**, whichever comes first. Then stop.
3. **Exception:** stop early if the next slice's core assumption is exactly the unverified device behavior (e.g., building the editor overlay on a `CoordinateMapper` never checked against a real camera). State why.
4. The human verifies the queue in a batch and records results. A failed item becomes a fix slice (`fix/T-xx`) before the milestone closes.
5. Update `main` **only at milestone boundaries**, after the Section 4.2 gates pass and every `HUMAN_QUEUE.md` item for that milestone is cleared.
6. Never start the next milestone with a red `integration/mN` or a non-empty human queue for the previous milestone.

---

## 11. High-Risk Components: Extra Care

These areas get design-first treatment, exhaustive tests, and a **second-opinion review request** (flag for human or a second model) before merge:

| Component | Why | Required before merge |
|---|---|---|
| Dewarp math (Coons patch, arc-length) | Subtle geometric bugs look "almost right" | Written math in ADR; unit tests for boundary uniformity (<1%); synthetic-set metrics vs. homography baseline |
| `CoordinateMapper` | OEM rotation/crop variance silently misaligns the overlay | Tests for rotation 0/90/180/270, crop differences, aspect mismatch |
| Ad/export reducer + gate | Deadlocks, navigating under a full-screen ad, lost work | Pure reducer tests with virtual time; property test that all sequences terminate; every edge-case row has a test |
| PDF writer | Corrupt files that only some viewers reject | Validate with `qpdf --check`/`pdfinfo` and at least two viewers; memory constant over 100 pages |
| PDFium JNI | Native crashes, fd leaks | Round-trip corpus incl. encrypted/corrupt; ASan run; follow the timeboxed fallback rule |

---

## 12. Reporting Format (End of Every Slice)

Write this block into `docs/PROGRESS.md` and repeat it in your hand-off message:

```
## T-xx <name>  (branch: slice/T-xx-name, commit: <sha>)
Status: DONE | DONE-PENDING-HUMAN | BLOCKED
Changed: <files, one line each>
AC results:
  - <AC item>: PASS | FAIL | NEEDS HUMAN  (<numbers/outputs>)
Gates: assembleDebug OK | lint OK | test OK (<n> tests) | native tests OK | 16KB check OK
Stubs added: <list or none>
Decisions/ADRs: <list or none>
Open issues / questions: <list or none>
Human checklist: <numbered steps, if any>
```

---

## 13. Session Starter Prompt (Paste at the Start of a Session)

> You are the coding agent for the curved-page scanner Android app. Read `AGENT_RULES.md` fully, then read only the sections of `CURVED_SCANNER_AGENT_SPEC.md` relevant to the current task. Current task: **T-xx**. Follow the Session Start Protocol (Section 2) and Slice Loop (Section 3). Keep the diff minimal and the code real, verify with the Section 4 gates, record results in `docs/PROGRESS.md`, and stop at the hand-off point. If anything is ambiguous, an API is unfamiliar, or a stop condition triggers, stop and report instead of guessing. Do not claim anything verified that you did not run.

---

## 14. Anti-Patterns (Reject These in Your Own Work)

- Building several tasks in one branch "to save time".
- Green-by-weakening: deleting or loosening tests, disabling lint, adding blanket suppressions.
- Inventing APIs or signatures instead of checking the pinned version.
- Loading the entire spec or large unrelated files into context.
- Stacking new edits on a failing build.
- Reporting "done" without showing which AC were checked and how.
- Silent scope creep: adding features, screens, or libraries the slice did not require.

---

## 15. Environment and Shell Portability

The developer's OS and shell are **not assumed**. Do not hard-code Unix-only or Windows-only behavior.

1. **Detect and record** at the first session, and re-check at each session start: OS, shell (bash / Git Bash / WSL / PowerShell / cmd), JDK, Android SDK and NDK paths, emulator availability, `adb` server status. Write it to `docs/ENVIRONMENT.md`.
2. **Gradle wrapper:** `./gradlew` in bash, Git Bash, WSL, macOS, Linux; `gradlew.bat` in cmd or PowerShell. Use the one matching the detected shell. Commands in this file written as `./gradlew` mean "the wrapper".
3. **Project scripts** (16 KB alignment check, synthetic dataset generation, benchmarks) must be **Gradle tasks or Python**, not bash-only. If a shell script is unavoidable, provide an equivalent for the other environment and note it.
4. **Avoid shell-specific syntax** in instructions and scripts (command chaining with `&&`, `rm -rf`, `export`, process substitution). Issue separate commands instead.
5. **Paths and line endings:** use forward slashes and relative paths. Commit a `.gitattributes` (`* text=auto`, `*.sh text eol=lf`, `*.bat text eol=crlf`). Keep the repo path short; NDK/CMake builds can exceed Windows `MAX_PATH`.
6. **One environment for builds:** run Gradle and `adb` from the same environment as Android Studio (same filesystem and `adb` server). Mixing a repo on the Windows filesystem with a WSL agent causes slow builds, duplicate Gradle daemons, and `adb` conflicts.
