package com.skianime.app

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.skianime.app.ui.SkianimeRoot
import com.skianime.app.ui.theme.SkianimeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val deepLinkAnime = mutableStateOf(0)
    private val accountCallback = mutableStateOf(0)
    var pipMode by mutableStateOf(false)
        private set
    private val pip = PipPlayback()
    private var enteredPip = false
    private var receiverRegistered = false
    private val pipSupported by lazy {
        Build.VERSION.SDK_INT >= 26 && !isTelevision() &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    private val pipListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player !== pip.player) return
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || player.playWhenReady || player.playerError != null ||
                player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED
            ) pip.cancelResume()
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_PLAYER_ERROR) ||
                events.contains(Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) updatePip()
        }
    }
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!pipMode) return
            when (intent.action) {
                PIP_PLAY -> pip.player?.play()
                PIP_PAUSE -> {
                    pip.cancelResume()
                    pip.player?.pause()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLinkAnime.value = intent.getIntExtra(EXTRA_ANIME_ID, 0)
        requestNotificationPermission()
        ContextCompat.registerReceiver(this, pipReceiver,
            IntentFilter().apply { addAction(PIP_PLAY); addAction(PIP_PAUSE) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        val container = (application as SkianimeApp).container
        handleAccountCallback(intent)
        setContent {
            val themeMode by container.settings.themeMode.collectAsStateWithLifecycle()
            val dynamicColor by container.settings.dynamicColor.collectAsStateWithLifecycle()
            val uiStyle by container.settings.uiStyle.collectAsStateWithLifecycle()
            val ready by container.localReady.collectAsStateWithLifecycle()
            val failed by container.localFailed.collectAsStateWithLifecycle()
            ReportDrawnWhen { ready || failed }
            SkianimeTheme(themeMode = themeMode, dynamicColor = dynamicColor, uiStyle = uiStyle) {
                if (ready) {
                    SkianimeRoot(container, initialAnimeId = deepLinkAnime.value, accountCallback = accountCallback.value)
                } else Surface(Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) {
                        if (failed) Text("Could not open local storage. Check free space and restart Skianime.")
                        else CircularProgressIndicator()
                    }
                }
            }
        }
    }

    fun attachPipPlayer(player: Player?, canAutoResume: () -> Boolean = { true }) {
        pip.player?.removeListener(pipListener)
        pip.attach(player, canAutoResume)
        player?.addListener(pipListener)
        updatePip()
    }

    fun detachPipPlayer(player: Player) {
        if (pip.player === player) attachPipPlayer(null)
    }

    private fun updatePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported) return
        val player = pip.player
        val playing = player?.playWhenReady == true && player.playbackState != Player.STATE_ENDED
        val action = if (playing) PIP_PAUSE else PIP_PLAY
        val title = if (playing) "Pause" else "Play"
        val pending = PendingIntent.getBroadcast(this, 70,
            Intent(action).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
            .setActions(if (player == null) emptyList() else listOf(RemoteAction(
                Icon.createWithResource(this, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                title, title, pending)))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(pip.canAutoEnter())
        try { setPictureInPictureParams(builder.build()) }
        catch (_: IllegalStateException) { /* The window may already be closing. */ }
        catch (_: IllegalArgumentException) { /* Some OEM windows reject PiP parameters. */ }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            Build.VERSION.SDK_INT > Build.VERSION_CODES.R || !pipSupported
        ) return
        if (!pip.canAutoEnter()) return
        try { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
        catch (_: IllegalStateException) { /* onStop handles background playback if entry fails. */ }
        catch (_: IllegalArgumentException) { /* Some OEM windows reject PiP parameters. */ }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pipMode = inPip
        if (inPip) {
            enteredPip = true
            pip.resumeIfPending()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isInPictureInPictureMode) {
            enteredPip = false
            pipMode = false
        }
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations || isInPictureInPictureMode || pipMode) return
        pip.pauseForStop()
        if (enteredPip) finish()
    }

    override fun onStart() {
        super.onStart()
        if (!isInPictureInPictureMode) pip.resumeIfPending()
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(pipReceiver)
            receiverRegistered = false
        }
        pip.player?.removeListener(pipListener)
        pip.attach(null)
        pipMode = false
        enteredPip = false
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLinkAnime.value = intent.getIntExtra(EXTRA_ANIME_ID, 0)
        handleAccountCallback(intent)
    }

    private fun handleAccountCallback(intent: Intent) {
        val callback = intent.data ?: return
        if (intent.action != Intent.ACTION_VIEW || callback.scheme != "com.skianime.app") return
        // Remove credentials from the retained Activity intent before any network work.
        intent.data = null
        accountCallback.value++
        lifecycleScope.launch {
            (application as SkianimeApp).container.accounts.complete(callback.toString())
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    companion object {
        const val EXTRA_ANIME_ID = "anime_id"
        private const val PIP_PLAY = "com.skianime.app.PIP_PLAY"
        private const val PIP_PAUSE = "com.skianime.app.PIP_PAUSE"
    }
}
