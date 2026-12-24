package tidepool.player

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** [path] is relative to the music folder, with forward slashes. The folder a song is in acts as its playlist. */
data class Song(val path: String, val size: Long) {
    val title get() = path.substringAfterLast('/').substringBeforeLast('.')
    val folder get() = path.substringBeforeLast('/', "")
}

fun fileFor(root: File, path: String): File {
    val file = File(root, path).canonicalFile
    if (!file.path.startsWith(root.canonicalPath + File.separator)) throw IOException("Unsafe file name: $path")
    return file
}

fun songsIn(root: File) = root.walkTopDown()
    .filter { it.isFile && it.extension != "part" }
    .map { Song(it.relativeTo(root).invariantSeparatorsPath, it.length()) }
    .sortedBy { it.path.lowercase() }.toList()

/** The chosen theme's id, and when it was chosen. */
data class Theme(val id: String, val updated: Long)

/** What the phone and the PC share. [covers] says when each song's cover was changed, below zero if back to its own. */
class Shared(val playlists: List<Playlist>, val theme: Theme, val covers: Map<String, Long>)

/** Talks to pc/server.js. */
class Pc(address: String, private val code: String) {
    private val host = if (':' in address) address else "$address:8787"

    private fun <T> call(path: String, body: ByteArray? = null, read: (HttpURLConnection) -> T): T {
        val connection = URL("http://$host$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("X-Code", code)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            when (val status = connection.responseCode) {
                200 -> return read(connection)
                401 -> throw IOException("Wrong pairing code")
                404 -> throw IOException("That song is no longer on the PC. Refresh the list.")
                else -> throw IOException("The PC answered with error $status")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun songs(): List<Song> = call("/songs") { connection ->
        connection.inputStream.bufferedReader().readLines().filter { '\t' in it }
            .map { Song(it.substringAfter('\t'), it.substringBefore('\t').toLong()) }
            .sortedBy { it.path.lowercase() }
    }

    /** Sends the phone's playlists and theme, and gets back what both sides now agree on. */
    fun sync(playlists: List<Playlist>, theme: Theme): Shared {
        val sent = JSONObject().put("playlists", JSONArray(encodePlaylists(playlists)))
            .put("theme", JSONObject().put("id", theme.id).put("updated", theme.updated))
        val answer = call("/sync", sent.toString().toByteArray()) { JSONObject(it.inputStream.bufferedReader().readText()) }
        val covers = answer.getJSONArray("covers")
        return Shared(
            decodePlaylists(answer.getJSONArray("playlists").toString()),
            answer.getJSONObject("theme").let { Theme(it.getString("id"), it.getLong("updated")) },
            List(covers.length()) { covers.getJSONObject(it) }.associate {
                it.getString("path") to it.getLong("updated") * if (it.getBoolean("gone")) -1 else 1
            },
        )
    }

    fun cover(path: String): ByteArray = call("/cover?path=" + encode(path)) { it.inputStream.readBytes() }

    /** An empty [picture] means the song's own cover. Returns when the PC says it was changed. */
    fun sendCover(path: String, picture: ByteArray, updated: Long): Long =
        call("/cover?path=${encode(path)}&updated=$updated", picture) { it.inputStream.bufferedReader().readText().toLong() }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    fun download(song: Song, root: File) {
        val target = fileFor(root, song.path)
        val part = File("${target.path}.part")
        target.parentFile!!.mkdirs()
        try {
            call("/file?path=" + encode(song.path)) { connection ->
                connection.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
            }
            if (part.length() != song.size) throw IOException("${song.title} changed on the PC. Refresh the list.")
            if (!part.renameTo(target)) throw IOException("Could not save ${song.title}")
        } finally {
            part.delete()
        }
    }
}
