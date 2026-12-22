package com.ivy.sharedwallet.data

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import com.ivy.sharedwallet.engine.LedgerTransport
import com.ivy.sharedwallet.engine.SharedLedgerException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Knows how to reach a shared ledger file given its location string.
 *
 * Bound into a Hilt set, so other backends (e.g. a Google Drive API plugin)
 * can contribute their own provider without changing the sync engine.
 */
interface LedgerTransportProvider {
    fun supports(location: String): Boolean

    fun create(location: String): LedgerTransport

    /**
     * Human readable name of the location, e.g. the file name.
     */
    fun displayName(location: String): String?
}

class LedgerTransportFactory @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards LedgerTransportProvider>,
) {
    fun create(location: String): LedgerTransport = provider(location).create(location)

    fun displayName(location: String): String? = try {
        provider(location).displayName(location)
    } catch (e: Exception) {
        null
    }

    private fun provider(location: String): LedgerTransportProvider =
        providers.firstOrNull { it.supports(location) }
            ?: error("No backend can open $location")
}

/**
 * A file picked with the Android file picker (Storage Access Framework).
 * Works with Google Drive, OneDrive, Dropbox, Nextcloud or local storage,
 * and doesn't need any API key: the cloud app does the syncing.
 */
class DocumentFileTransportProvider @Inject constructor(
    @ApplicationContext
    private val context: Context,
) : LedgerTransportProvider {
    override fun supports(location: String): Boolean = location.startsWith("content://")

    override fun create(location: String): LedgerTransport =
        DocumentFileTransport(context, Uri.parse(location))

    override fun displayName(location: String): String? =
        context.contentResolver.query(
            Uri.parse(location),
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}

class DocumentFileTransport(
    private val context: Context,
    private val uri: Uri,
) : LedgerTransport {
    override suspend fun read(): String? = runCancellableIo(OPERATION_READ) { signal ->
        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
            ?: throw FileNotFoundException(uri.toString())
        descriptor.use { afd ->
            afd.createInputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }

    override suspend fun write(content: String): Unit = runCancellableIo(OPERATION_WRITE) { signal ->
        val descriptor = openForWriting(signal)
            ?: throw FileNotFoundException(uri.toString())
        descriptor.use { afd ->
            afd.createOutputStream().bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(content)
                writer.flush()
            }
        }
    }

    private fun openForWriting(signal: CancellationSignal): AssetFileDescriptor? {
        val isGoogleDrive = uri.authority?.contains("com.google.android.apps.docs", ignoreCase = true) == true
        val modes = if (isGoogleDrive) listOf("w", "rwt", "wt") else listOf("wt", "w")
        var lastError: Exception? = null
        for (mode in modes) {
            try {
                return context.contentResolver.openAssetFileDescriptor(uri, mode, signal)
            } catch (e: IllegalArgumentException) {
                lastError = e
            } catch (e: FileNotFoundException) {
                lastError = e
            } catch (e: UnsupportedOperationException) {
                lastError = e
            }
        }
        lastError?.let { throw it }
        return null
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> runCancellableIo(
        operation: String,
        timeoutMs: Long = IO_TIMEOUT_MS,
        block: (CancellationSignal) -> T,
    ): T {
        val signal = CancellationSignal()
        val deferred = CompletableDeferred<T>()
        val finished = AtomicBoolean(false)
        val thread = Thread(
            {
                try {
                    val value = block(signal)
                    if (finished.compareAndSet(false, true)) {
                        deferred.complete(value)
                    }
                } catch (t: Throwable) {
                    if (finished.compareAndSet(false, true)) {
                        deferred.completeExceptionally(t)
                    }
                }
            },
            "shared-ledger-$operation",
        ).apply {
            isDaemon = true
            start()
        }
        return try {
            withTimeout(timeoutMs) {
                deferred.await()
            }
        } catch (e: TimeoutCancellationException) {
            finished.set(true)
            signal.cancel()
            thread.interrupt()
            throw SharedLedgerException.Timeout(operation, e)
        } catch (e: CancellationException) {
            finished.set(true)
            signal.cancel()
            thread.interrupt()
            throw e
        }
    }

    companion object {
        const val OPERATION_READ = "read"
        const val OPERATION_WRITE = "write"
        private const val IO_TIMEOUT_MS = 25_000L
    }
}
