package com.skianime.app.data

import android.util.Base64
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal class PairingCrypto(private val keys: KeyPair = KeyPairGenerator.getInstance("EC").apply {
    initialize(ECGenParameterSpec("secp256r1"))
}.generateKeyPair()) {
    val publicKey: String = encode(keys.public.encoded)

    fun challenge(id: String, receiverKey: String, senderKey: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest("$id|$receiverKey|$senderKey".toByteArray(Charsets.UTF_8))
        var number = 0L
        for (i in 0..3) number = (number shl 8) or (hash[i].toLong() and 255)
        return (number % 1_000_000).toString().padStart(6, '0')
    }

    fun encrypt(id: String, peer: String, challenge: String, sessions: Map<TrackService, AccountSession>): JSONObject {
        val payload = JSONObject().put("version", 1).put("sessions", JSONObject().apply {
            sessions.forEach { (service, session) ->
                put(service.name, JSONObject().put("accessToken", session.accessToken).put("refreshToken", session.refreshToken)
                    .put("expiresAt", session.expiresAt))
            }
        })
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = cipher(Cipher.ENCRYPT_MODE, id, peer, challenge, nonce)
        return JSONObject().put("nonce", encode(nonce))
            .put("ciphertext", encode(cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))))
    }

    fun decrypt(id: String, peer: String, challenge: String, envelope: JSONObject): Map<TrackService, AccountSession> {
        val nonce = decode(envelope.getString("nonce"))
        val encrypted = decode(envelope.getString("ciphertext"))
        if (nonce.size != 12 || encrypted.size !in 17..48_000) throw IOException("Invalid pairing payload")
        val bytes = cipher(Cipher.DECRYPT_MODE, id, peer, challenge, nonce).doFinal(encrypted)
        val payload = JSONObject(String(bytes, Charsets.UTF_8))
        bytes.fill(0)
        if (payload.optInt("version") != 1) throw IOException("Unsupported pairing version")
        val sessions = payload.getJSONObject("sessions")
        if (sessions.length() !in 1..2) throw IOException("Invalid pairing accounts")
        return sessions.keys().asSequence().associate { name ->
            val service = TrackService.entries.firstOrNull { it.name == name } ?: throw IOException("Unknown account service")
            val item = sessions.getJSONObject(name)
            val refresh = item.optString("refreshToken")
            service to AccountSession(validAccessToken(item.getString("accessToken")),
                if (refresh.isBlank()) "" else validAccessToken(refresh), item.optLong("expiresAt").coerceAtLeast(0))
        }
    }

    private fun cipher(mode: Int, id: String, peer: String, challenge: String, nonce: ByteArray): Cipher {
        if (peer.length > 256) throw IOException("Invalid pairing public key")
        val remote = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(peer))) as? ECPublicKey
            ?: throw IOException("Invalid pairing public key")
        val expected = (keys.public as ECPublicKey).params
        if (remote.params.order != expected.order || remote.params.curve != expected.curve ||
            remote.params.generator != expected.generator || remote.params.cofactor != expected.cofactor) {
            throw IOException("Invalid pairing curve")
        }
        val shared = KeyAgreement.getInstance("ECDH").apply { init(keys.private); doPhase(remote, true) }.generateSecret()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(id.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val extracted = mac.doFinal(shared)
        shared.fill(0)
        mac.init(SecretKeySpec(extracted, "HmacSHA256"))
        val key = mac.doFinal("skianime-pair-v1\u0001".toByteArray(Charsets.UTF_8))
        extracted.fill(0)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD("$id|$challenge".toByteArray(Charsets.UTF_8))
            key.fill(0)
        }
    }

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
}
