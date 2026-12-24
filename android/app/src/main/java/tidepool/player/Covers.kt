package tidepool.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun decodeCover(bytes: ByteArray, size: Int, small: Boolean = false): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    options.inSampleSize = (minOf(options.outWidth, options.outHeight) / size).coerceAtLeast(1)
    options.inJustDecodeBounds = false
    if (small) options.inPreferredConfig = Bitmap.Config.RGB_565 // half the memory, and no visible difference this small
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

/** Turns a picked picture into a small square JPEG, or null if it can't be opened. */
fun readPicture(context: Context, picture: Uri): ByteArray? {
    val full = try {
        if (Build.VERSION.SDK_INT >= 28) {
            // Unlike BitmapFactory, this turns photos the right way up.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, picture)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize((minOf(info.size.width, info.size.height) / 800).coerceAtLeast(1))
            }
        } else {
            context.contentResolver.openInputStream(picture).use(BitmapFactory::decodeStream)
        }
    } catch (_: IOException) {
        null
    } ?: return null
    val size = minOf(full.width, full.height, 800)
    val square = ThumbnailUtils.extractThumbnail(full, size, size)
    return ByteArrayOutputStream().also { square.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
}

private class Thumb(val image: ImageBitmap?)
private val thumbs = object : LruCache<Pair<Song, File?>, Thumb>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
    override fun sizeOf(key: Pair<Song, File?>, value: Thumb) = 100 + (value.image?.asAndroidBitmap()?.byteCount ?: 0)
}

// Two at a time, so covers never crowd out scrolling. Ones that scroll away before their turn are skipped.
private val thumbLoading = Dispatchers.IO.limitedParallelism(2)

/** Reads something from a song's tags, or null if the file is damaged or has none. */
fun <T> readTags(file: File, read: (MediaMetadataRetriever) -> T?): T? {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(file.path)
        read(reader)
    } catch (_: RuntimeException) {
        null
    } finally {
        reader.release()
    }
}

private fun loadThumb(file: File, chosen: File?) = Thumb((chosen?.takeIf { it.exists() }?.readBytes() ?: readTags(file) { it.embeddedPicture })?.let { decodeCover(it, 130, small = true) })

@Composable
fun SongCover(song: Song, shape: Shape, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val chosen = Library.coverFile(song.path)
    val key = song to chosen
    val thumb by produceState(thumbs[key], key) {
        value = thumbs[key] ?: withContext(thumbLoading) { loadThumb(fileFor(musicFolder(context), song.path), chosen) }
            .also { thumbs.put(key, it) }
    }
    Cover(thumb?.image, song.title, shape, 20.sp, modifier)
}

@Composable
fun Cover(image: ImageBitmap?, title: String, shape: Shape, letterSize: TextUnit, modifier: Modifier) =
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
        if (image != null) Image(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Text(title.take(1).uppercase(), fontSize = letterSize, style = MaterialTheme.typography.headlineMedium)
    }
