package com.ivy.sharedwallet.drive

import android.content.Context
import com.ivy.sharedwallet.data.LedgerTransportProvider
import com.ivy.sharedwallet.engine.LedgerTransport
import com.ivy.sharedwallet.engine.SharedLedgerException
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tiny SharedPreferences cache for Google Drive file names so the workspace list
 * can display friendly names offline without making network calls.
 */
@Singleton
class GoogleDriveFileNameCache @Inject constructor(
    @ApplicationContext
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(fileId: String, name: String) {
        if (name.isBlank()) return
        prefs.edit().putString(fileId, name).apply()
    }

    fun get(fileId: String): String? = prefs.getString(fileId, null)

    private companion object {
        const val PREFS_NAME = "shared_wallet_drive_names"
    }
}

@Singleton
class GoogleDriveLedgerTransportProvider @Inject constructor(
    private val auth: GoogleDriveLedgerAuth,
    private val client: GoogleDriveLedgerClient,
    private val fileNames: GoogleDriveFileNameCache,
) : LedgerTransportProvider {
    override fun supports(location: String): Boolean = location.startsWith(SCHEME_PREFIX)

    override fun create(location: String): LedgerTransport = GoogleDriveLedgerTransport(
        fileId = fileIdFrom(location),
        tokenProvider = auth::accessToken,
        client = client,
        onFileName = fileNames::save,
    )

    fun createWithVersion(fileId: String, initialVersion: String): LedgerTransport =
        GoogleDriveLedgerTransport(
            fileId = fileId,
            tokenProvider = auth::accessToken,
            client = client,
            onFileName = fileNames::save,
            initialVersion = initialVersion,
        )

    override fun displayName(location: String): String {
        val cached = fileNames.get(fileIdFrom(location))
        return if (cached.isNullOrBlank()) DEFAULT_LABEL else "$DEFAULT_LABEL · $cached"
    }

    companion object {
        const val SCHEME_PREFIX = "gdrive://"
        private const val DEFAULT_LABEL = "Google Drive"

        fun locationFor(fileId: String): String = "$SCHEME_PREFIX$fileId"

        fun fileIdFrom(location: String): String = location.removePrefix(SCHEME_PREFIX)
    }
}

/**
 * Reads and writes a shared ledger directly via Google Drive REST API v3,
 * bypassing Android's SAF cache and checking the Drive `version` before writing.
 */
class GoogleDriveLedgerTransport(
    private val fileId: String,
    private val tokenProvider: suspend () -> String,
    private val client: GoogleDriveLedgerClient,
    private val onFileName: (fileId: String, name: String) -> Unit = { _, _ -> },
    initialVersion: String? = null,
) : LedgerTransport {
    @Volatile
    private var lastVersion: String? = initialVersion

    override suspend fun read(): String? {
        val token = tokenProvider()
        val meta = client.metadata(token, fileId)
        lastVersion = meta.version
        onFileName(fileId, meta.name)
        val content = client.download(token, fileId)
        return content.takeIf { it.isNotBlank() }
    }

    override suspend fun write(content: String) {
        val token = tokenProvider()
        val expectedVersion = lastVersion
        if (expectedVersion != null) {
            val current = client.metadata(token, fileId)
            onFileName(fileId, current.name)
            if (current.version != expectedVersion) {
                throw SharedLedgerException.Conflict()
            }
        }
        val updated = client.updateFile(token, fileId, content)
        lastVersion = updated.version
        onFileName(fileId, updated.name)
    }
}
