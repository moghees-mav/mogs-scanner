# ADR 008 — Page storage: Room schema v1, contour/filter JSON, derived-artifact cache, autosave

Status: accepted for T-06 (slice `slice/T-06-page-storage`). Written **before** the code, as
AGENT_RULES 3.2 requires. This record covers the storage schema and the decisions that shape it;
the screens are thin consumers of the interfaces described here.

## 1. Context

T-06 is storage only. The spec (2.5) gives one line of schema and three rules that must not be
traded away:

- pages are non-destructive editing targets: the captured JPEG is never rewritten, and the contour
  is the editable state;
- drafts survive process death, so room state must be committed, not kept in memory;
- derived artifacts are a **cache**, not user data: the OS may delete them at any time.

The spec AC for this task is "kill the process mid-edit; relaunch restores pages and contours". The
editor does not exist yet (T-07), so this slice verifies the same property at the storage boundary:
a seeded set of pages survives a real process kill and a relaunch.

## 2. Dependencies (the approved additions)

| Artifact | Version | License | Why |
|---|---|---|---|
| `androidx.room:room-runtime` | **2.8.5** | Apache-2.0 | The database; latest stable on `dl.google.com` at the time of writing (`release=2.8.5`). |
| `androidx.room:room-ktx` | 2.8.5 | Apache-2.0 | `suspend` DAO support, `Flow` queries and `withTransaction` for the revision/delete/reorder rules. |
| `androidx.room:room-compiler` | 2.8.5 | Apache-2.0 | KSP processor (the project already uses KSP for Hilt). |
| `androidx.room:room-testing` | 2.8.5 | Apache-2.0 | `MigrationTestHelper` for the migration scaffold; **androidTest only**. |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | **1.9.0** | Apache-2.0 | Contour and filter-spec JSON. |
| Kotlin serialization Gradle plugin | **2.2.10** (project Kotlin pin) | Apache-2.0 | Generates the serializers; the plugin version is the Kotlin version by construction. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | **1.9.0** | Apache-2.0 | Required by the requested `Flow`/`suspend` `PageRepository` API in `:core:model`; see 2.2. |

### 2.1 Why serialization is 1.9.0 and not the newest 1.13.0

"Latest stable" was checked against the pinned compiler, not only against Maven metadata:

| serialization-json | minimum `kotlin-stdlib` (from its Gradle module metadata) |
|---|---|
| 1.9.0 | **2.2.0** |
| 1.10.0 | 2.3.0 |
| 1.11.0 | 2.3.20 |
| 1.12.0 / 1.13.0 | 2.4.10 |

This project is pinned to Kotlin **2.2.10** (T-01/AGENT_RULES 7: no unpinned version bumps). 1.13.0
is the newest release, but consuming it would force the Kotlin stdlib to 2.4.10 and the 2.2.10
compiler cannot read 2.4 metadata. **1.9.0 is the newest stable that is compatible with the pinned
toolchain**, so that is the pin. Bumping it is a separate, reviewed Kotlin-version slice.

### 2.2 The one dependency the approved list did not name: coroutines

The approved list is Room + serialization. `PageRepository` must expose `Flow` and `suspend`
functions in `:core:model`, and that module has no dependency that surfaces
`kotlinx-coroutines-core` (every other module gets it transitively from CameraX/Compose/lifecycle).
It is therefore added to `:core:model` as an `api` dependency, pinned to **1.9.0**, which is the
version the existing graph already resolves for `:app` (`dependencyInsight` output), so the change
does not upgrade anything anywhere. It is 100% Apache-2.0 and adds no artifact the app did not
already ship. This is the only addition beyond the approved list, and it is a direct consequence of
the requested API.

### 2.3 Size and alternatives

Room's runtime adds code to the APK (SQLite itself is the framework's). Measured after the slice
was green (`assembleRelease`/`assembleDebug`, R8 on for release):

| artifact | bytes | note |
|---|---:|---|
| `app-release-unsigned.apk` | 33,748,241 | was 24,133,898 at the T-02b record (not a like-for-like baseline: the T-04/T-05 dewarp JNI is now linked into the release native library, which is the bulk of that delta) |
| `app-debug.apk` | 48,770,700 | debug carries multiple dex files and undeoptimised native symbols |
| `room-runtime-android` AAR | 572,156 | before R8 |
| `room-ktx` AAR | 6,061 | before R8 |
| `sqlite-framework-android` AAR | 60,894 | framework SQLite, no bundled `libsqlite3.so` in either APK |
| `kotlinx-serialization-json-jvm` | 278,414 | 1.9.0 |
| `kotlinx-serialization-core-jvm` | 399,128 | 1.9.0 |

So the slice's own classpath addition is ~1.3 MB of AAR/JARs before shrinking; the release
`classes.dex` is 5,616,400 B and includes the pages UI as well. `lint` reports the three expected
`NewerVersionAvailable` advisories for the deliberately pinned Kotlin serialization plugin 2.2.10,
serialization-json 1.9.0 and coroutines 1.9.0 (§2.1/§2.2), in addition to the six pre-existing
version advisories; they are recorded in `docs/PROGRESS.md`, not suppressed.

Alternatives rejected: SQLDelight/Realm (a different database library, no approval), hand-rolled
JSON with `org.json` (no dependency, but no schema-safe serializers and more parsing code), storing
contours as binary (no human-readable schema, harder migration), and serializing Room entities
directly (couples the wire format to the storage tables).

## 3. Database schema, version 1

Database name `mogs.db`; `exportSchema = true`; schemas committed under `data/schemas/`
(`com.mogs.scanner.data.db.MogsDatabase/1.json`). `fallbackToDestructiveMigration()` is **not**
called anywhere — a missing migration must fail the open, not delete the user's pages. The
migration test scaffold (`MigrationTestHelper`) reads the committed schema as an androidTest asset.

### 3.1 Tables

`projects`

| column | type | constraints |
|---|---|---|
| `id` | TEXT | PRIMARY KEY, not null |
| `name` | TEXT | not null |
| `createdAt` | INTEGER (epoch millis) | not null |

`pages` (spec 2.5: `Page(id, projectId, originalPath, contourJson, filterSpec, rotation, order,
revision)`, plus `createdAt`)

| column | type | constraints |
|---|---|---|
| `id` | TEXT | PRIMARY KEY, not null |
| `projectId` | TEXT | not null, FK -> `projects.id` ON DELETE CASCADE |
| `originalPath` | TEXT | not null, absolute path of the captured JPEG |
| `contourJson` | TEXT | not null, schema in §4 |
| `filterSpecJson` | TEXT | not null, schema in §4 |
| `rotation` | INTEGER | not null, degrees clockwise 0/90/180/270; initial value is the capture EXIF rotation |
| `orderIndex` | INTEGER | not null, 0-based within the project |
| `revision` | INTEGER | not null, starts at 1, bumped by content edits (§5) |
| `createdAt` | INTEGER | not null |
| `contourNeedsReview` | INTEGER (bool) | not null, default 0 — see §4.3 |
| `originalMissing` | INTEGER (bool) | not null, default 0 — see §6.3 |

Index: `index_pages_projectId_orderIndex` on `(projectId, orderIndex)` (the observe/order query).
It is deliberately **not unique**: a reorder transaction rewrites rows one by one, and a uniqueness
race during the rewrite would abort legitimate user actions. Ordering is enforced by the repository,
which validates the id set inside the transaction.

`derived_artifacts` (spec 2.5 keyed by `(pageId, revision, filterHash)`, plus `kind`)

| column | type | constraints |
|---|---|---|
| `pageId` | TEXT | not null, FK -> `pages.id` ON DELETE CASCADE |
| `revision` | INTEGER | not null |
| `filterHash` | TEXT | not null, caller-computed identity of the filter state |
| `kind` | TEXT | not null, e.g. `thumbnail`/`preview` |
| `path` | TEXT | not null, absolute path under `cacheDir/derived/` |
| `bytes` | INTEGER | not null |
| `lastUsedAt` | INTEGER | not null, epoch millis, for LRU |
| — | — | PRIMARY KEY `(pageId, revision, filterHash, kind)` |

Index `index_derived_artifacts_lastUsedAt` for the LRU scan, and
`index_derived_artifacts_pageId_revision` for the revision invalidation.

### 3.2 Why columns beyond the spec's field list

`projectId` and `createdAt` are required by the requested `Page` shape and by ordering/troubleshooting.
`contourNeedsReview` and `originalMissing` are **explicit requirements** ("flag the page
contourNeedsReview", "flag, do not delete the row silently") and a flag that is not persisted would
be lost on the next process start. Both are additive and do not change the spec's field meanings; a
future schema change to the spec's exact list is a migration, not a rewrite of this decision.

## 4. JSON formats

### 4.1 Contour JSON (`pages.contourJson`)

The stored value is the serialization of the existing validated `:core:model.PageContour`
(`top`, `bottom`, optional `left`/`right`, `interp`). `PointF` is encoded as `{x, y}`, and each
coordinate is a normalized `[0,1]` float relative to the EXIF-corrected original (spec 2.4).

```json
{
  "version": 1,
  "top":    [{"x":0.08,"y":0.08},{"x":0.29,"y":0.08},{"x":0.50,"y":0.08},{"x":0.71,"y":0.08},{"x":0.92,"y":0.08}],
  "bottom": [{"x":0.08,"y":0.92},{"x":0.29,"y":0.92},{"x":0.50,"y":0.92},{"x":0.71,"y":0.92},{"x":0.92,"y":0.92}],
  "left": null,
  "right": null,
  "interp": "CENTRIPETAL_CATMULL_ROM"
}
```

- Field order is fixed, unknown fields are ignored on read (forward compatibility), `null` side
  lists are written explicitly. The encoder is deterministic, so "did the contour change?" is a
  string comparison and an unchanged save is a true no-op.
- **Default contour** (new page, and the corrupt fallback): `top`/`bottom` with 5 points each
  (both corners + 3 evenly spaced interior points) at **8%** insets, `left`/`right` null (ruled-only
  mode). This is the spec 3.2 N=5 default and the spec's inset fallback; side points stay null until
  the editor enables them (T-07).
- **Validation on write and read**: `version == 1`; `top`/`bottom` at least 4 points (the model's
  own minimum); every point finite and inside `[0,1]`; `left`/`right`, if present, at least 2
  points; `interp` is the known value. The JSON is size-capped (256 KB) so a corrupt blob cannot
  force an unbounded parse. These checks run before a `PageContour` is constructed, and the model's
  `init` is the second gate.

### 4.2 Filter-spec JSON (`pages.filterSpecJson`)

```json
{"name":"Original","parameters":{}}
```

`name` is the closed set `Original`, `MagicColor`, `BW`, `Grayscale`, `ShadowRemoval`; `parameters`
is a string-to-string map (numeric parameters are formatted by the future filter code; the storage
layer does not impose semantics it cannot verify). Defaults are `Original` and an empty map.
Unknown names or malformed JSON fall back to the default spec; unlike the contour this is not a
user-visible edit, so no review flag is raised.

### 4.3 Corrupt contour handling (no crash, explicit flag)

A page whose `contourJson` fails any check is **read** as the default contour, and the page is
flagged `contourNeedsReview = true` (returned in `Page` and persisted with a one-way, idempotent
UPDATE when the flag was not already set). The row and the original file are never deleted by the
read path. The next successful editor save clears the flag. This is how "a corrupt contour JSON must
not crash" is met without silently rewriting user state.

## 5. Revision semantics

`revision` identifies the *content* of a page: the contour, the filter spec and the rotation.
`sweep`/file flags and `orderIndex` are not content.

- `addPage` starts at revision **1**.
- `updateContour`, `updateFilterSpec` and `updateRotation` read the current row, encode/validate the
  new value, and write `revision + 1` **only if the value changed**; an identical save keeps the
  revision and does not invalidate caches. The read and the conditional write happen inside one
  `withTransaction`, so a concurrent edit cannot lose a bump.
- Reorder and the review/orphan flags do not bump the revision.
- Derived artifacts are keyed by revision, so a bump is what makes stale previews uncacheable
  (§7).

## 6. Files: add, delete, orphan sweep

### 6.1 Identity and `addPage`

T-05 already writes `filesDir/pages/<uuid>/original.jpg`. `addPage(projectId, originalPath,
exifRotation)` uses **that directory name as the page id** when the path has exactly the
`pages/<name>/original.jpg` layout, so the row and the capture directory are one identity and a
future "show the original" needs no mapping. Paths outside that layout get a fresh UUID (and the
sweep matches by path, below). The JPEG is never rewritten. `orderIndex` is
`COALESCE(MAX(orderIndex), -1) + 1` inside the insert transaction; `rotation` starts at the EXIF
rotation; `createdAt` is the injected clock.

### 6.2 `deletePage`: row first, then files

The metadata row is deleted (cascading `derived_artifacts` rows) inside a transaction; **then** the
page directory (`<original's parent>`, which is the only content of that directory) and the page's
derived cache directory are deleted, on the IO dispatcher. If the file deletion fails (I/O error,
removed mount), the next startup sweep collects the orphan; the opposite order could leave a row
pointing at a deleted file with no way to know why. The order is asserted by an instrumented test
whose fake file operations query the database at the moment of deletion.

### 6.3 Startup orphan sweep

`sweepOrphans()` runs at application start, before/independently of the UI:

1. **Files without a row are deleted.** Every file under `filesDir/pages/` whose absolute path is
   not the `originalPath` of a page is removed, then empty directories are pruned. This covers a
   capture whose `addPage` never happened (killed process, storage error).
2. **Rows without a file are flagged, not deleted.** A row whose `originalPath` does not exist is
   marked `originalMissing = true` and kept (with its contour/filter), so the user can see the page
   and decide. A later sweep clears the flag if the file reappears (e.g. backup restore).

The sweep is idempotent and does not touch `cacheDir/derived/` (the cache manages itself, §7).

## 7. Derived-artifact cache

Files live under `cacheDir/derived/<pageId>/<revision>/<filterHash>/<kind>`; the metadata row is the
source of truth for existence and size.

- **Key**: `(pageId, revision, filterHash, kind)`; `kind` is a small enum (`thumbnail`, `preview`).
  No producer exists yet; the cache is exercised with fake files/bytes.
- **Missing file is a miss**: `get` finds the row, checks the file. If the file is gone (the OS
  cleared `cacheDir`), the row is deleted and `null` is returned. A cache never fails an operation.
- **Invalidation by revision**: when an artifact for revision `r` is written, every artifact row of
  that page with `revision < r` is deleted, with its files. Superseded output is unreachable anyway.
- **Cap**: 200 MB, least-recently-used eviction after each write. `get` updates `lastUsedAt`;
  eviction order is `lastUsedAt` ascending, tie-broken deterministically by key. The just-written
  artifact is not evicted by its own write, so a single artifact larger than the cap stays and the
  cap is treated as a target for the others (documented rather than silently deleting the only
  copy). The pure selection is a separate function, unit-tested; the file/row deletion is
  instrumented-tested.
- Cache writes go to a temporary file in the same directory and are renamed into place, so a
  process death cannot leave a half-written artifact under the final name.

## 8. Autosave (debounce + flush)

`PageAutosave` (in `:core:model`, pure Kotlin over `PageRepository`) accepts `PageEdit`s
(contour / filter / rotation per page), merges pending edits per `(page, field)` so the newest value
is never lost by a later edit to a different field, and writes after a **300 ms** quiet period.
`flush()` cancels the pending delay and writes immediately; T-07 calls it from `ON_STOP` (and the
system's kill-after-debounce case is exactly "the edit was already written"). A failed write is
reported to the caller of `flush()` and retried on the next edit rather than swallowed. Because
edits are merged per field, a quick contour-then-rotation sequence persists both, not just the last
one.

## 9. Hilt, default project, startup

`:data` provides `MogsDatabase`, the DAOs, `PageRepository` (`RoomPageRepository`),
`DerivedArtifactCache`, `PageAutosave` and a `@ApplicationScope CoroutineScope` in a
`SingletonComponent` module. `@ApplicationContext` supplies `filesDir/pages` and `cacheDir/derived`;
the clock and IO dispatcher are constructor parameters so tests inject fakes.

`PageStorageStartup` (application-scoped) runs `ensureDefaultProject()` and then `sweepOrphans()` on
the IO dispatcher from `MogsApplication.onCreate`. The default project has the stable id `default`
and is inserted with `OnConflictStrategy.IGNORE`, so a cold start and a warm start are the same
operation. `addPage` still takes an explicit `projectId`; the camera obtains it from
`ensureDefaultProject()`.

`PageStorageStartup.awaitReady()` suspends until that work is finished. It exists because the
sweep deletes files under the page root that have no row: a caller that writes a capture file and
then adds its row (the process-death seed test, a future import flow) must not race the sweep in
the window between "file exists" and "row exists". Normal UI reads do not need it. The production
launch path (Application.onCreate -> camera screen) has the same ordering by construction; the
first test run exposed the race, and the wait makes the contract explicit rather than timing-based.

`PageAutosave` is provided as an application singleton through the same Hilt module, and
`MainActivity.onStop` flushes it. No shipped screen edits a page in this slice, so the pending set
is empty today; the flush call is the lifecycle half of the contract T-07 will use.

## 10. Module and UI notes

- **`:feature:camera` depends on the `PageRepository` interface only** (it already depends on
  `:core:model`). Hilt wiring is not added to the feature; `:app` reads the repository through a
  Hilt `EntryPoint` and passes it to the ViewModel factories, keeping the module graph unchanged.
- **The pages screen** lives in `:feature:pages` and depends on `:feature:camera` solely to reuse
  the existing downsampled `PageThumbnails.decode` (with `ExifOrientation`, `inSampleSize`, never a
  full-res decode). The alternative — moving the EXIF/thumbnail code in a storage slice, or
  duplicating it — was rejected as scope creep and a correctness risk respectively. Revisit when a
  neutral image-preview module exists.
- **Navigation** is a two-state `rememberSaveable` switch in `:app` (camera <-> pages), no
  navigation library: the slice adds one reachable screen, not a navigation graph. The camera
  screen takes an `onOpenPages` callback, so it does not depend on `:feature:pages`.
- No editor, no reorder UI, no filter application. `PageAutosave` and `reorder` are implemented and
  tested because the storage contract needs them; the UI for them is T-07/T-09.

## 11. Migration policy and test scaffolding

- `MogsDatabase` is version 1, `exportSchema = true`; `data/schemas/` is committed. The androidTest
  source set includes that directory as assets, so `MigrationTestHelper` reads the exact schema that
  was exported.
- No `fallbackToDestructiveMigration()`. A future version must add a `Migration` and a
  `runMigrationsAndValidate` test in `MogsDatabaseMigrationTest`; the scaffolding test opens the
  exported v1 schema and checks its tables, so a broken export fails before any migration exists.
- Note: `room-testing` is androidTest-only, so it cannot leak into the app.

## 12. Process-death verification

The editor does not exist, so the spec AC is verified at the storage boundary with a real process
kill, not an in-process reopen:

1. `ProcessDeathSeedTest` (in `:app`, therefore in the app's own package/process) clears the page
   table, creates three page files under `filesDir/pages/<uuid>/original.jpg`, adds them through the
   real `PageRepository`, and records the ids and contour JSON in `SharedPreferences`.
2. The host script (`tools/process_death_check.py`) runs `adb shell am force-stop com.mogs.scanner`,
   restarts `MainActivity`, and confirms it is the resumed activity.
3. `ProcessDeathVerifyTest` runs in a **new process**, reopens the same database through the real
   repository, and asserts the three pages, their order, their contour values and their files are
   restored.

This is a real kill: the test runner and the app process are separate `am instrument` invocations
with the app process forced down between them.

## 13. Alternatives rejected

- **`fallbackToDestructiveMigration`**: explicitly forbidden; it would silently delete users'
  pages on a version mismatch.
- **Storing contours only in memory until T-07**: the AC requires process-death survival now.
- **A `unique(projectId, orderIndex)` index**: reorder rewrites rows; uniqueness would make a
  legitimate reorder fail depending on row order, or force a temporary sentinel range. The
  repository's transactional set validation is the invariant.
- **Deleting files before the row**: a crash in between leaves a row pointing at nothing and no
  record; row-first is recoverable by the sweep.
- **A cache that fails when a file is missing**: `cacheDir` is the OS's to clear; a miss is normal.
- **Putting `PageRepository` in `:data`**: would make `:feature:camera` depend on Room, which the
  slice explicitly forbids.

## 14. Open questions

1. ~~Room 2.8.5's Kotlin metadata must be readable by the pinned Kotlin 2.2.10 compiler.~~
   **Resolved:** Room 2.8.5 compiled, ran its KSP processor and its generated code, and the
   instrumented DAO/repository/migration tests passed on the emulator with Kotlin 2.2.10 — no
   version fallback was needed.
2. A future streaming `put(File)` for large artifacts (the current API copies caller bytes) when
   T-08/T-11 add real producers.
3. Backup rules (`android:allowBackup="true"` today) mean the database and `filesDir/pages` can be
   restored while `cacheDir` cannot; the cache already treats that as a miss. A future ADR should
   decide whether page files should be excluded from backup.
4. `PageAutosave` is provided and unit-tested, but no shipped screen edits a page yet (no editor in
   T-06). T-07 must call `submit()` on each edit and `flush()` from `ON_STOP`; that wiring is the
   only part of the autosave requirement not exercised end to end in this slice.
