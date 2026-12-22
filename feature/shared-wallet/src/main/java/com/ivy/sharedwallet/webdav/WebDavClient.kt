package com.ivy.sharedwallet.webdav

import android.util.Base64
import com.ivy.sharedwallet.engine.SharedLedgerException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class WebDavGetResult(
    val content: String?,
    val etag: String?,
    val notFound: Boolean,
)

data class WebDavPutResult(
    val etag: String?,
)

interface WebDavClient {
    suspend fun get(
        url: String,
        credentials: WebDavCredentials?,
    ): WebDavGetResult

    suspend fun put(
        url: String,
        content: String,
        credentials: WebDavCredentials?,
        ifMatch: String?,
        ifNoneMatchStar: Boolean,
    ): WebDavPutResult
}

/**
 * Minimal Ktor WebDAV client using HTTP GET/PUT with ETag optimistic concurrency.
 *
 * Uses a dedicated HttpClient without HTTP logging so credentials and financial
 * data are never written to logs.
 */
@Singleton
class KtorWebDavClient @Inject constructor() : WebDavClient {
    private val httpClient by lazy {
        HttpClient {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
            }
        }
    }

    override suspend fun get(
        url: String,
        credentials: WebDavCredentials?,
    ): WebDavGetResult {
        val response = httpClient.get(url) {
            header(HttpHeaders.CacheControl, NO_CACHE)
            credentials?.takeUnless { it.isBlank }?.let {
                header(HttpHeaders.Authorization, basicAuthHeader(it))
            }
        }
        return when {
            response.status.value == HTTP_NOT_FOUND -> WebDavGetResult(
                content = null,
                etag = null,
                notFound = true,
            )

            response.status.isSuccess() -> WebDavGetResult(
                content = response.bodyAsText(),
                etag = response.headers[HttpHeaders.ETag],
                notFound = false,
            )

            else -> throw response.toException("WebDAV GET failed")
        }
    }

    override suspend fun put(
        url: String,
        content: String,
        credentials: WebDavCredentials?,
        ifMatch: String?,
        ifNoneMatchStar: Boolean,
    ): WebDavPutResult {
        val response = httpClient.put(url) {
            credentials?.takeUnless { it.isBlank }?.let {
                header(HttpHeaders.Authorization, basicAuthHeader(it))
            }
            when {
                ifMatch != null -> header(HttpHeaders.IfMatch, ifMatch)
                ifNoneMatchStar -> header(HttpHeaders.IfNoneMatch, "*")
            }
            setBody(TextContent(text = content, contentType = ContentType.Application.Json))
        }
        if (!response.status.isSuccess()) {
            throw response.toException("WebDAV PUT failed")
        }
        return WebDavPutResult(etag = response.headers[HttpHeaders.ETag])
    }

    private suspend fun HttpResponse.toException(prefix: String): Exception {
        val code = status.value
        val snippet = bodyAsText().take(MAX_ERROR_LENGTH)
        return when (code) {
            HTTP_UNAUTHORIZED -> SharedLedgerException.Unauthorized()
            HTTP_FORBIDDEN -> SharedLedgerException.Forbidden()
            HTTP_NOT_FOUND, HTTP_CONFLICT -> SharedLedgerException.NotFound()
            HTTP_PRECONDITION_FAILED -> SharedLedgerException.Conflict()
            else -> IOException("$prefix ($code): $snippet")
        }
    }

    private fun basicAuthHeader(credentials: WebDavCredentials): String {
        val raw = "${credentials.username}:${credentials.password}".toByteArray(Charsets.UTF_8)
        return "Basic ${Base64.encodeToString(raw, Base64.NO_WRAP)}"
    }

    private companion object {
        const val NO_CACHE = "no-cache"
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val REQUEST_TIMEOUT_MS = 25_000L
        const val SOCKET_TIMEOUT_MS = 25_000L
        const val MAX_ERROR_LENGTH = 300
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_CONFLICT = 409
        const val HTTP_PRECONDITION_FAILED = 412
    }
}
