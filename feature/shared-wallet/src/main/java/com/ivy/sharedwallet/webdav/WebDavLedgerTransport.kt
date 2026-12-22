package com.ivy.sharedwallet.webdav

import com.ivy.sharedwallet.data.LedgerTransportProvider
import com.ivy.sharedwallet.engine.LedgerTransport
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WebDavLedgerTransportProvider @Inject constructor(
    private val client: WebDavClient,
    private val credentialStore: WebDavCredentialStore,
) : LedgerTransportProvider {
    override fun supports(location: String): Boolean = isWebDavUrl(location)

    override fun create(location: String): LedgerTransport = WebDavLedgerTransport(
        url = location,
        client = client,
        credentialsProvider = { credentialStore.load(location) },
    )

    override fun displayName(location: String): String = displayNameFor(location)

    companion object {
        fun isWebDavUrl(location: String): Boolean =
            location.startsWith("https://", ignoreCase = true) ||
                location.startsWith("http://", ignoreCase = true)

        fun displayNameFor(location: String): String {
            val parsed = runCatching { URI(location) }.getOrNull()
            val lastSegment = parsed?.path
                ?.trimEnd('/')
                ?.substringAfterLast('/')
                .orEmpty()
            val host = parsed?.host.orEmpty()
            val label = lastSegment.ifBlank { host }
            return if (label.isBlank()) "WebDAV" else "WebDAV · $label"
        }
    }
}

/**
 * Reads and writes a shared ledger on any WebDAV server (Nextcloud, ownCloud, Koofr, etc.)
 * using HTTP ETags (`If-Match` / `If-None-Match: *`) for optimistic concurrency.
 */
class WebDavLedgerTransport(
    private val url: String,
    private val client: WebDavClient,
    private val credentialsProvider: () -> WebDavCredentials?,
) : LedgerTransport {
    @Volatile
    private var lastEtag: String? = null

    @Volatile
    private var wasMissing: Boolean = false

    override suspend fun read(): String? {
        val result = client.get(url, credentialsProvider())
        lastEtag = result.etag
        wasMissing = result.notFound
        return if (result.notFound) null else result.content?.takeIf { it.isNotBlank() }
    }

    override suspend fun write(content: String) {
        val result = client.put(
            url = url,
            content = content,
            credentials = credentialsProvider(),
            ifMatch = lastEtag,
            ifNoneMatchStar = wasMissing && lastEtag == null,
        )
        lastEtag = result.etag
        wasMissing = false
    }
}
