# Changelog
Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versioning: see `docs/VERSIONING.md`.

## [Unreleased]
### Added
- Initial multi-module scaffold: core, transfer engine, SMB file system (SMBJ), Android app (Compose, Hilt, Room, WorkManager).
- Local browsing via Storage Access Framework, SMB browsing, copy/move/rename/delete/ZIP, favorites, search.
- Transfer engine with streaming, bounded concurrency, retry, resume, conflict handling and persistence.
### Fixed / hardened in the review pass
- SAF overwrite could delete the original and then fail to rename; replaced by `StagedWrite`/`SafeReplace` (refuse early, backup + rollback, never delete first).
- Folder failures no longer decrement file counters or get lost: they set `COMPLETED_WITH_ERRORS` and appear in the job error summary; `skippedItems` added.
- Progress accounting after recovery, source change and failure no longer double counts persisted bytes; periodic progress flush can no longer overwrite pause/cancel.
- Blocking stream I/O runs on an injectable IO dispatcher; ZIP, Keystore, StatFs and SMB close moved off the main thread.
- SMB: verified against SMBJ source and Samba; leak of the temp-file handle on failed open fixed; short writes are errors; resume falls back safely; `.part` renamed to the distinctive `.sharehop-part`; error mapping uses real SMBJ exception types and never swallows cancellation; BouncyCastle declared once.
### Known
- Nothing has been compiled or run on a device yet. See `PROJECT_STATUS.md`.
