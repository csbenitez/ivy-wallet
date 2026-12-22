@file:Suppress("DataClassTypedIDs", "DataClassDefaultValues")

package com.ivy.sharedwallet.drive

import androidx.annotation.Keep
import com.ivy.sharedwallet.engine.SharedLedgerException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

interface GoogleDriveLedgerClient {
    suspend fun metadata(token: String, fileId: String): DriveLedgerFile

    suspend fun download(token: String, fileId: String): String

    suspend fun createFile(token: String, name: String, content: String): DriveLedgerFile

    suspend fun updateFile(token: String, fileId: String, content: String): DriveLedgerFile
}

@Keep
@Serializable
data class DriveLedgerFile(
    @SerialName("id")
    val id: String,
    @SerialName("name")
    val name: String,
    @SerialName("version")
    val version: String,
    @SerialName("modifiedTime")
    val modifiedTime: String,
    @SerialName("webViewLink")
    val webViewLink: String? = null,
)

@Keep
@Serializable
private data class DriveLedgerFileMetadata(
    @SerialName("name")
    val name: String,
    @SerialName("mimeType")
    val mimeType: String,
)

/**
 * Direct Google Drive REST v3 client for shared workspace JSON files.
 *
 * Uses a dedicated Ktor client without HTTP logging so OAuth tokens and financial
 * data are never written to logs.
 */
@Singleton
class GoogleDriveLedgerRestClient @Inject constructor(
    private val json: Json,
) : GoogleDriveLedgerClient {
    private val httpClient by lazy {
        HttpClient {
            expectSuccess = false
            install(ContentNegotiation) {
                json(json)
            }
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
                socketTimeoutMillis = SOCKET_TIMEOUT_MS
            }
        }
    }

    override suspend fun metadata(token: String, fileId: String): DriveLedgerFile =
        httpClient.get("$DRIVE_URL/files/$fileId") {
            bearerAuth(token)
            header(HttpHeaders.CacheControl, NO_CACHE)
            parameter("fields", FILE_FIELDS)
            parameter("supportsAllDrives", true)
        }.ensureSuccess().body()

    override suspend fun download(token: String, fileId: String): String =
        httpClient.get("$DRIVE_URL/files/$fileId") {
            bearerAuth(token)
            header(HttpHeaders.CacheControl, NO_CACHE)
            parameter("alt", "media")
            parameter("supportsAllDrives", true)
        }.ensureSuccess().bodyAsText()

    override suspend fun createFile(token: String, name: String, content: String): DriveLedgerFile {
        val boundary = "ivy-${UUID.randomUUID()}"
        val metaJson = json.encodeToString(
            DriveLedgerFileMetadata(name = name, mimeType = ContentType.Application.Json.toString())
        )
        val multipartBody = buildString {
            append("--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metaJson).append("\r\n")
            append("--$boundary\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(content).append("\r\n")
            append("--$boundary--")
        }
        return httpClient.post("$UPLOAD_URL/files") {
            bearerAuth(token)
            parameter("uploadType", "multipart")
            parameter("fields", FILE_FIELDS)
            parameter("supportsAllDrives", true)
            setBody(
                TextContent(
                    text = multipartBody,
                    contentType = ContentType.parse("multipart/related; boundary=$boundary"),
                )
            )
        }.ensureSuccess().body()
    }

    override suspend fun updateFile(token: String, fileId: String, content: String): DriveLedgerFile =
        httpClient.patch("$UPLOAD_URL/files/$fileId") {
            bearerAuth(token)
            parameter("uploadType", "media")
            parameter("fields", FILE_FIELDS)
            parameter("supportsAllDrives", true)
            setBody(TextContent(text = content, contentType = ContentType.Application.Json))
        }.ensureSuccess().body()

    private suspend fun HttpResponse.ensureSuccess(): HttpResponse {
        if (status.isSuccess()) return this
        val code = status.value
        val snippet = bodyAsText().take(MAX_ERROR_LENGTH)
        val error = when (code) {
            HTTP_UNAUTHORIZED -> SharedLedgerException.Unauthorized()
            HTTP_FORBIDDEN -> SharedLedgerException.Forbidden()
            HTTP_NOT_FOUND -> SharedLedgerException.NotFound()
            HTTP_PRECONDITION_FAILED -> SharedLedgerException.Conflict()
            else -> IOException("Google Drive error $code: $snippet")
        }
        throw error
    }

    private companion object {
        const val DRIVE_URL = "https://www.googleapis.com/drive/v3"
        const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3"
        const val FILE_FIELDS = "id,name,version,modifiedTime,webViewLink"
        const val NO_CACHE = "no-cache"
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val REQUEST_TIMEOUT_MS = 25_000L
        const val SOCKET_TIMEOUT_MS = 25_000L
        const val MAX_ERROR_LENGTH = 300
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_PRECONDITION_FAILED = 412
    }
}
