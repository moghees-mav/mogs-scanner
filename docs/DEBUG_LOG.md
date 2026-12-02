# Debug log

One entry per attempt, including failed attempts (AGENT_RULES 8.2). Symptom → hypothesis →
experiment → result. Never delete entries.

Template:

```
## <date> T-xx — <symptom, one line>
- Attempt 1: hypothesis / experiment / result
- Attempt 2: ...
- Resolution: fixed | escalated | abandoned (why)
```

---

## 2026-12-03 T-01 — DSH `workspace-write` sandbox cannot apply its ACL grant

- Symptom: every shell command failed before running with
  `sandbox-local: windows-acl workspace grant failed: Win32Error: SetNamedSecurityInfoW failed (Win32 5)`.
- Attempt 1: hypothesised a transient failure, retried in `danger-full-access`.
  Result: command ran. Not a repo problem; the workspace ACL on `C:\android_dev\mogs` is not
  writable by the agent's sandbox helper.
- Resolution: escalated to human. Standing instruction for this session: ask per command and
  run with `danger-full-access` until the ACL is repaired. Owner action pending.

## 2026-12-03 T-01 — CI run failed with "Process completed with exit code 126"

- Symptom: first GitHub Actions run (`0ba2edb`) failed at step "Build and test"; job annotation:
  `Process completed with exit code 126`. Locally `.\gradlew.bat build test` was green.
- Hypothesis: 126 is "command found but not executable". The repository was created on Windows,
  where `gradlew` has no POSIX execute bit, so `./gradlew` cannot run on the Linux runner.
  (`.gitattributes` sets `gradlew text eol=lf`, so line endings were not the problem, and the
  wrapper-validation step had already passed.)
- Experiment: `git ls-files -s gradlew` printed mode `100644`; after
  `git update-index --chmod=+x gradlew` it prints `100755`.
- Result: mode fixed locally; also bumped `actions/checkout` and `actions/setup-java` to v5 (the
  job annotation flagged v4 as deprecated). Verification is the next CI run — recorded in
  `docs/PROGRESS.md` once it reports green.
