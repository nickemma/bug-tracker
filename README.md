# Bug Tracker (offline-first Android app)

A mobile issue tracker for a development team. Create, read, update and delete
issue tickets with or without a connection; changes sync both ways with a
server when the device is back online.

CS 4405 Mobile Applications, Unit 3. Room, Retrofit, WorkManager, Git.

## Modules

```
core/    Pure Kotlin. Domain model, ports (interfaces), IssueRepository,
         SyncEngine. No Android dependency, so its tests run on the JVM.
app/     Android adapters: Room (local store), Retrofit (remote source),
         WorkManager (scheduler), ViewModels and screens.
server/  Go sync server (standard library only).
```

The core depends on nothing; the app plugs adapters into the core's ports
(hexagonal architecture). `AppContainer` in `BugTrackerApp.kt` is the only
place they are wired together.

```
 UI (Activities)  ->  ViewModels  ->  IssueRepository (core)  ->  IssueLocalStore port  ->  Room
                                                                   SyncScheduler port    ->  WorkManager
 SyncWorker  ->  SyncEngine (core)  ->  IssueLocalStore + IssueRemoteSource port  ->  Retrofit  ->  server
```

## How sync works

* **Every write goes to Room first**, marked `PENDING_UPSERT` or
  `PENDING_DELETE`, then a sync is requested. The UI never waits on the network.
* **Ids are UUIDs made on the device**, so offline tickets never clash, and
  create and update are one idempotent `PUT /api/issues/{id}`. A retried
  request cannot create a duplicate.
* **Deletes are tombstones**: the row is hidden but kept until the server
  confirms the `DELETE`, and the server keeps its own tombstone so other
  devices learn about the deletion.
* **Push, then pull**: the engine sends pending changes, then fetches
  `GET /api/issues?since=<revision>`, where revision is a server-side counter,
  so device clock differences cannot make a change get skipped.
* **Conflicts: last write wins** on `updatedAt`. The server returns the copy it
  kept; the app adopts it. Local writes during sync are conditional
  (`... WHERE updated_at = :expected`), so an edit made while a request is in
  flight is never overwritten.

## Errors and retries

| Failure | Classified as | What happens |
|---|---|---|
| No connection, timeout | `AppError.Network` | Run stops; WorkManager retries with exponential backoff (starting at its 10 s minimum and doubling) once a network is available |
| HTTP 5xx, 408, 429 | `AppError.Server` | Retried with backoff |
| HTTP 4xx | `AppError.Rejected` | Not retried; the issue shows "Sync failed, tap to retry"; editing it also retries |
| Bad JSON | `AppError.Unexpected` | Not retried, so it cannot loop |

## Lifecycle

| Event | What keeps the user's data |
|---|---|
| Rotation | `ViewModel` survives; list flows use `WhileSubscribed(5000)` |
| Pause / stop | Form saved to the Room `drafts` table in `onPause`; UI collection stops (`repeatOnLifecycle(STARTED)`) |
| Resume | Collection restarts; draft restored with a "Restored your unsaved changes" message |
| Process death | Form restored from `SavedStateHandle`; queued sync restored by WorkManager |
| App closed, phone rebooted | Pending issues stay in Room; WorkManager re-runs the sync |

## Run it

1. Start the server (needs Go 1.22+):
   ```
   cd server
   go run . -addr :8080
   ```
   Add `-fail-rate 0.3` to make 30% of writes fail with 503 and watch the retries in Logcat (tag `SyncWorker`).
2. Open the project in Android Studio and run the `app` configuration on an
   emulator. The emulator reaches the server at `http://10.0.2.2:8080/`.
3. To test offline behaviour, turn on airplane mode in the emulator, create
   or edit issues, then turn it off.

## Tests

```
./gradlew :core:test        # repository + sync engine (two simulated devices)
cd server && go test ./...  # server: idempotency, tombstones, conflicts
```

## Versions

Tags mark stable releases: `v1.0` (first release), `v1.1` (hotfix: retry
HTTP 408/429). See `git log --graph --oneline --all`.
