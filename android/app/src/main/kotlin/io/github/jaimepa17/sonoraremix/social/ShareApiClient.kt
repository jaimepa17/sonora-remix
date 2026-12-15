package io.github.jaimepa17.sonoraremix.social

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class PublishedShare(
    val id: String,
    val url: String,
    val expiresAt: String,
)

object ShareApiClient {
    const val BASE_URL = "https://sonoraremix.jgxdigital.com"

    fun publishPlaylist(payload: SharedPlaylistPayload): Result<PublishedShare> = runCatching {
        val conn = (URL("$BASE_URL/api/playlists").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { it.write(payload.toJsonString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()
            check(code in 200..299) { "HTTP $code: $body" }
            val json = JSONObject(body)
            PublishedShare(
                id = json.getString("id"),
                url = json.getString("url"),
                expiresAt = json.optString("expiresAt"),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun fetchSharedPlaylist(id: String): Result<SharedPlaylistPayload> = runCatching {
        val conn = (URL("$BASE_URL/api/playlists/$id").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() }
                .orEmpty()
            check(code in 200..299) { "HTTP $code: $body" }
            SharedPlaylistPayload.fromJsonString(body)
        } finally {
            conn.disconnect()
        }
    }
}
