package tidepool.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ThumbnailUtils
import android.widget.RemoteViews
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.R as Icons
import androidx.media3.session.SessionToken
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

// Android lists each widget by its class.
class BarWidget : TidepoolWidget()
class BigWidget : TidepoolWidget()
class SmallWidget : TidepoolWidget()

abstract class TidepoolWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Widgets.draw(context.applicationContext).invokeOnCompletion { pending.finish() }
    }
}

enum class Widget(val label: String, val about: String, val layout: Int, private val type: Class<out TidepoolWidget>) {
    BAR("Bar", "The song with back, pause and next", R.layout.widget_bar, BarWidget::class.java),
    BIG("Big player", "Also moves through the song and changes the volume", R.layout.widget_big, BigWidget::class.java),
    SMALL("Cover", "A square with the cover and a play button", R.layout.widget_small, SmallWidget::class.java);

    fun name(context: Context) = ComponentName(context, type)
    fun placed(context: Context): IntArray = AppWidgetManager.getInstance(context).getAppWidgetIds(name(context))

    fun isOn(context: Context) = context.packageManager.getComponentEnabledSetting(name(context)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    fun use(context: Context, on: Boolean) = context.packageManager.setComponentEnabledSetting(
        name(context), if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
    )

    fun add(context: Context) {
        val asked = try {
            AppWidgetManager.getInstance(context).requestPinAppWidget(name(context), null, null)
        } catch (_: RuntimeException) {
            false // just switched on, and Android has not noticed yet
        }
        if (!asked) Library.message = "Hold your finger on an empty spot of the home screen, tap Widgets and pick Tidepool."
    }
}

/** What was playing, so the widgets still show it and can start it again after Android closed the app. */
object LastPlayed {
    private fun saved(context: Context) = context.getSharedPreferences("playing", 0)

    fun save(context: Context, player: Player, songsChanged: Boolean) {
        val now = player.currentMediaItem ?: return
        saved(context).edit {
            if (songsChanged) putString("songs", JSONArray(List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }).toString())
            putString("song", now.mediaId)
            putString("artist", player.mediaMetadata.artist?.toString())
            putLong("position", player.currentPosition)
            putLong("length", player.duration.coerceAtLeast(0))
        }
    }

    fun read(context: Context): Now? = saved(context).run {
        val song = getString("song", null)?.takeIf { fileFor(musicFolder(context), it).exists() } ?: return null
        Now(song, getString("artist", null), false, getLong("position", 0), getLong("length", 0))
    }

    fun restore(context: Context, player: Player) {
        val now = read(context) ?: return
        val songs = JSONArray(saved(context).getString("songs", "[]")).let { list -> List(list.length()) { list.getString(it) } }
            .filter { fileFor(musicFolder(context), it).exists() }.ifEmpty { listOf(now.song) }
        player.setMediaItems(songs.map(::mediaItem), songs.indexOf(now.song).coerceAtLeast(0), now.position)
        player.prepare()
    }
}

class Now(val song: String, val artist: String?, val playing: Boolean, val position: Long, val length: Long)

object Widgets {
    private const val TAPS = 24 // Android has no sliders in widgets, so the bar is this many buttons side by side
    private const val SIZE = 320
    private val scope = MainScope()
    private var drawing: Job? = null
    private var cover: Pair<Any, Bitmap>? = null

    private fun now(context: Context): Now? {
        val player = PlaybackService.running?.player
        val item = player?.currentMediaItem ?: return LastPlayed.read(context)
        return Now(item.mediaId, player.mediaMetadata.artist?.toString(), player.isPlaying, player.currentPosition, player.duration.coerceAtLeast(0))
    }

    /** Several changes often come at once, and only the last one is drawn. */
    fun draw(context: Context): Job {
        drawing?.cancel()
        return scope.launch {
            delay(60)
            val placed = Widget.entries.associateWith { it.placed(context) }.filterValues { it.isNotEmpty() }
            if (placed.isEmpty()) return@launch
            Library.openOnce(context)
            val now = now(context)
            val look = Library.look
            val key = Triple(now?.song, now?.let { Library.coverFile(it.song) }, look)
            val picture = cover?.takeIf { it.first == key }?.second ?: withContext(Dispatchers.IO) {
                picture(context, key.first, key.second, look)
            }.also { cover = key to it }
            for ((widget, ids) in placed) {
                AppWidgetManager.getInstance(context).updateAppWidget(ids, views(context, widget, now, picture, look))
            }
        }.also { drawing = it }
    }

    /** Only moves the bar of the big one, every second while a song plays. */
    fun drawTime(context: Context) {
        val ids = Widget.BIG.placed(context)
        val now = now(context)
        if (ids.isEmpty() || now == null) return
        AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(ids, RemoteViews(context.packageName, Widget.BIG.layout).also { it.showTime(now) })
    }

    private fun RemoteViews.showTime(now: Now?) {
        val length = now?.length ?: 0
        setProgressBar(R.id.progress, 1000, if (length > 0) (now!!.position * 1000 / length).toInt() else 0, false)
        setTextViewText(R.id.now, clock(now?.position ?: 0))
        setTextViewText(R.id.length, clock(length))
    }

    private fun views(context: Context, widget: Widget, now: Now?, picture: Bitmap, look: Look) = RemoteViews(context.packageName, widget.layout).apply {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        // With nothing to play yet, every button opens the app.
        fun press(id: Int, action: String, part: Int = 0) = if (now == null) open else PendingIntent.getBroadcast(
            context, id * 100 + part, Intent(context, WidgetButtons::class.java).setAction(action).putExtra("part", part).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        setOnClickPendingIntent(R.id.open, open)
        setTextViewText(R.id.title, now?.let { Song(it.song, 0).title } ?: "Tidepool")
        setTextViewText(R.id.artist, if (now == null) "Nothing playing" else now.artist ?: "Unknown artist")
        setImageViewBitmap(R.id.cover, if (widget == Widget.SMALL) picture else round(picture))
        setImageViewResource(R.id.toggle_icon, if (now?.playing == true) Icons.drawable.media3_icon_pause else Icons.drawable.media3_icon_play)
        setInt(R.id.toggle_icon, "setColorFilter", look.background.toArgb())
        setInt(R.id.toggle_back, "setColorFilter", look.accent.toArgb())
        setContentDescription(R.id.toggle, if (now?.playing == true) "Pause" else "Play")
        setOnClickPendingIntent(R.id.toggle, press(1, "toggle"))
        if (widget == Widget.SMALL) return@apply
        setOnClickPendingIntent(R.id.previous, press(2, "previous"))
        setOnClickPendingIntent(R.id.next, press(3, "next"))
        if (widget == Widget.BAR) return@apply
        setOnClickPendingIntent(R.id.quieter, press(4, "quieter"))
        setOnClickPendingIntent(R.id.louder, press(5, "louder"))
        showTime(now)
        removeAllViews(R.id.taps)
        repeat(TAPS) { part ->
            addView(R.id.taps, RemoteViews(context.packageName, R.layout.widget_tap).apply { setOnClickPendingIntent(R.id.tap, press(6, "seek", part)) })
        }
    }

    private fun place(part: Int, length: Long) = length * part / TAPS

    /** The song's cover, or its first letter like in the app. */
    private fun picture(context: Context, song: String?, chosen: File?, look: Look): Bitmap {
        val bytes = chosen?.takeIf { it.exists() }?.readBytes() ?: song?.let { path -> readTags(fileFor(musicFolder(context), path)) { it.embeddedPicture } }
        bytes?.let { decodeCover(it, SIZE) }?.let { return ThumbnailUtils.extractThumbnail(it.asAndroidBitmap(), SIZE, SIZE) }
        val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = SIZE * 0.45f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        }
        return createBitmap(SIZE, SIZE).also {
            Canvas(it).run {
                drawColor(look.panel.toArgb())
                drawText((song?.let { path -> Song(path, 0).title } ?: "Tidepool").take(1).uppercase(), SIZE / 2f, SIZE / 2f - (letter.ascent() + letter.descent()) / 2, letter)
            }
        }
    }

    private fun round(square: Bitmap) = createBitmap(SIZE, SIZE).also {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        Canvas(it).drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, paint)
    }

    /** Does what a button says. Starts the player first if Android has closed it. */
    private suspend fun press(context: Context, player: Player, action: String, part: Int) {
        if (player.mediaItemCount == 0) LastPlayed.restore(context, player)
        val start = when (action) {
            "toggle" -> !player.isPlaying
            "previous" -> { player.seekToPrevious(); true }
            "next" -> { player.seekToNext(); true }
            else -> {
                val length = player.duration.takeIf { it > 0 } ?: LastPlayed.read(context)?.length ?: 0
                player.seekTo(place(part, length))
                false
            }
        }
        if (!start) {
            if (action == "toggle") player.pause()
            return
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(0)
        player.prepare()
        player.play()
        // Letting go before the music runs would close the player again.
        withTimeoutOrNull(5_000) { while (!player.isPlaying) delay(50) }
        delay(500)
    }

    fun pressed(context: Context, action: String, part: Int, done: () -> Unit) {
        Library.openOnce(context)
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        future.addListener({
            scope.launch {
                try {
                    press(context, future.get(), action, part)
                } finally {
                    MediaController.releaseFuture(future)
                    done()
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }
}

/** Receives taps on the widgets. */
class WidgetButtons : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == "quieter" || action == "louder") {
            context.getSystemService(AudioManager::class.java).adjustStreamVolume(
                AudioManager.STREAM_MUSIC, if (action == "louder") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI,
            )
            return
        }
        val pending = goAsync()
        Widgets.pressed(context.applicationContext, action, intent.getIntExtra("part", 0)) { pending.finish() }
    }
}
