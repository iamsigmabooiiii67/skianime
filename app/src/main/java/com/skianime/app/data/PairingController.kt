package com.skianime.app.data

import android.os.Build
import android.os.SystemClock
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class PairingPhase { IDLE, CONNECTING, RECEIVE, APPROVE, RECEIVING, SEND_WAIT, SEND_READY, COMPLETE, ERROR }
internal data class PairingState(
    val phase: PairingPhase = PairingPhase.IDLE,
    val code: String = "",
    val challenge: String = "",
    val device: String = "",
    val message: String = ""
)

internal class PairingController(
    private val scope: CoroutineScope,
    private val store: AccountStore,
    private val oauth: AccountOAuth,
    private val api: PairingApi
) {
    private class Ticket(val id: String, val secret: String)
    private val _state = MutableStateFlow(PairingState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var ticket: Ticket? = null
    private var approval: Boolean? = null
    private var sendRequested = false
    private var generation = 0

    fun receive() = start {
        val versions = TrackService.entries.associateWith { store.snapshot(it).version }
        val crypto = PairingCrypto()
        val response = api.request("create", JSONObject().put("publicKey", crypto.publicKey).put("device", Build.MODEL))
        val current = Ticket(response.getString("id"), response.getString("secret"))
        ticket = current
        val code = response.getString("code")
        _state.value = PairingState(PairingPhase.RECEIVE, code = code)
        poll {
            val status = api.request("status", body(current), current.secret)
            if (!status.optBoolean("claimed")) return@poll false
            val peer = status.getString("publicKey")
            val challenge = crypto.challenge(current.id, crypto.publicKey, peer)
            if (challenge != status.getString("challenge")) throw IOException("Pairing verification failed. Create a new code.")
            if (!status.optBoolean("approved")) {
                _state.value = PairingState(PairingPhase.APPROVE, code, challenge, status.optString("device"))
                approval?.let { accepted ->
                    api.request("approve", body(current).put("approved", accepted), current.secret)
                    approval = null
                    if (!accepted) throw IOException("Pairing declined.")
                }
                return@poll false
            }
            _state.value = PairingState(PairingPhase.RECEIVING, code, challenge, status.optString("device"))
            if (!status.optBoolean("ready")) return@poll false
            val envelope = api.request("receive", body(current), current.secret)
            if (peer != envelope.getString("publicKey") || challenge != envelope.getString("challenge")) {
                throw IOException("Pairing verification failed. Create a new code.")
            }
            val sessions = crypto.decrypt(current.id, peer, challenge, envelope)
            oauth.importPairedSessions(sessions, versions)
            _state.value = PairingState(PairingPhase.COMPLETE, message = "Accounts connected and saved securely on this device.")
            true
        }
    }

    fun claim(code: String, services: Set<TrackService>) = start {
        if (services.isEmpty() || !code.matches(Regex("\\d{8}"))) throw IOException("Choose accounts and enter the eight-digit TV code.")
        val crypto = PairingCrypto()
        val response = api.request("claim", JSONObject().put("code", code).put("publicKey", crypto.publicKey).put("device", Build.MODEL))
        val current = Ticket(response.getString("id"), response.getString("secret"))
        ticket = current
        val peer = response.getString("publicKey")
        val challenge = crypto.challenge(current.id, peer, crypto.publicKey)
        if (challenge != response.getString("challenge")) throw IOException("Pairing verification failed. Create a new code.")
        poll {
            val status = api.request("status", body(current), current.secret)
            if (status.getString("publicKey") != peer || status.getString("challenge") != challenge) {
                throw IOException("Pairing verification failed. Create a new code.")
            }
            val approved = status.optBoolean("approved")
            _state.value = PairingState(if (approved) PairingPhase.SEND_READY else PairingPhase.SEND_WAIT,
                challenge = challenge, device = response.optString("device"))
            if (!approved || !sendRequested) return@poll false
            val sessions = store.sessions.value.filterKeys { it in services }
            if (sessions.keys != services) throw IOException("The selected accounts changed. Pair again.")
            val envelope = crypto.encrypt(current.id, peer, challenge, sessions).put("id", current.id)
            api.request("send", envelope, current.secret)
            _state.value = PairingState(PairingPhase.COMPLETE, message = "Encrypted accounts sent. The TV will validate them before saving.")
            true
        }
    }

    fun approve(accepted: Boolean) { approval = accepted }
    fun send() { if (_state.value.phase == PairingPhase.SEND_READY) sendRequested = true }

    fun cancel() {
        generation++
        val previous = ticket
        ticket = null
        job?.cancel()
        _state.value = PairingState()
        if (previous != null) scope.launch {
            // Cancellation is best effort; undelivered ciphertext expires after three minutes.
            runCatching { api.request("cancel", body(previous), previous.secret) }
        }
    }

    private fun start(block: suspend () -> Unit) {
        cancel()
        approval = null
        sendRequested = false
        _state.value = PairingState(PairingPhase.CONNECTING)
        val currentGeneration = generation
        job = scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (currentGeneration == generation) _state.value = PairingState(PairingPhase.ERROR, message =
                    if (failure is IOException) failure.message.orEmpty() else "Pairing could not be verified. Create a new code.")
            } finally { if (currentGeneration == generation) ticket = null }
        }
    }

    private suspend fun poll(step: suspend () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 180_000
        while (SystemClock.elapsedRealtime() < end) {
            if (step()) return
            delay(1_500)
        }
        throw IOException("Pairing expired. Create a new code.")
    }

    private fun body(ticket: Ticket) = JSONObject().put("id", ticket.id)
}
