# Architecture

```
app (Android)  ── Compose UI + ViewModels (MVVM, unidirectional state via StateFlow)
 │             ── data: Room, DataStore, Keystore, SAF file system, WorkManager worker
 ├── transfer (JVM) ── TransferEngine, Planner, ProgressTracker, TransferStore interface
 ├── smb      (JVM) ── SmbFileSystem (only place that touches SMBJ), error mapping
 └── core     (JVM) ── FileSystem abstraction, FsEntry/FsException, PathSafety, Names, sorting, ZipOps
```
Deliberate deviations from the brief: feature modules are packages inside `app` (fewer Gradle wiring points while nothing could be compiled); `core/transfer/smb` are JVM modules so logic is unit-testable without a device.

## FileSystem abstraction
Everything (browser, engine, ZIP) uses `FileSystem` (`core`). Ids are provider specific: absolute paths (`JavaFileSystem`), SAF document URIs (`SafFileSystem`), share-relative paths (`SmbFileSystem`). Writes go through `WriteSession` (`commit` publishes, `abort(keepPartial)` cleans up), so partial files never appear complete.

## Transfer engine
1. **Plan**: selection → persisted items (dirs first, depth first; symlinks skipped; unsafe names failed).
2. **Run**: producer pages pending items from the store into a bounded channel; N workers (default 2) process items.
3. **Item**: stat source → detect change → ensure dest dir → conflict (policy or user) → optional same-share move → stream with buffer → size check → optional SHA-256 read-back → (move: delete source).
4. **Retry** only retryable errors (disconnect, I/O) with backoff; **resume** continues the `.part` file when the destination supports it (SMB, java.io); SAF restarts safely.
5. **Pause/Cancel/Interrupt**: cooperative cancellation per buffer; pause/interrupt keep resumable partials, cancel deletes them; interrupted jobs return to QUEUED and the worker resumes them.
6. **Persistence**: Room tables for jobs, sources and items; progress flushed every ~2 s per file.

## Background execution
`TransferWorker` (CoroutineWorker, expedited, foreground type `dataSync`) drains the queue; enqueued with `APPEND_OR_REPLACE`. No network constraint is set on purpose: WorkManager's CONNECTED constraint requires validated internet, which LAN-only Wi-Fi lacks. The engine handles disconnects itself.

## Safe writes (data-loss guard)
* `WriteSession` never exposes a file as complete before `commit()`. Local/SMB use `<name>.sharehop-part` (see `PartFiles`; distinctive suffix so a user's own `x.part` is never touched).
* Providers that cannot append or rename atomically (Android SAF) go through core `StagedWrite`/`SafeReplace`: new files are written directly (and deleted on abort); overwrites are refused up front when the provider does not advertise rename support, otherwise done as *original → backup, temp → final, delete backup* with rollback. This is explicitly **not atomic**; a crash can leave a `*.sharehop-old-*` backup but never loses the original. The swap runs non-cancellable so cancellation cannot leave a half-replaced state.
* The logic lives in `core` and is unit-tested with a fake provider (no rename support, failing rename/delete, short writes, cancellation during commit).

## Threading
Blocking stream reads/writes happen inside one `withContext(io)` per file in `TransferEngine` (injectable dispatcher, default `Dispatchers.IO`); `FileSystem` suspend functions switch to IO themselves; `ZipOps` runs on IO; Keystore, `StatFs` and SMB `close()` calls were moved off the main thread.

## Accounting
`ItemStats` counts files and folders separately (`failedDirs`), progress is file/byte based, `ProgressTracker` receives each item's persisted byte count so recovery, source changes and failures cannot double count, and the periodic flush writes counters only (`updateProgress`) so it cannot overwrite a concurrent pause/cancel.
