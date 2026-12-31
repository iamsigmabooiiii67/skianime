package com.skianime.app.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import org.json.JSONObject

data class AccountSession(
    val accessToken: String,
    val refreshToken: String = "",
    val expiresAt: Long = 0,
    val userName: String = ""
)

internal data class PendingLogin(
    val service: TrackService,
    val state: String,
    val verifier: String,
    val createdAt: Long
)

internal data class AccountSnapshot(val session: AccountSession?, val version: Long)
internal data class LoginAttempt(val login: PendingLogin, val version: Long)

class AccountStore(context: Context, private val vault: AccountVault = AccountVault(context)) {
    private val saved = vault.read()
    @Volatile internal var sourceDeviceKey: String = saved.optString("sourceDeviceKey")
        private set
    private var pending = saved.optJSONObject("pending")?.let { json ->
        TrackService.entries.firstOrNull { it.name == json.optString("service") }?.let { service ->
            PendingLogin(service, json.optString("state"), json.optString("verifier"), json.optLong("created"))
        }
    }
    private val versions = TrackService.entries.associateWith { 0L }.toMutableMap()
    private val _sessions = MutableStateFlow(
        TrackService.entries.mapNotNull { service ->
            val json = saved.optJSONObject(service.name) ?: return@mapNotNull null
            val token = json.optString("token").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            service to AccountSession(token, json.optString("refresh"), json.optLong("expires"), json.optString("user"))
        }.toMap()
    )
    val sessions = _sessions.asStateFlow()
    private val _anilistToken = MutableStateFlow(session(TrackService.ANILIST)?.accessToken.orEmpty())
    private val _malToken = MutableStateFlow(session(TrackService.MAL)?.accessToken.orEmpty())
    private val _anilistUser = MutableStateFlow(session(TrackService.ANILIST)?.userName.orEmpty())
    private val _malUser = MutableStateFlow(session(TrackService.MAL)?.userName.orEmpty())
    val anilistToken = _anilistToken.asStateFlow()
    val malToken = _malToken.asStateFlow()
    val anilistUser = _anilistUser.asStateFlow()
    val malUser = _malUser.asStateFlow()

    fun session(service: TrackService): AccountSession? = _sessions.value[service]

    @Synchronized
    internal fun replaceSourceDeviceKey(value: String) {
        persist(_sessions.value, pending, value)
        sourceDeviceKey = value
    }

    @Synchronized
    internal fun snapshot(service: TrackService): AccountSnapshot = AccountSnapshot(session(service), versions.getValue(service))

    @Synchronized
    fun save(service: TrackService, session: AccountSession?) {
        val updated = if (session == null) _sessions.value - service else _sessions.value + (service to session)
        val login = pending?.takeUnless { it.service == service }
        persist(updated, login)
        pending = login
        versions[service] = versions.getValue(service) + 1
        publish(updated)
    }

    @Synchronized
    internal fun saveIfCurrent(service: TrackService, version: Long, session: AccountSession): Boolean {
        if (versions.getValue(service) != version) return false
        save(service, session)
        return true
    }

    @Synchronized
    internal fun saveAllIfCurrent(expected: Map<TrackService, Long>, sessions: Map<TrackService, AccountSession>): Boolean {
        if (sessions.isEmpty() || sessions.keys.any { expected[it] != versions[it] }) return false
        val updated = _sessions.value + sessions
        val login = pending?.takeUnless { it.service in sessions }
        persist(updated, login)
        pending = login
        sessions.keys.forEach { versions[it] = versions.getValue(it) + 1 }
        publish(updated)
        return true
    }

    @Synchronized
    internal fun renewIfCurrent(version: Long, previousToken: String, renewed: AccountSession): Boolean {
        if (versions.getValue(TrackService.MAL) != version || session(TrackService.MAL)?.accessToken != previousToken) return false
        val updated = _sessions.value + (TrackService.MAL to renewed)
        // A background refresh must preserve a browser sign-in already in progress.
        persist(updated, pending)
        publish(updated)
        return true
    }

    @Synchronized
    internal fun begin(login: PendingLogin) {
        persist(_sessions.value, login)
        pending?.service?.takeIf { it != login.service }?.let { versions[it] = versions.getValue(it) + 1 }
        versions[login.service] = versions.getValue(login.service) + 1
        pending = login
    }

    @Synchronized
    internal fun cancelLogin(service: TrackService) {
        val login = pending?.takeUnless { it.service == service }
        persist(_sessions.value, login)
        pending = login
        versions[service] = versions.getValue(service) + 1
    }

    @Synchronized
    internal fun consumeLogin(service: TrackService, state: String, now: Long): LoginAttempt {
        val login = pending ?: throw IOException("This sign-in has expired. Connect your account again.")
        if (login.service != service ||
            state.isBlank() ||
            !MessageDigest.isEqual(login.state.toByteArray(Charsets.UTF_8), state.toByteArray(Charsets.UTF_8))
        ) {
            throw IOException("This sign-in does not match your request. Open Settings and connect again.")
        }
        persist(_sessions.value, null)
        pending = null
        if (now < login.createdAt || now - login.createdAt > LOGIN_TIMEOUT_MS) {
            throw IOException("This sign-in has expired. Connect your account again.")
        }
        return LoginAttempt(login, versions.getValue(service))
    }

    @Synchronized
    internal fun migrateLegacy(prefs: SharedPreferences) {
        val updated = _sessions.value.toMutableMap()
        for (service in TrackService.entries) {
            val prefix = if (service == TrackService.ANILIST) "anilist" else "mal"
            val token = prefs.getString("${prefix}_token", "").orEmpty()
            if (service !in updated && token.isNotBlank()) {
                updated[service] = AccountSession(token, userName = prefs.getString("${prefix}_user", "").orEmpty())
            }
        }
        if (updated != _sessions.value) {
            persist(updated, pending)
            publish(updated)
        }
        prefs.edit().remove("anilist_token").remove("mal_token")
            .remove("anilist_user").remove("mal_user").commit()
    }

    private fun publish(updated: Map<TrackService, AccountSession>) {
        _sessions.value = updated
        _anilistToken.value = updated[TrackService.ANILIST]?.accessToken.orEmpty()
        _malToken.value = updated[TrackService.MAL]?.accessToken.orEmpty()
        _anilistUser.value = updated[TrackService.ANILIST]?.userName.orEmpty()
        _malUser.value = updated[TrackService.MAL]?.userName.orEmpty()
    }

    private fun persist(sessions: Map<TrackService, AccountSession>, login: PendingLogin?, deviceKey: String = sourceDeviceKey) {
        val json = JSONObject()
        if (deviceKey.isNotBlank()) json.put("sourceDeviceKey", deviceKey)
        sessions.forEach { (service, session) ->
            json.put(
                service.name,
                JSONObject()
                    .put("token", session.accessToken).put("refresh", session.refreshToken)
                    .put("expires", session.expiresAt).put("user", session.userName)
            )
        }
        login?.let {
            json.put(
                "pending",
                JSONObject().put("service", it.service.name).put("state", it.state)
                    .put("verifier", it.verifier).put("created", it.createdAt)
            )
        }
        vault.write(json)
    }

    private companion object {
        const val LOGIN_TIMEOUT_MS = 15 * 60 * 1000L
    }
}

class AccountVault(context: Context, private val key: () -> SecretKey = ::accountKey) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "accounts.enc"))

    internal fun read(): JSONObject = try {
        val bytes = file.openRead().use { it.readBytes() }
        if (bytes.size < 29) throw IOException("Invalid account storage")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
    } catch (_: GeneralSecurityException) {
        reset()
    } catch (_: IOException) {
        reset()
    } catch (_: JSONException) {
        reset()
    }

    internal fun write(json: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
    }

    private fun reset(): JSONObject {
        // A missing device key or damaged ciphertext requires a fresh account connection.
        file.delete()
        return JSONObject()
    }
}

@Synchronized
private fun accountKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ACCOUNT_KEY_ALIAS, null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(
            KeyGenParameterSpec.Builder(ACCOUNT_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
    }.generateKey()
}

private const val ACCOUNT_KEY_ALIAS = "skianime.accounts.v1"
