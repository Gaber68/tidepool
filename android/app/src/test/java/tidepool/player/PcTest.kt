package tidepool.player

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the real pc/server.js (needs Node) and downloads from it. */
class PcTest {
    @Test fun downloadsFromTheRealServer() {
        val base = createTempDirectory("tidepool").toFile()
        val music = File(base, "music").apply { mkdirs() }
        val phone = File(base, "phone").apply { mkdirs() }
        File(music, "Road trip").mkdirs()
        File(music, "Road trip/Čaj & sun+1.mp3").writeText("song-bytes")
        val script = "const s=require(process.argv[1]+'/store.js').openStore(process.argv[3]);require(process.argv[1]+'/server.js').createServer(process.argv[2],'GOODCODE',s)" +
            ".listen(0,'127.0.0.1',function(){console.log(this.address().port)})"
        val server = ProcessBuilder("node", "-e", script, File("../../pc").canonicalPath, music.path, File(base, "data").path)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val address = "127.0.0.1:" + server.inputStream.bufferedReader().readLine()
            val pc = Pc(address, "GOODCODE")
            val songs = pc.songs()
            assertEquals(listOf(Song("Road trip/Čaj & sun+1.mp3", 10)), songs)
            assertEquals("Road trip", songs[0].folder)
            assertEquals("Čaj & sun+1", songs[0].title)

            pc.download(songs[0], phone)
            assertEquals("song-bytes", File(phone, songs[0].path).readText())
            assertThrows(IOException::class.java) { Pc(address, "BADCODE").songs() }
            assertThrows(IOException::class.java) { pc.download(songs[0].copy(size = 99), phone) }
            assertEquals("a failed download keeps the good copy and leaves no .part", songs, songsIn(phone))
            assertEquals(1, File(phone, "Road trip").list()!!.size)

            val list = Playlist("a", "Vožnja", listOf(songs[0].path), 1000)
            val shared = pc.sync(listOf(list), Theme("kelp", 1000))
            assertEquals(listOf(list) to Theme("kelp", 1000), shared.playlists to shared.theme)
            assertEquals("an empty phone gets everything", listOf(list), pc.sync(emptyList(), Theme("ink", 0)).playlists)

            val jpeg = byteArrayOf(-1, -40, -1, 7)
            assertEquals(2000, pc.sendCover(songs[0].path, jpeg, 2000))
            assertEquals(jpeg.toList(), pc.cover(songs[0].path).toList())
            assertThrows(IOException::class.java) { pc.sendCover(songs[0].path, jpeg, 1999) }
            pc.sendCover(songs[0].path, ByteArray(0), 3000)
            assertEquals(mapOf(songs[0].path to -3000L), pc.sync(emptyList(), Theme("ink", 0)).covers)
        } finally {
            server.destroy()
            base.deleteRecursively()
        }
    }

    @Test fun refusesPathsOutsideTheMusicFolder() {
        assertThrows(IOException::class.java) { fileFor(File("music"), "../../evil.mp3") }
        assertTrue(fileFor(File("music"), "a/b.mp3").path.endsWith("b.mp3"))
    }
}
