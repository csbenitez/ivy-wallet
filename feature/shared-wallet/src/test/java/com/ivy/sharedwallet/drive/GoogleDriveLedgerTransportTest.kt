package com.ivy.sharedwallet.drive

import com.ivy.sharedwallet.engine.SharedLedgerException
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GoogleDriveLedgerTransportTest {

    private class FakeDriveClient(
        var meta: DriveLedgerFile,
        var body: String = "",
        var errorOnMetadata: Exception? = null,
    ) : GoogleDriveLedgerClient {
        var updatedContent: String? = null
        var updateCalls = 0

        override suspend fun metadata(token: String, fileId: String): DriveLedgerFile {
            errorOnMetadata?.let { throw it }
            return meta
        }

        override suspend fun download(token: String, fileId: String): String = body

        override suspend fun createFile(token: String, name: String, content: String): DriveLedgerFile {
            meta = DriveLedgerFile(id = "created-1", name = name, version = "1", modifiedTime = "now")
            body = content
            return meta
        }

        override suspend fun updateFile(token: String, fileId: String, content: String): DriveLedgerFile {
            updateCalls++
            updatedContent = content
            meta = meta.copy(version = (meta.version.toInt() + 1).toString())
            return meta
        }
    }

    @Test
    fun `read captures version and caches file name`() = runTest {
        val client = FakeDriveClient(
            meta = DriveLedgerFile("f1", "budget.ivyshared.json", version = "3", modifiedTime = "t1"),
            body = "{\"ok\":true}",
        )
        var cachedName: String? = null
        val transport = GoogleDriveLedgerTransport(
            fileId = "f1",
            tokenProvider = { "token" },
            client = client,
            onFileName = { _, name -> cachedName = name },
        )

        val content = transport.read()
        content shouldBe "{\"ok\":true}"
        cachedName shouldBe "budget.ivyshared.json"

        transport.write("{\"ok\":false}")
        client.updateCalls shouldBe 1
        client.updatedContent shouldBe "{\"ok\":false}"
    }

    @Test
    fun `write throws Conflict when remote version changed since read`() = runTest {
        val client = FakeDriveClient(
            meta = DriveLedgerFile("f1", "budget.ivyshared.json", version = "3", modifiedTime = "t1"),
            body = "{\"ok\":true}",
        )
        val transport = GoogleDriveLedgerTransport(
            fileId = "f1",
            tokenProvider = { "token" },
            client = client,
        )

        transport.read()
        client.meta = client.meta.copy(version = "4")

        val error = runCatching { transport.write("{\"updated\":true}") }.exceptionOrNull()
        error.shouldBeInstanceOf<SharedLedgerException.Conflict>()
        client.updateCalls shouldBe 0
    }

    @Test
    fun `propagates unauthorized, forbidden, and not found errors`() = runTest {
        listOf(
            SharedLedgerException.Unauthorized(),
            SharedLedgerException.Forbidden(),
            SharedLedgerException.NotFound(),
        ).forEach { expected ->
            val client = FakeDriveClient(
                meta = DriveLedgerFile("f1", "x.json", version = "1", modifiedTime = "t"),
                errorOnMetadata = expected,
            )
            val transport = GoogleDriveLedgerTransport(
                fileId = "f1",
                tokenProvider = { "token" },
                client = client,
            )
            val error = runCatching { transport.read() }.exceptionOrNull()
            error shouldBe expected
        }
    }
}
