package com.skianime.app.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class PairingApi(
    client: OkHttpClient,
    private val endpoint: String = "$SOURCE_PROXY_URL/api/v1/pair",
    private val tokenProvider: () -> String = { "" }
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    suspend fun request(action: String, body: JSONObject, secret: String = ""): JSONObject = withContext(Dispatchers.IO) {
        withSourceRequests {
            val apiToken = tokenProvider()
            val request = Request.Builder().url("$endpoint/$action")
                .header("User-Agent", SOURCE_PROXY_USER_AGENT)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .apply {
                    if (apiToken.isNotBlank()) {
                        header("Authorization", "Bearer $apiToken")
                        if (secret.isNotBlank()) header("X-Pairing-Secret", secret)
                    } else if (secret.isNotBlank()) {
                        header("Authorization", "Bearer $secret")
                    }
                }.build()
            client.newCall(request).executeSource().use { response ->
                if (!response.isSuccessful) throw IOException(when (response.code) {
                    401 -> "Check Source access in Settings and start pairing again."
                    429 -> "Too many pairing attempts. Wait a minute and try again."
                    else -> "Pairing expired or was declined. Create a new code."
                })
                val source = response.body?.source() ?: throw IOException("Empty pairing response")
                source.request(64_001)
                if (source.buffer.size > 64_000) throw IOException("Invalid pairing response")
                JSONObject(source.readUtf8())
            }
        }
    }
}
