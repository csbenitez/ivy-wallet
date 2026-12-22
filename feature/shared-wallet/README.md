# Workspaces & shared wallets

Lets a user keep several **workspaces** (fully separate wallets, e.g. "Monthly budget"
and "Family vacation") and share any of them with **any number of people**, who all stay in sync
with zero server hosting cost.

## Workspaces

- `WorkspaceRegistry` (`shared/data/core`) keeps the list of workspaces and the active one.
- Each workspace has its own Room database file. The default workspace ("Personal") uses the
  legacy `ivywallet.db`, so existing users keep their data untouched.
- Switching workspace restarts the app, so every screen, repository and cache reads the new database.
- A new workspace starts with the settings (base currency) of the active one.

## Sync backends

A shared workspace is backed by one JSON file (`*.ivyshared.json`) accessed through a pluggable
`LedgerTransportProvider` bound via Hilt `Set<LedgerTransportProvider>`:

1. **Google Drive (REST API v3, `gdrive://<fileId>`)** — Uses the non-sensitive `drive.file` scope
   via Google Identity Services (`AuthorizationClient`) and a WebView Google Picker showing both
   *Shared with me* and *My Drive*. Reads always bypass Android's SAF cache (`Cache-Control: no-cache`)
   and writes check the Drive `version` before updating. Reuses the same build-time config as
   `:feature:google-sheets`: `ivy.googlePickerApiKey` / `ivy.googleCloudProjectNumber` (or env vars
   `GOOGLE_PICKER_API_KEY` / `GOOGLE_CLOUD_PROJECT_NUMBER`).
2. **WebDAV (`https://` / `http://`)** — Works with Nextcloud, ownCloud, Koofr, and other WebDAV
   hosts. Credentials are encrypted with Android Keystore via `EncryptedSharedPreferences`.
   Uses HTTP `ETag` (`If-Match` / `If-None-Match: *`) for optimistic concurrency.
3. **Device file picker (Android SAF, `content://`)** — Local folders, FolderSync, Autosync,
   Dropbox, etc. Uses `*/*` to avoid MIME filtering glitches, Drive-safe write mode ordering, and a
   cancellable 25s IPC timeout.

### Sync algorithm (`engine/`, pure Kotlin, unit tested)

Ivy's tables don't have `updatedAt` columns, so the engine tracks changes itself:

1. Snapshot the workspace DB and compare it with the state of the last sync. Rows that changed get a
   new timestamp; deleted rows become tombstones.
2. Merge with the records in the shared file: for each row the newest version wins
   (`updatedAt`, then `deviceId` as tie-breaker). This is a state-based last-writer-wins CRDT,
   so any number of members converge regardless of the order in which they sync.
3. Apply the winners to the local DB and save the merged state locally.
4. Only upload when there are new local changes (`sent > 0`), the file is empty, or this member
   isn't registered yet — preventing read-only syncs from clobbering newer remote revisions.
5. If a backend reports `SharedLedgerException.Conflict` (e.g. HTTP 412 or Drive `version` change),
   the engine automatically re-reads, re-merges, and retries (up to 3 attempts).

Synced: accounts, categories, transactions, budgets, planned payments, loans, loan records, tags.
Not synced on purpose: settings (base currency) and exchange rates.

Sync runs when the app starts, every 15 minutes in the background (WorkManager) and on demand.
