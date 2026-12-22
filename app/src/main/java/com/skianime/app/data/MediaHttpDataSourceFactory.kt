package com.skianime.app.data

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

@OptIn(UnstableApi::class)
internal fun mediaHttpDataSourceFactory(
    pageUrl: String,
    relayUrl: String,
    relayToken: String,
    connectTimeoutMs: Int = 6_000,
    readTimeoutMs: Int = 8_000
): DataSource.Factory {
    val client = mediaHttpClient.newBuilder()
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()
        .withMediaRequestHeaders(pageUrl, relayUrl, relayToken)
    return OkHttpDataSource.Factory(client)
}

internal fun OkHttpClient.withMediaRequestHeaders(
    pageUrl: String,
    relayUrl: String,
    relayToken: String
): OkHttpClient {
    val relay = relayUrl.toHttpUrlOrNull()
    val origin = pageUrl.toHttpUrlOrNull()?.mediaOrigin() ?: "https://anizone.to"
    return newBuilder()
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val viaRelay = relay != null && request.url.sameOrigin(relay)
            // Network interceptors run again after redirects, before each actual HTTP hop.
            val outbound = request.newBuilder()
                .removeHeader("Authorization")
                .header("Referer", pageUrl)
                .header("Origin", origin)
                .header("User-Agent", if (viaRelay) SOURCE_PROXY_USER_AGENT else MEDIA_USER_AGENT)
            if (viaRelay && relayToken.isNotBlank()) {
                outbound.header("Authorization", "Bearer $relayToken")
            }
            chain.proceed(outbound.build())
        }
        .build()
}

private fun HttpUrl.sameOrigin(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port

private fun HttpUrl.mediaOrigin(): String {
    val originHost = if (host.contains(':')) "[$host]" else host
    val originPort = port.takeUnless { it == HttpUrl.defaultPort(scheme) }?.let { ":$it" }.orEmpty()
    return "$scheme://$originHost$originPort"
}

private val mediaHttpClient = OkHttpClient()
private const val MEDIA_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"
