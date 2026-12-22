package com.ivy.data.workspace

/**
 * Triggers synchronization for the currently active workspace if it is shared.
 */
interface WorkspaceSyncTrigger {
    /**
     * Syncs the active workspace with its remote ledger when shared.
     * Returns `Result.success(true)` if synced, `Result.success(false)` if the active
     * workspace is local-only, or `Result.failure(error)` if syncing failed.
     */
    suspend fun syncActiveWorkspace(): Result<Boolean>
}
