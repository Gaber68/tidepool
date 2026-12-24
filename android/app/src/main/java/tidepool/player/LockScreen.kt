package tidepool.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/** Android draws the player on the lock screen from this notification. Switched off, a silent hidden one takes its place. */
@OptIn(UnstableApi::class)
class LockScreen(private val context: Context) : MediaNotification.Provider {
    private val normal = DefaultMediaNotificationProvider(context)

    override fun createNotification(
        session: MediaSession, buttons: ImmutableList<CommandButton>, actions: MediaNotification.ActionFactory, changed: MediaNotification.Provider.Callback,
    ): MediaNotification {
        if (isOn(context)) return normal.createNotification(session, buttons, actions, changed)
        // Playing with the screen off needs some notification, or Android stops the music.
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("hidden", "Playing without a player", NotificationManager.IMPORTANCE_MIN))
        manager.cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID) // for when the music is paused
        val hidden = NotificationCompat.Builder(context, "hidden").setSmallIcon(R.drawable.ic_pool).setContentTitle("Tidepool is playing")
            .setContentIntent(session.sessionActivity).setVisibility(NotificationCompat.VISIBILITY_SECRET).setSilent(true).build()
        // Its own number, because Android may block this one and would then leave the normal player up.
        return MediaNotification(HIDDEN_ID, hidden)
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) = normal.handleCustomCommand(session, action, extras)

    companion object {
        private const val HIDDEN_ID = 1002

        private fun settings(context: Context) = context.getSharedPreferences("settings", 0)
        fun isOn(context: Context) = settings(context).getBoolean("lockScreen", true)
        fun use(context: Context, on: Boolean) {
            settings(context).edit { putBoolean("lockScreen", on) }
            PlaybackService.running?.triggerNotificationUpdate()
        }
    }
}
