package tidepool.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps music playing with the screen off, and feeds the lock screen and headphone buttons. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = MainScope()
    private var clock: Job? = null
    private val power by lazy { getSystemService(PowerManager::class.java) }
    val player get() = session?.player

    @OptIn(UnstableApi::class) // for the notification
    override fun onCreate() {
        super.onCreate()
        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(music, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        setMediaNotificationProvider(LockScreen(this))
        Library.openOnce(applicationContext)
        running = this
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    )
                ) return
                LastPlayed.save(this@PlaybackService, player, events.contains(Player.EVENT_TIMELINE_CHANGED))
                Widgets.draw(applicationContext)
                clock?.cancel()
                if (player.isPlaying) clock = scope.launch {
                    while (true) {
                        delay(1_000)
                        if (power.isInteractive) Widgets.drawTime(applicationContext)
                    }
                }
            }
        })
        session = MediaSession.Builder(this, player).setSessionActivity(openApp).setCallback(Songs()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        scope.cancel()
        running = null
        session?.run {
            LastPlayed.save(this@PlaybackService, player, false)
            player.release()
            release()
        }
        session = null
        Widgets.draw(applicationContext)
        super.onDestroy()
    }

    companion object {
        /** Set while the player exists. Used on the main thread only. */
        var running: PlaybackService? = null
            private set
    }

    /** The app sends only song paths; they become files here. */
    private inner class Songs : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { it.buildUpon().setUri(Uri.fromFile(fileFor(musicFolder(this@PlaybackService), it.mediaId))).build() },
        )
    }
}
