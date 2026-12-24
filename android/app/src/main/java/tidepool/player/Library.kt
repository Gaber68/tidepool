package tidepool.player

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException

enum class Effect(val label: String, val about: String) {
    GLASS("Liquid glass", "Bends what is behind the panels"),
    RIPPLES("Moving ripples", "The rings spread while music plays"),
    MOTION("Animations", "Sliding, bouncing and fading"),
}

/** What the pop-up says after tapping Connect. [missing] are the PC's songs that aren't on the phone. */
class Report(val title: String, val text: String, val missing: List<Song> = emptyList())

fun musicFolder(context: Context) = File(context.filesDir, "music").apply { mkdirs() }

/** Songs on the phone and on the PC. Lives as long as the app, so rotating the screen doesn't stop a download. */
object Library {
    private val scope = MainScope()
    private var downloads: Job? = null
    private lateinit var root: File
    private lateinit var playlistFile: AtomicFile
    private lateinit var artists: SharedPreferences // reading tags is slow, so each artist is remembered
    private lateinit var settings: SharedPreferences
    private lateinit var coverTimes: SharedPreferences
    private lateinit var coverFolder: File
    private lateinit var pcSettings: SharedPreferences
    private val scanning = Mutex()
    private val syncing = Mutex()
    private var saved = emptyList<Playlist>() // with the deleted ones

    var onPhone by mutableStateOf(emptyList<Song>())
        private set
    var details by mutableStateOf(emptyMap<String, Details>())
        private set
    var playlists by mutableStateOf(emptyList<Playlist>())
        private set
    var order by mutableStateOf(Order.NAME)
        private set
    var seed by mutableStateOf(0L)
        private set
    /** The effects that are switched on. */
    var effects by mutableStateOf(emptySet<Effect>())
        private set
    private var theme by mutableStateOf(Theme("ink", 0))
    val look get() = themes.find { it.id == theme.id } ?: themes.first()
    /** When each song's cover was changed, below zero if it went back to its own. */
    var covers by mutableStateOf(emptyMap<String, Long>())
        private set
    var onPc by mutableStateOf(emptyList<Song>())
        private set
    var connecting by mutableStateOf(false)
        private set
    /** Whether the PC answered the last time the app asked, which it does every few seconds. */
    var linked by mutableStateOf(false)
        private set
    var report by mutableStateOf<Report?>(null)
    var message by mutableStateOf<String?>(null)
    var offers by mutableStateOf(emptyList<Playlist>())
        private set
    private var asked by mutableStateOf(emptySet<String>())
    /** The playlist to ask about now. Empty ones wait until they have a song. */
    val offer get() = offers.find { it.id !in asked && it.songs.isNotEmpty() }
    val queue = mutableStateListOf<Song>()

    /** For the widgets and the player, which can run without the app being open. */
    fun openOnce(context: Context) { if (!::root.isInitialized) open(context) }

    fun open(context: Context) {
        root = musicFolder(context)
        artists = context.getSharedPreferences("artists", 0)
        settings = context.getSharedPreferences("settings", 0)
        order = Order.entries.find { it.name == settings.getString("order", null) } ?: Order.NAME
        seed = settings.getLong("seed", 0)
        val simple = settings.getBoolean("simple", isSlowPhone(context)) // the one switch of version 1.2
        effects = Effect.entries.filter { settings.getBoolean(it.name, it == Effect.MOTION || !simple) }.toSet()
        theme = Theme(settings.getString("theme", "ink")!!, settings.getLong("themeUpdated", 0))
        asked = settings.getStringSet("asked", null).orEmpty().toSet()
        coverTimes = context.getSharedPreferences("covers", 0)
        coverFolder = File(context.filesDir, "covers").apply { mkdirs() }
        covers = coverTimes.all.mapValues { it.value as Long }
        pcSettings = context.getSharedPreferences("pc", 0)
        playlistFile = AtomicFile(File(context.filesDir, "playlists.json"))
        loadPlaylists()
        scope.launch { rescan() }
    }

    private suspend fun rescan() = scanning.withLock {
        val songs = withContext(Dispatchers.IO) { songsIn(root) }
        val found = withContext(Dispatchers.IO) {
            songs.associate { it.path to Details(artistOf(it), File(root, it.path).lastModified()) }
        }
        onPhone = songs
        details = found
    }

    private fun artistOf(song: Song): String {
        val key = "${song.size}/${song.path}"
        return artists.getString(key, null)
            ?: readTags(File(root, song.path)) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) }.orEmpty()
                .also { artist -> artists.edit { putString(key, artist) } }
    }

    /** Choosing Random again shuffles again. */
    fun choose(newOrder: Order) {
        order = newOrder
        if (newOrder == Order.RANDOM) seed = System.nanoTime()
        settings.edit { putString("order", order.name); putLong("seed", seed) }
    }

    fun use(effect: Effect, on: Boolean) {
        effects = if (on) effects + effect else effects - effect
        settings.edit { putBoolean(effect.name, on) }
    }

    fun useTheme(look: Look) = saveTheme(Theme(look.id, later(theme.updated)))

    private fun saveTheme(new: Theme) {
        theme = new
        settings.edit { putString("theme", new.id); putLong("themeUpdated", new.updated) }
    }

    /** Now, but always after [previous], even if a clock is wrong. */
    private fun later(previous: Long) = maxOf(System.currentTimeMillis(), previous + 1)

    /** The picture chosen for a song, if there is one. A new picture gets a new file name, so nothing shows an old one. */
    fun coverFile(path: String): File? = covers[path]?.takeIf { it > 0 }?.let { coverFile(path, it) }

    private fun coverFile(path: String, time: Long): File {
        val name = MessageDigest.getInstance("SHA-256").digest(path.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(coverFolder, "$name-$time.jpg")
    }

    fun chooseCover(context: Context, song: Song, picture: Uri) {
        scope.launch {
            attempt {
                val jpeg = withContext(Dispatchers.IO) { readPicture(context, picture) } ?: throw IOException("That picture could not be opened.")
                setCover(song.path, jpeg, later(abs(covers[song.path] ?: 0)))
            }
        }
    }

    fun useOwnCover(song: Song) {
        scope.launch { attempt { setCover(song.path, null, later(abs(covers[song.path] ?: 0))) } }
    }

    private suspend fun setCover(path: String, picture: ByteArray?, time: Long) {
        val old = coverFile(path)
        if (picture != null) withContext(Dispatchers.IO) { coverFile(path, time).writeBytes(picture) }
        val signed = if (picture == null) -time else time
        covers = covers + (path to signed)
        coverTimes.edit { putLong(path, signed) }
        if (old != coverFile(path)) old?.delete()
    }

    fun savedPc(): Pc? {
        val address = pcSettings.getString("address", "")!!.trim()
        val code = pcSettings.getString("code", "")!!.trim().uppercase()
        return if (address.isEmpty() || code.isEmpty()) null else Pc(address, code)
    }

    /** Shares playlists, covers and the theme with the PC. Runs quietly by itself, so no message when the PC is off. */
    suspend fun sync(): Boolean = syncing.withLock {
        val pc = savedPc() ?: return false
        linked = try {
            val sent = saved
            val sentTheme = theme
            val answer = withContext(Dispatchers.IO) { pc.sync(sent, sentTheme) }
            val merged = afterSync(saved, sent, answer.playlists)
            val changed = merged != saved
            if (changed) save(merged)
            if (theme == sentTheme && answer.theme != theme) saveTheme(answer.theme)
            syncCovers(pc, answer.covers)
            val offered = offersIn(answer.playlists, saved)
            if (changed || offered != offers || onPc.isEmpty()) onPc = withContext(Dispatchers.IO) { pc.songs() }
            offers = offered
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        linked
    }

    /** Adds a playlist from the PC and downloads its songs, or remembers not to ask about it again. */
    fun answer(offer: Playlist, add: Boolean) {
        asked = asked + offer.id
        settings.edit { putStringSet("asked", asked) }
        if (!add) return
        save(saved + offer)
        offers = offers - offer
        val pc = savedPc() ?: return
        download(pc, missingFrom(offer))
    }

    fun missingFrom(playlist: Playlist): List<Song> {
        val here = onPhone.map { it.path }.toSet()
        return onPc.filter { it.path in playlist.songs && it.path !in here && it !in queue }
    }

    private suspend fun syncCovers(pc: Pc, theirs: Map<String, Long>) {
        for (path in onPhone.map { it.path }) {
            val mine = covers[path] ?: 0
            val other = theirs[path] ?: 0
            if (abs(other) > abs(mine)) {
                val picture = if (other > 0) withContext(Dispatchers.IO) { pc.cover(path) } else null
                if ((covers[path] ?: 0) == mine) setCover(path, picture, abs(other))
            } else if (abs(mine) > abs(other)) {
                val picture = withContext(Dispatchers.IO) { coverFile(path)?.readBytes() }
                val time = withContext(Dispatchers.IO) { pc.sendCover(path, picture ?: ByteArray(0), abs(mine)) }
                // The PC moves times from the future back to now. Follow it, or this would be sent again and again.
                if (time != abs(mine) && covers[path] == mine) setCover(path, picture, time)
            }
        }
    }

    private fun isSlowPhone(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem
        // Before Android 13 the glass can't be drawn properly anyway. Phones sold with 4 GB report a bit less.
        return Build.VERSION.SDK_INT < 33 || manager.isLowRamDevice || memory < 4_200_000_000
    }

    private fun loadPlaylists() {
        if (!playlistFile.baseFile.exists()) return
        try {
            saved = decodePlaylists(playlistFile.readFully().decodeToString())
            playlists = saved.filter { !it.deleted }
        } catch (_: JSONException) {
            playlistFile.baseFile.copyTo(File("${playlistFile.baseFile.path}.damaged"), overwrite = true)
            message = "Your playlists could not be read. A copy of the damaged file was kept."
        }
    }

    private fun save(changed: List<Playlist>) {
        try {
            val out = playlistFile.startWrite()
            try {
                out.write(encodePlaylists(changed).toByteArray())
                playlistFile.finishWrite(out)
            } catch (e: IOException) {
                playlistFile.failWrite(out)
                throw e
            }
            saved = changed
            playlists = changed.filter { !it.deleted }
        } catch (_: IOException) {
            message = "Could not save the playlist. Is the phone's storage full?"
        }
    }

    fun createPlaylist(name: String, songs: List<Song> = emptyList()) =
        save(saved + Playlist(UUID.randomUUID().toString(), name.trim(), songs.map { it.path }, later(0)))

    private fun change(id: String, edit: (Playlist) -> Playlist) =
        save(saved.map { if (it.id == id) edit(it).copy(updated = later(it.updated)) else it })

    fun renamePlaylist(id: String, name: String) = change(id) { it.copy(name = name.trim()) }

    fun deletePlaylist(id: String) = change(id) { it.copy(songs = emptyList(), deleted = true) }

    fun putInPlaylist(id: String, song: Song, included: Boolean) =
        change(id) { it.copy(songs = if (included) it.songs - song.path + song.path else it.songs - song.path) }

    fun connect(pc: Pc) {
        if (connecting) return
        connecting = true
        scope.launch {
            val shown = launch { delay(700) } // long enough to see that something is happening
            report = try {
                onPc = withContext(Dispatchers.IO) { pc.songs() }
                sync()
                val missing = onPc - onPhone.toSet()
                Report(
                    "Connected to your PC",
                    when {
                        onPc.isEmpty() -> "There are no songs on your PC yet. Drag music into the Tidepool window on your PC, then tap Refresh here."
                        missing.isEmpty() -> "Nothing new. All ${count(onPc.size)} from your PC are already on this phone."
                        else -> "${count(missing.size)} from your PC ${if (missing.size == 1) "is" else "are"} not on this phone yet."
                    },
                    missing,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                linked = false
                Report("Could not connect", explain(e))
            } finally {
                shown.join()
                connecting = false
            }
        }
    }

    // shortcut: Android may stop downloads while the app is in the background; use WorkManager if that gets annoying.
    fun download(pc: Pc, songs: List<Song>) {
        queue += songs.filter { it !in queue && it !in onPhone }
        if (downloads?.isActive == true) return
        downloads = scope.launch {
            while (queue.isNotEmpty()) {
                val song = queue.first()
                if (!attempt { withContext(Dispatchers.IO) { pc.download(song, root) } }) queue.clear()
                queue.remove(song)
                rescan()
            }
        }
    }

    fun remove(song: Song) {
        scope.launch {
            attempt { withContext(Dispatchers.IO) { fileFor(root, song.path).delete() } }
            rescan()
        }
    }

    private suspend fun attempt(work: suspend () -> Unit): Boolean = try {
        work()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        message = explain(e)
        false
    }

    private fun explain(e: Exception) = when (e) {
        is java.net.SocketTimeoutException, is java.net.SocketException, is java.net.UnknownHostException, is java.net.MalformedURLException ->
            "Can't reach the PC. Check the address, the Wi-Fi, and that Tidepool is running on it."
        else -> e.message ?: "Something went wrong"
    }
}
