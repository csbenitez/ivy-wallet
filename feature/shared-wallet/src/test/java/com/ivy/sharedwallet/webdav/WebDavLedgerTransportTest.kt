package com.ivy.sharedwallet.webdav

import com.ivy.sharedwallet.engine.SharedLedgerException
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class WebDavLedgerTransportTest {

    private class FakeWebDavClient(
        var getResult: WebDavGetResult = WebDavGetResult(content = null, etag = null, notFound = true),
        var putError: Exception? = null,
    ) : WebDavClient {
        var lastIfMatch: String? = null
        var lastIfNoneMatchStar: Boolean = false
        var lastPutContent: String? = null

        override suspend fun get(url: String, credentials: WebDavCredentials?): WebDavGetResult = getResult

        override suspend fun put(
            url: String,
            content: String,
            credentials: WebDavCredentials?,
            ifMatch: String?,
            ifNoneMatchStar: Boolean,
        ): WebDavPutResult {
            lastIfMatch = ifMatch
            lastIfNoneMatchStar = ifNoneMatchStar
            lastPutContent = content
            putError?.let { throw it }
            return WebDavPutResult(etag = "\"etag-2\"")
        }
    }

    @Test
    fun `read captures etag and write sends If-Match`() = runTest {
        val client = FakeWebDavClient(
            getResult = WebDavGetResult(content = "{\"a\":1}", etag = "\"etag-1\"", notFound = false)
        )
        val transport = WebDavLedgerTransport(
            url = "https://cloud.example.com/dav/family.ivyshared.json",
            client = client,
            credentialsProvider = { WebDavCredentials("alice", "secret") },
        )

        transport.read() shouldBe "{\"a\":1}"
        transport.write("{\"a\":2}")

        client.lastIfMatch shouldBe "\"etag-1\""
        client.lastIfNoneMatchStar shouldBe false
        client.lastPutContent shouldBe "{\"a\":2}"
    }

    @Test
    fun `404 returns null and subsequent write sends If-None-Match star`() = runTest {
        val client = FakeWebDavClient(
            getResult = WebDavGetResult(content = null, etag = null, notFound = true)
        )
        val transport = WebDavLedgerTransport(
            url = "https://cloud.example.com/dav/new.ivyshared.json",
            client = client,
            credentialsProvider = { null },
        )

        transport.read() shouldBe null
        transport.write("{\"created\":true}")

        client.lastIfMatch shouldBe null
        client.lastIfNoneMatchStar shouldBe true
    }

    @Test
    fun `write propagates Conflict on HTTP 412`() = runTest {
        val client = FakeWebDavClient(
            getResult = WebDavGetResult(content = "{\"a\":1}", etag = "\"etag-1\"", notFound = false),
            putError = SharedLedgerException.Conflict(),
        )
        val transport = WebDavLedgerTransport(
            url = "https://cloud.example.com/dav/family.ivyshared.json",
            client = client,
            credentialsProvider = { null },
        )

        transport.read()
        val error = runCatching { transport.write("{\"a\":2}") }.exceptionOrNull()
        error.shouldBeInstanceOf<SharedLedgerException.Conflict>()
    }

    @Test
    fun `displayName hides credentials and query strings`() {
        val label = WebDavLedgerTransportProvider.displayNameFor(
            "https://alice:supersecret@cloud.example.com/remote.php/dav/family.ivyshared.json?token=xyz"
        )
        label shouldBe "WebDAV · family.ivyshared.json"
    }
}
