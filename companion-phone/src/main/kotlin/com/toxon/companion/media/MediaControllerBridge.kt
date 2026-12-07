package com.toxon.companion.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.toxon.companion.service.DriveNotificationListener
import com.toxon.companion.state.CompanionBridge
import com.toxon.protocol.CommandPacket
import com.toxon.protocol.MediaAction
import com.toxon.protocol.TelemetryPacket

/**
 * Observes active system [MediaController] sessions via [MediaSessionManager] and dispatches
 * remote transport commands received from the dashboard.
 */
class MediaControllerBridge(
    private val context: Context,
) {
    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerComponent = ComponentName(context, DriveNotificationListener::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeController: MediaController? = null
    private var started = false

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            publishCurrentState()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishCurrentState()
        }

        override fun onSessionDestroyed() {
            detachActiveController()
            refreshSessions()
        }
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            selectController(controllers.orEmpty())
        }

    fun start() {
        if (started) return
        try {
            mediaSessionManager.addOnActiveSessionsChangedListener(
                sessionsChangedListener,
                listenerComponent,
                mainHandler,
            )
            started = true
            refreshSessions()
        } catch (_: SecurityException) {
            // Notification access has not been granted yet; publish empty state gracefully.
            CompanionBridge.updateMedia(TelemetryPacket.MediaState(hasActiveSession = false))
        }
    }

    fun stop() {
        if (started) {
            runCatching {
                mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            }
            started = false
        }
        detachActiveController()
    }

    fun refreshSessions() {
        try {
            val controllers = mediaSessionManager.getActiveSessions(listenerComponent)
            selectController(controllers)
        } catch (_: SecurityException) {
            detachActiveController()
            CompanionBridge.updateMedia(TelemetryPacket.MediaState(hasActiveSession = false))
        }
    }

    fun handleCommand(command: CommandPacket.MediaCommand) {
        if (activeController == null) {
            refreshSessions()
        }
        val controller = activeController ?: return
        val controls = controller.transportControls
        val isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING

        when (command.action) {
            MediaAction.PLAY -> controls.play()
            MediaAction.PAUSE -> controls.pause()
            MediaAction.TOGGLE_PLAY_PAUSE -> if (isPlaying) controls.pause() else controls.play()
            MediaAction.NEXT -> controls.skipToNext()
            MediaAction.PREVIOUS -> controls.skipToPrevious()
        }
    }

    private fun selectController(controllers: List<MediaController>) {
        val preferred = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()

        if (preferred?.sessionToken != activeController?.sessionToken) {
            detachActiveController()
            activeController = preferred
            preferred?.registerCallback(controllerCallback, mainHandler)
        }
        publishCurrentState()
    }

    private fun detachActiveController() {
        activeController?.let { controller ->
            runCatching { controller.unregisterCallback(controllerCallback) }
        }
        activeController = null
    }

    private fun publishCurrentState() {
        val controller = activeController
        if (controller == null) {
            CompanionBridge.updateMedia(TelemetryPacket.MediaState(hasActiveSession = false))
            return
        }

        val metadata = controller.metadata
        val playback = controller.playbackState
        val pkg = controller.packageName
        val appName = runCatching {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)

        val title = metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: ""
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L

        CompanionBridge.updateMedia(
            TelemetryPacket.MediaState(
                hasActiveSession = true,
                packageName = pkg,
                appName = appName,
                title = title,
                artist = artist,
                album = album,
                isPlaying = playback?.state == PlaybackState.STATE_PLAYING,
                positionMs = playback?.position?.coerceAtLeast(0L) ?: 0L,
                durationMs = durationMs,
                playbackSpeed = playback?.playbackSpeed ?: 1f,
                updatedAtEpochMs = System.currentTimeMillis(),
            ),
        )
    }
}
