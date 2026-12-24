package tidepool.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistsTest {
    private val songs = listOf("x/b.mp3", "a.mp3", "x/C.mp3", "d.mp3").map { Song(it, 1) }
    private val details = mapOf(
        "x/b.mp3" to Details("Zed", 1), "a.mp3" to Details("", 4), "x/C.mp3" to Details("ana", 3), "d.mp3" to Details("Zed", 2),
    )
    private fun titles(order: Order, seed: Long = 0) = songs.inOrder(order, details, seed).joinToString("") { it.title }

    @Test fun ordersSongs() {
        assertEquals("abCd", titles(Order.NAME))
        assertEquals("unknown artists go last", "Cbda", titles(Order.ARTIST))
        assertEquals("newest first", "aCdb", titles(Order.ADDED))
        assertEquals("the same shuffle stays put", titles(Order.RANDOM, 7), titles(Order.RANDOM, 7))
        assertEquals(1, setOf(titles(Order.RANDOM, 7).toList().sorted(), "abCd".toList().sorted()).size)
        assertNotEquals("a new shuffle differs", 1, (1L..20L).map { titles(Order.RANDOM, it) }.toSet().size)
    }

    @Test fun savesPlaylists() {
        val lists = listOf(Playlist("a", "Vožnja \"1\"", listOf("x/b.mp3", "č.mp3"), 5), Playlist("b", "Gone", emptyList(), 6, deleted = true))
        assertEquals(lists, decodePlaylists(encodePlaylists(lists)))
        val old = """[{"id":1,"name":"Gym","songs":["a.mp3"]}]"""
        assertEquals("playlists from older versions stay", listOf(Playlist("1", "Gym", listOf("a.mp3"), 0)), decodePlaylists(old))
    }

    @Test fun keepsChangesMadeDuringASync() {
        val (a, b, c) = listOf("a", "b", "c").map { Playlist(it, it, emptyList(), 1) }
        val fromPc = listOf(a.copy(name = "PC", updated = 9), b, Playlist("d", "d", emptyList(), 9))
        val renamed = b.copy(name = "mine", updated = 5)
        val now = listOf(a, renamed, c)
        assertEquals(listOf(fromPc[0], renamed, c), afterSync(now, sent = listOf(a, b), answer = fromPc))
        val gone = Playlist("e", "e", emptyList(), 9, deleted = true)
        assertEquals("new ones are only offered", listOf(fromPc[2]), offersIn(fromPc + gone, now))
    }

    @Test fun refusesBadNames() {
        val lists = listOf(Playlist("1", "Gym", emptyList(), 0))
        assertNotNull(nameProblem("  ", lists))
        assertNotNull(nameProblem("gym ", lists))
        assertNull("a playlist can keep its own name", nameProblem("GYM", lists, except = "1"))
        assertNull(nameProblem("Run", lists))
    }
}
