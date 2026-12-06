package com.skianime.app.data

import android.util.Base64
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

internal const val ANILIST_CLIENT_ID = "59042"
internal const val MAL_CLIENT_ID = "8b0acabb56e33ac1c5c7490345939b0f"
internal const val ANILIST_REDIRECT = "com.skianime.app://oauth/anilist"
internal const val MAL_REDIRECT = "com.skianime.app://oauth/mal"

data class AccountConnectionState(val busy: Boolean = false, val message: String? = null)

class AccountOAuth(
    private val accounts: AccountStore,
    private val anilist: AniListApi,
    private val mal: MalApi,
    private val malTokens: MalTokenClient,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val _state = MutableStateFlow(AccountConnectionState())
    val state = _state.asStateFlow()

    fun authorizationUrl(service: TrackService): String {
        val login = PendingLogin(service, randomString(), if (service == TrackService.MAL) randomString(64) else "", now())
        accounts.begin(login)
        _state.value = AccountConnectionState(message = "Finish connecting ${service.label} in your browser.")
        val base = if (service == TrackService.ANILIST) "https://anilist.co/api/v2/oauth/authorize"
        else "https://myanimelist.net/v1/oauth2/authorize"
        return base.toHttpUrl().newBuilder()
            .addQueryParameter("client_id", if (service == TrackService.ANILIST) ANILIST_CLIENT_ID else MAL_CLIENT_ID)
            .addQueryParameter("response_type", if (service == TrackService.ANILIST) "token" else "code")
            .addQueryParameter("state", login.state)
            .apply {
                if (service == TrackService.MAL) {
                    addQueryParameter("redirect_uri", MAL_REDIRECT)
                    // MAL currently supports only the plain PKCE challenge method.
                    addQueryParameter("code_challenge", login.verifier)
                    addQueryParameter("code_challenge_method", "plain")
                }
                // AniList's implicit flow uses its registered callback; redirect_uri can trigger unsupported_grant_type after login.
            }.build().toString()
    }

    fun browserUnavailable(service: TrackService) {
        accounts.cancelLogin(service)
        _state.value = AccountConnectionState(message = "No browser could open. Install a browser or use manual token entry below.")
    }

    fun disconnect(service: TrackService) {
        accounts.save(service, null)
        _state.value = AccountConnectionState(message = "${service.label} disconnected from this device.")
    }

    suspend fun complete(callback: String) {
        _state.value = AccountConnectionState(busy = true)
        try {
            val parsed = parseAccountCallback(callback)
            val attempt = accounts.consumeLogin(parsed.service, parsed.parameters["state"].orEmpty(), now())
            if (parsed.parameters.containsKey("error")) throw IOException("Account connection was cancelled or declined.")
            val session = when (parsed.service) {
                TrackService.ANILIST -> {
                    if (!parsed.fragment) throw IOException("Invalid AniList callback. Connect again from Settings.")
                    val token = validAccessToken(parsed.parameters["access_token"].orEmpty())
                    if (!parsed.parameters["token_type"].equals("Bearer", ignoreCase = true)) {
                        throw IOException("AniList returned an unsupported token. Connect again.")
                    }
                    val lifetime = parsed.parameters["expires_in"]?.toLongOrNull()
                        ?.takeIf { it in 1..MAX_TOKEN_LIFETIME_SECONDS }
                        ?: throw IOException("AniList did not return a valid token lifetime.")
                    AccountSession(token, expiresAt = now() + lifetime * 1000)
                }
                TrackService.MAL -> malTokens.exchange(
                    parsed.parameters["code"]?.takeIf { it.isNotBlank() && it.length <= 8192 }
                        ?: throw IOException("MyAnimeList did not return a sign-in code."),
                    attempt.login.verifier
                )
            }
            saveVerified(parsed.service, attempt.version, session)
        } catch (cancelled: CancellationException) {
            _state.value = AccountConnectionState(message = "Sign-in was interrupted. Connect again from Settings.")
            throw cancelled
        } catch (failure: Exception) {
            _state.value = AccountConnectionState(message = accountError(failure))
        }
    }

    suspend fun importToken(service: TrackService, token: String) {
        _state.value = AccountConnectionState(busy = true)
        try {
            accounts.cancelLogin(service)
            val version = accounts.snapshot(service).version
            saveVerified(service, version, AccountSession(validAccessToken(token.trim())))
        } catch (cancelled: CancellationException) {
            _state.value = AccountConnectionState(message = "Account check was interrupted. Try again.")
            throw cancelled
        } catch (failure: Exception) {
            _state.value = AccountConnectionState(message = accountError(failure))
        }
    }

    internal suspend fun importPairedSessions(sessions: Map<TrackService, AccountSession>, versions: Map<TrackService, Long>) =
        withContext(Dispatchers.IO) {
            val verified = sessions.mapValues { (service, supplied) ->
                validAccessToken(supplied.accessToken)
                var session = supplied
                if (session.expiresAt > 0 && session.expiresAt <= now()) {
                    if (service != TrackService.MAL || session.refreshToken.isBlank()) throw IOException("A shared session expired. Reconnect on your phone.")
                    session = malTokens.refresh(validAccessToken(session.refreshToken))
                }
                val name = when (service) {
                    TrackService.ANILIST -> anilist.viewerName(session.accessToken)
                    TrackService.MAL -> mal.viewerName(session.accessToken)
                }
                session.copy(userName = name)
            }
            if (!accounts.saveAllIfCurrent(versions, verified)) throw IOException("Accounts changed during pairing. Create a new code.")
        }

    private suspend fun saveVerified(service: TrackService, version: Long, session: AccountSession) = withContext(Dispatchers.IO) {
        val name = when (service) {
            TrackService.ANILIST -> anilist.viewerName(session.accessToken)
            TrackService.MAL -> mal.viewerName(session.accessToken)
        }
        if (!accounts.saveIfCurrent(service, version, session.copy(userName = name))) {
            throw IOException("The account connection changed. Connect again if needed.")
        }
        _state.value = AccountConnectionState(message = "${service.label} connected as $name.")
    }
}

internal data class AccountCallback(val service: TrackService, val parameters: Map<String, String>, val fragment: Boolean)

internal fun parseAccountCallback(value: String): AccountCallback {
    if (value.length > 32_768) throw IOException("Invalid sign-in callback.")
    val uri = try {
        URI(value)
    } catch (_: java.net.URISyntaxException) {
        throw IOException("Invalid sign-in callback.")
    }
    val service = when {
        uri.scheme == "com.skianime.app" && uri.rawAuthority == "oauth" && uri.rawPath == "/anilist" -> TrackService.ANILIST
        uri.scheme == "com.skianime.app" && uri.rawAuthority == "oauth" && uri.rawPath == "/mal" -> TrackService.MAL
        else -> throw IOException("Unrecognized sign-in callback.")
    }
    val fragment = uri.rawFragment != null
    if (fragment && (uri.rawQuery != null || service == TrackService.MAL)) {
        throw IOException("Invalid sign-in callback parameters.")
    }
    val raw = uri.rawFragment ?: uri.rawQuery ?: throw IOException("Missing sign-in callback parameters.")
    val params = linkedMapOf<String, String>()
    try {
        for (field in raw.split('&')) {
            val key = URLDecoder.decode(field.substringBefore('='), "UTF-8")
            val text = URLDecoder.decode(field.substringAfter('=', ""), "UTF-8")
            if (params.put(key, text) != null) throw IOException("Duplicate sign-in callback parameters.")
        }
    } catch (_: IllegalArgumentException) {
        throw IOException("Invalid sign-in callback encoding.")
    }
    return AccountCallback(service, params, fragment)
}

internal fun validAccessToken(token: String): String {
    if (token.length !in 1..8192 || token.any { it.code !in 33..126 }) {
        throw IOException("Invalid account token. Connect again from Settings.")
    }
    return token
}

private fun randomString(bytes: Int = 32): String = Base64.encodeToString(
    ByteArray(bytes).also { SecureRandom().nextBytes(it) },
    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
)

private fun accountError(failure: Exception): String = when (failure) {
    is AccountHttpException -> failure.message.orEmpty()
    is IOException -> failure.message?.takeIf { !it.contains("http", ignoreCase = true) && it.length <= 180 }
        ?: "Could not connect to the account service. Check your connection and try again."
    else -> "Could not complete sign-in. Connect again from Settings."
}

internal const val MAX_TOKEN_LIFETIME_SECONDS = 2L * 366 * 24 * 60 * 60
