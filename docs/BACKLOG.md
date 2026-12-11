# Backlog

Long-lived work that is deliberately **not** in the current slice. Each entry names the decision
or slice that should pick it up. This file is not a substitute for `docs/HUMAN_QUEUE.md`: device
checks stay there.

## v2 / later

1. **Two-page spread mode.** Treat two facing pages as one contour with a gutter vertex in the top
   and bottom lists, dewarp the spread, then split at the gutter into two output pages. Product
   mode, not part of the single-page MVP.
2. **32-bit `armeabi-v7a` release decision.** OpenCV is currently built for `arm64-v8a` and
   `x86_64` only (ADR 003), so release `abiFilters` exclude 32-bit. Decide before public release
   whether to support low-end 32-bit devices and, if so, build OpenCV for `armeabi-v7a` and
   re-enable it. See the "Release gates" item in `docs/HUMAN_QUEUE.md`.
3. **C2 rectified-arc-length dewarp candidate.** T-04c measured a fidelity improvement but did not
   adopt C2 under the frozen decision rule (ADR 006). Decide at **T-13b** using real photos,
   keeping C0's output-size rule and the spec 3.1 aspect estimate if it is ported.
4. **Move shared thumbnail code out of `:feature:camera`.** `:feature:pages` and the editor reuse
   `PageThumbnails`/EXIF code from `:feature:camera`; a neutral image-preview module (or a move to
   `:core:imaging`) would remove the feature-to-feature edge. Revisit when another feature needs
   the same decode path.
5. **Library version alignment.** The lifecycle/serialization/coroutines lint advisories are
   deliberately pinned to versions compatible with Kotlin 2.2.10. One reviewed upgrade should align
   the Kotlin plugin, serialization, coroutines, core-ktx/activity/compose BOM and clear the
   `NewerVersionAvailable` advisories (see ADR 008 section 2 and `docs/PROGRESS.md`).
6. **Review follow-ups 4-7 from the ADR 005 / `dewarp.cpp` review**, still open in
   `docs/HUMAN_QUEUE.md`: debug-only/test JNI entry points, caching the coarse mesh in `Map`,
   thread-safe `DewarpSession.close`, and a clearer fold-over message. Take them in the next C++
   slice that touches `:core:imaging`.
