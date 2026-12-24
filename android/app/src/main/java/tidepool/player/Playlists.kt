package tidepool.player

import java.text.Collator
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** [songs] holds song paths, oldest addition first. Songs removed from the phone stay listed, so they return if downloaded again.
 * Deleted playlists are kept without songs, so the PC hears about it. [updated] decides whether the phone or the PC changed it last. */
data class Playlist(val id: String, val name: String, val songs: List<String>, val updated: Long, val deleted: Boolean = false)

fun encodePlaylists(playlists: List<Playlist>): String = JSONArray(
    playlists.map { JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songs)).put("updated", it.updated).put("deleted", it.deleted) },
).toString()

fun decodePlaylists(text: String): List<Playlist> {
    val all = JSONArray(text)
    return List(all.length()) { i ->
        val item = all.getJSONObject(i)
        val songs = item.getJSONArray("songs")
        // Before version 1.3 ids were numbers, and there was no "updated" or "deleted".
        Playlist(
            item.get("id").toString(), item.getString("name"), List(songs.length()) { songs.getString(it) },
            item.optLong("updated"), item.optBoolean("deleted"),
        )
    }
}

/** The PC's [answer] already includes everything that was [sent]. Only what changed here since then stays as it is [now]. */
fun afterSync(now: List<Playlist>, sent: List<Playlist>, answer: List<Playlist>): List<Playlist> {
    val changed = (now - sent.toSet()).associateBy { it.id }
    val known = now.map { it.id }.toSet()
    return answer.filter { it.id in known }.map { changed[it.id] ?: it } + changed.values.filter { mine -> answer.none { it.id == mine.id } }
}

/** Playlists made on the PC that this phone doesn't have. They are only added if you want them. */
fun offersIn(answer: List<Playlist>, now: List<Playlist>): List<Playlist> {
    val known = now.map { it.id }.toSet()
    return answer.filter { !it.deleted && it.id !in known }
}

/** Why [name] can't be used, or null if it can. [except] is the playlist being renamed. */
fun nameProblem(name: String, playlists: List<Playlist>, except: String? = null): String? = when {
    name.isBlank() -> "Type a name"
    playlists.any { it.id != except && it.name.equals(name.trim(), ignoreCase = true) } -> "You already have a playlist with that name"
    else -> null
}

enum class Order(val label: String) { NAME("Song name"), ARTIST("Artist"), ADDED("Date added"), RANDOM("Random") }

/** What the phone knows about a song file. [added] is when it was downloaded. */
data class Details(val artist: String, val added: Long)

fun List<Song>.inOrder(order: Order, details: Map<String, Details>, seed: Long): List<Song> {
    val alphabet = Collator.getInstance() // knows where č, š and ž belong
    // Each name is prepared once, which is much faster than comparing the text again and again in a long list.
    val titles = associateWith { alphabet.getCollationKey(it.title) }
    val byName = compareBy<Song> { titles.getValue(it) }.thenBy { it.path }
    fun artist(song: Song) = details[song.path]?.artist.orEmpty()
    return when (order) {
        Order.NAME -> sortedWith(byName)
        Order.ARTIST -> {
            val artists = associateWith { alphabet.getCollationKey(artist(it)) }
            sortedWith(compareBy<Song> { artist(it).isEmpty() }.thenBy { artists.getValue(it) }.then(byName))
        }
        Order.ADDED -> sortedWith(compareByDescending<Song> { details[it.path]?.added ?: 0 }.then(byName))
        Order.RANDOM -> sortedBy { it.path }.shuffled(Random(seed))
    }
}
