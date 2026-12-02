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
