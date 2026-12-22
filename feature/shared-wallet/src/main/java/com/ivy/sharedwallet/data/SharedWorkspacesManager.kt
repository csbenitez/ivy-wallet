package com.ivy.sharedwallet.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.ivy.data.DataObserver
import com.ivy.data.DataWriteEvent
import com.ivy.data.db.IvyRoomDatabase
import com.ivy.data.workspace.Workspace
import com.ivy.data.workspace.WorkspaceRegistry
import com.ivy.data.workspace.WorkspaceSyncTrigger
import com.ivy.sharedwallet.drive.GoogleDriveFileNameCache
import com.ivy.sharedwallet.drive.GoogleDriveLedgerAuth
import com.ivy.sharedwallet.drive.GoogleDriveLedgerClient
import com.ivy.sharedwallet.drive.GoogleDriveLedgerTransportProvider
import com.ivy.sharedwallet.engine.LedgerSynchronizer
import com.ivy.sharedwallet.engine.LedgerTransport
import com.ivy.sharedwallet.engine.SharedLedgerDocument
import com.ivy.sharedwallet.engine.SharedLedgerException
import com.ivy.sharedwallet.engine.SharingState
import com.ivy.sharedwallet.engine.SyncReport
import com.ivy.sharedwallet.engine.SyncStep
import com.ivy.sharedwallet.webdav.WebDavCredentialStore
import com.ivy.sharedwallet.webdav.WebDavCredentials
import com.ivy.sharedwallet.webdav.WebDavLedgerTransportProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.exitProcess

data class WorkspaceInfo(
    val workspace: Workspace,
    val isActive: Boolean,
    val sharing: SharingState?,
    val fileName: String?,
)

/**
 * Entry point for workspaces and their sharing:
 * create/switch/delete workspaces, share a workspace via Google Drive REST API, WebDAV,
 * or Android SAF, join a workspace somebody shared and sync them.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class SharedWorkspacesManager @Inject constructor(
    @ApplicationContext
    private val context: Context,
    private val registry: WorkspaceRegistry,
    private val activeDb: IvyRoomDatabase,
    private val transports: LedgerTransportFactory,
    private val dataObserver: DataObserver,
    private val json: Json,
    private val driveAuth: GoogleDriveLedgerAuth,
    private val driveClient: GoogleDriveLedgerClient,
    private val driveFileNames: GoogleDriveFileNameCache,
    private val driveProvider: GoogleDriveLedgerTransportProvider,
    private val webDavCredentials: WebDavCredentialStore,
) : WorkspaceSyncTrigger {
    private val mutex = Mutex()
    private val dir: File get() = File(context.filesDir, "shared_ledgers")

    fun workspaces(): List<WorkspaceInfo> {
        val active = registry.active().id
        return registry.all().map { workspace ->
            val sharing = stateStore(workspace.id).loadBlocking()
            WorkspaceInfo(
                workspace = workspace,
                isActive = workspace.id == active,
                sharing = sharing,
                fileName = sharing?.let { transports.displayName(it.location) },
            )
        }
    }

    fun hasSharedWorkspaces(): Boolean = registry.all().any { stateStore(it.id).exists() }

    suspend fun createWorkspace(name: String): Workspace = withContext(Dispatchers.IO) {
        val workspace = registry.create(name)
        seedSettings(workspace)
        workspace
    }

    fun renameWorkspace(id: String, name: String): Unit = registry.rename(id, name)

    suspend fun deleteWorkspace(id: String): Unit = withContext(Dispatchers.IO) {
        val oldLocation = stateStore(id).loadBlocking()?.location
        registry.delete(id)
        stateStore(id).clear()
        cleanupWebDavCredentialsIfUnused(oldLocation)
    }

    /**
     * Activates a workspace. The app restarts so that every screen and cache
     * reads the database of the new workspace.
     */
    fun switchTo(id: String) {
        registry.setActive(id)
        restartApp()
    }

    /**
     * Starts sharing [workspaceId] through the (empty) file at [location].
     */
    suspend fun share(
        workspaceId: String,
        location: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): SyncReport = mutex.withLock {
        val workspace = registry.find(workspaceId) ?: error("Unknown workspace")
        onStep(SyncStep.READING)
        val transport = transports.create(location)
        val existing = LedgerSynchronizer.readDocument(transport, json)
        if (existing != null) throw SharedLedgerException.AlreadyShared()
        stateStore(workspaceId).save(
            SharingState(
                ledgerId = UUID.randomUUID().toString(),
                ledgerName = workspace.name,
                location = location,
                deviceId = deviceId(),
                memberName = memberName,
            )
        )
        syncLocked(
            workspace = workspace,
            prefetchedRemote = null,
            hasPrefetchedRemote = true,
            transportOverride = transport,
            onStep = onStep,
        )
    }

    /**
     * Creates a new `.ivyshared.json` file directly in Google Drive via REST API v3
     * and shares [workspaceId] through it.
     */
    suspend fun shareViaGoogleDrive(
        workspaceId: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): SyncReport = mutex.withLock {
        val workspace = registry.find(workspaceId) ?: error("Unknown workspace")
        onStep(SyncStep.READING)
        val token = driveAuth.accessToken()
        val fileName = "${workspace.name}.ivyshared.json"
        val file = driveClient.createFile(token = token, name = fileName, content = "")
        driveFileNames.save(file.id, file.name)
        val location = GoogleDriveLedgerTransportProvider.locationFor(file.id)
        stateStore(workspaceId).save(
            SharingState(
                ledgerId = UUID.randomUUID().toString(),
                ledgerName = workspace.name,
                location = location,
                deviceId = deviceId(),
                memberName = memberName,
            )
        )
        syncLocked(
            workspace = workspace,
            prefetchedRemote = null,
            hasPrefetchedRemote = true,
            transportOverride = driveProvider.createWithVersion(file.id, file.version),
            onStep = onStep,
        )
    }

    suspend fun shareViaWebDav(
        workspaceId: String,
        url: String,
        username: String,
        password: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): SyncReport {
        val normalizedUrl = url.trim()
        require(WebDavLedgerTransportProvider.isWebDavUrl(normalizedUrl)) {
            "WebDAV URL must start with https:// or http://"
        }
        webDavCredentials.save(normalizedUrl, WebDavCredentials(username.trim(), password))
        return share(
            workspaceId = workspaceId,
            location = normalizedUrl,
            memberName = memberName,
            onStep = onStep,
        )
    }

    /**
     * Joins a workspace somebody else shared: creates a new local workspace
     * and downloads its data into it.
     */
    suspend fun join(
        location: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): Workspace = mutex.withLock {
        onStep(SyncStep.READING)
        val transport = transports.create(location)
        val document = LedgerSynchronizer.readDocument(transport, json)
            ?: throw SharedLedgerException.InvalidDocument("the file is empty")
        registry.all().firstOrNull { stateStore(it.id).loadBlocking()?.ledgerId == document.ledgerId }
            ?.let { return@withLock it }

        onStep(SyncStep.SAVING_LOCAL)
        val workspace = withContext(Dispatchers.IO) { registry.create(document.name) }
        seedSettings(workspace)
        stateStore(workspace.id).save(
            SharingState(
                ledgerId = document.ledgerId,
                ledgerName = document.name,
                location = location,
                deviceId = deviceId(),
                memberName = memberName,
            )
        )
        syncLocked(
            workspace = workspace,
            prefetchedRemote = document,
            hasPrefetchedRemote = true,
            transportOverride = transport,
            onStep = onStep,
        )
        workspace
    }

    suspend fun joinViaGoogleDrive(
        fileId: String,
        fileName: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): Workspace {
        driveFileNames.save(fileId, fileName)
        return join(
            location = GoogleDriveLedgerTransportProvider.locationFor(fileId),
            memberName = memberName,
            onStep = onStep,
        )
    }

    suspend fun joinViaWebDav(
        url: String,
        username: String,
        password: String,
        memberName: String,
        onStep: (SyncStep) -> Unit = {},
    ): Workspace {
        val normalizedUrl = url.trim()
        require(WebDavLedgerTransportProvider.isWebDavUrl(normalizedUrl)) {
            "WebDAV URL must start with https:// or http://"
        }
        webDavCredentials.save(normalizedUrl, WebDavCredentials(username.trim(), password))
        return join(
            location = normalizedUrl,
            memberName = memberName,
            onStep = onStep,
        )
    }

    suspend fun stopSharing(workspaceId: String): Unit = mutex.withLock {
        val oldLocation = stateStore(workspaceId).loadBlocking()?.location
        stateStore(workspaceId).clear()
        cleanupWebDavCredentialsIfUnused(oldLocation)
    }

    suspend fun sync(
        workspaceId: String,
        onStep: (SyncStep) -> Unit = {},
    ): SyncReport = mutex.withLock {
        val workspace = registry.find(workspaceId) ?: error("Unknown workspace")
        syncLocked(workspace = workspace, onStep = onStep)
    }

    /**
     * Syncs every shared workspace.
     * @return true if all of them synced successfully.
     */
    suspend fun syncAll(): Boolean {
        var success = true
        registry.all()
            .filter { stateStore(it.id).exists() }
            .forEach { workspace ->
                try {
                    sync(workspace.id)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to sync workspace ${workspace.name}")
                    success = false
                }
            }
        return success
    }

    override suspend fun syncActiveWorkspace(): Result<Boolean> {
        val active = registry.active()
        if (!stateStore(active.id).exists()) {
            return Result.success(false)
        }
        return try {
            sync(active.id)
            Result.success(true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to sync active workspace ${active.name}")
            Result.failure(e)
        }
    }

    private suspend fun syncLocked(
        workspace: Workspace,
        prefetchedRemote: SharedLedgerDocument? = null,
        hasPrefetchedRemote: Boolean = false,
        transportOverride: LedgerTransport? = null,
        onStep: (SyncStep) -> Unit = {},
    ): SyncReport {
        val stateStore = stateStore(workspace.id)
        val state = stateStore.load() ?: throw SharedLedgerException.NotShared()
        return try {
            val report = withDatabase(workspace) { db ->
                val synchronizer = LedgerSynchronizer(
                    transport = transportOverride ?: transports.create(state.location),
                    store = RoomLocalLedgerStore(db, json),
                    stateStore = stateStore,
                    json = json,
                )
                if (hasPrefetchedRemote) {
                    synchronizer.syncWithRemote(prefetchedRemote, onStep)
                } else {
                    synchronizer.sync(onStep)
                }
            }
            if (registry.active().id == workspace.id && (report.received > 0 || report.deleted > 0)) {
                dataObserver.post(DataWriteEvent.AllDataChange)
            }
            report
        } catch (e: Exception) {
            stateStore.load()?.let { stateStore.save(it.copy(lastError = e.message ?: e.javaClass.simpleName)) }
            throw e
        }
    }

    private fun cleanupWebDavCredentialsIfUnused(location: String?) {
        if (location == null || !WebDavLedgerTransportProvider.isWebDavUrl(location)) return
        val stillUsed = registry.all().any { stateStore(it.id).loadBlocking()?.location == location }
        if (!stillUsed) {
            webDavCredentials.remove(location)
        }
    }

    private suspend fun <T> withDatabase(
        workspace: Workspace,
        block: suspend (IvyRoomDatabase) -> T,
    ): T = withContext(Dispatchers.IO) {
        if (workspace.id == registry.active().id) {
            block(activeDb)
        } else {
            val db = IvyRoomDatabase.create(context, workspace.dbName)
            try {
                block(db)
            } finally {
                db.close()
            }
        }
    }

    /**
     * A new workspace starts with the settings (base currency, etc.) of the active one.
     */
    private suspend fun seedSettings(workspace: Workspace): Unit = withContext(Dispatchers.IO) {
        val settings = activeDb.settingsDao.findAll()
        withDatabase(workspace) { db ->
            if (db.settingsDao.findAll().isEmpty()) {
                db.writeSettingsDao.saveMany(settings)
            }
            Unit
        }
    }

    private fun stateStore(workspaceId: String): FileSharingStateStore =
        FileSharingStateStore(File(dir, "$workspaceId.json"), json)

    @Synchronized
    private fun deviceId(): String {
        val file = File(dir, "device_id")
        if (file.exists()) {
            file.readText().trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        dir.mkdirs()
        return UUID.randomUUID().toString().also { file.writeText(it) }
    }

    private fun restartApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) {
            context.startActivity(Intent.makeRestartActivityTask(intent.component))
        }
        exitProcess(0)
    }

    companion object {
        fun persistUriPermission(context: Context, uri: Uri) {
            val resolver = context.contentResolver
            val readWriteFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                resolver.takePersistableUriPermission(uri, readWriteFlags)
            } catch (e: SecurityException) {
                Timber.w(e, "Can't persist read/write access to $uri")
                try {
                    resolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (readOnlyError: SecurityException) {
                    Timber.w(readOnlyError, "Can't persist read access to $uri")
                }
            }
        }
    }
}
