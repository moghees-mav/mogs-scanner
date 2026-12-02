# Human verification queue

Device-only or CI-only checks awaiting a human (AGENT_RULES 4.3, 10). Items are appended with
the slice and commit SHA, and cleared in a batch.

Format:

```
## <slice id> — <commit sha> — Status: OPEN | PASSED | FAILED
1. <exact step>
   Expected: <observable result>
```

---

_No open items._

## Cleared

- **T-01** (commit `ea83dab`): remote created; CI green on `41f587e`; app launched on an emulator and
  verified by the human. Cleared 2026-12-03.
