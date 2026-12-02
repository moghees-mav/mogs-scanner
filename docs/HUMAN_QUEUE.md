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

## T-01 — commit 489c637 — Status: OPEN

1. Create a GitHub (or equivalent) remote for this repo, push `main`, and open the "CI" workflow
   run for the pushed commit.
   Expected: the `build-and-test` job is green; it runs the Gradle wrapper `build` and `test`
   tasks and uploads no artifacts of interest.
2. Confirm the workflow triggers on `push` to `main` and on `pull_request`.
   Expected: two runs appear for a test PR (push + PR), both green.
3. Install the app on a device or emulator and launch it once (verifies the Hilt graph and the
   Compose theme at runtime, not just at compile time).
   Expected: app launches to a "MOGS" screen with no crash and no Hilt error in logcat.
4. After the three items above pass, merge the slice into `main`:
   `git switch main` then `git merge --ff-only slice/T-01-repo-ci`.
   Expected: `main` now has the two T-01 commits; `git log --oneline` shows `489c637` and
   `41832d0`. (`main` is currently unborn: the slice branch holds the entire history because the
   repository was initialised in this slice.)
