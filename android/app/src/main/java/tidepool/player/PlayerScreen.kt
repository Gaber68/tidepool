package tidepool.player

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import androidx.media3.session.R as Icons

/** Rings spreading from [center] (as fractions of the space). They stand still when paused, when animations are off and with ripples turned off. */
@Composable
fun Ripples(moving: Boolean, center: Offset, strength: Float, modifier: Modifier) {
    var phase by remember { mutableFloatStateOf(0.3f) }
    val color = Library.look.ripple
    val allowed = Effect.RIPPLES in Library.effects
    LaunchedEffect(moving, allowed) {
        if (!moving || !allowed || !ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            // Slow rings look the same at 30 frames a second, for half the work. A long gap is a pause, not a jump.
            if (now - last < 30_000_000) return@withFrameNanos
            phase = (phase + (now - last).coerceAtMost(100_000_000) / 9e9f) % 1f
            last = now
        }
    }
    Canvas(modifier) {
        val from = Offset(size.width * center.x, size.height * center.y)
        val reach = size.maxDimension * 0.75f
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.22f * strength), color.copy(alpha = 0f)), from, reach), reach, from)
        repeat(5) { ring ->
            val grown = (phase + ring / 5f) % 1f
            drawCircle(
                color.copy(alpha = (1 - grown) * 0.26f * strength), reach * grown, from,
                style = Stroke((2 + 16 * grown).dp.toPx()),
            )
        }
    }
}

/** A tap that squeezes the thing being pressed. */
@Composable
fun Modifier.squeezeClick(onClick: () -> Unit): Modifier {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, spring(dampingRatio = 0.45f, stiffness = 500f))
    return graphicsLayer { scaleX = scale; scaleY = scale }.clickable(touches, null, onClick = onClick)
}

@Composable
fun Control(icon: Int, label: String, size: Dp = 28.dp, solid: Boolean = false, onClick: () -> Unit) = Box(
    Modifier.squeezeClick(onClick).size(size + 22.dp).clip(CircleShape)
        .then(if (solid) Modifier.background(MaterialTheme.colorScheme.primary) else Modifier),
    Alignment.Center,
) {
    Icon(
        painterResource(icon), label, Modifier.size(size),
        tint = if (solid) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun PlayPause(player: Player, isPlaying: Boolean, size: Dp) = AnimatedContent(isPlaying, label = "play or pause") { playing ->
    if (playing) Control(Icons.drawable.media3_icon_pause, "Pause", size, solid = true) { player.pause() }
    else Control(Icons.drawable.media3_icon_play, "Play", size, solid = true) {
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(0)
        player.prepare()
        player.play()
    }
}

/** The cover chosen for the current song, or else the one inside the file. */
@Composable
private fun rememberArt(player: Player, info: MediaMetadata, size: Int): ImageBitmap? {
    val chosen = player.currentMediaItem?.let { Library.coverFile(it.mediaId) }
    return remember(info, chosen) { (chosen?.takeIf { it.exists() }?.readBytes() ?: info.artworkData)?.let { decodeCover(it, size) } }
}

/** [changes] goes up whenever the player reports something new, which redraws these. */
@Composable
fun MiniPlayer(player: Player, changes: Int, behind: HazeState, modifier: Modifier, open: () -> Unit) {
    val info = remember(changes) { player.mediaMetadata }
    val title = info.title?.toString().orEmpty()
    val art = rememberArt(player, info, 160)
    Row(
        modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(Corner)).glass(behind).clip(RoundedCornerShape(Corner))
            .clickable(onClickLabel = "Open player", onClick = open).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(art, title, CircleShape, 20.sp, Modifier.size(50.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            info.artist?.let { Text("$it", maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Control(Icons.drawable.media3_icon_previous, "Previous", 26.dp) { player.seekToPrevious() }
        PlayPause(player, player.isPlaying, 24.dp)
        Control(Icons.drawable.media3_icon_next, "Next", 26.dp) { player.seekToNext() }
    }
}

@Composable
fun FullPlayer(player: Player, changes: Int, close: () -> Unit) {
    BackHandler(onBack = close)
    val info = remember(changes) { player.mediaMetadata }
    val title = info.title?.toString().orEmpty()
    val length = remember(changes) { player.duration.coerceAtLeast(0) }
    val art = rememberArt(player, info, 900)
    val playing = remember(changes) { player.isPlaying }
    val coverScale by animateFloatAsState(if (playing) 1f else 0.86f, spring(dampingRatio = 0.55f, stiffness = 180f))

    val water = rememberHazeState()

    // The empty pointerInput stops taps from reaching the list underneath.
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pointerInput(Unit) {}) {
        Ripples(playing, Offset(0.5f, 0.375f), 1.3f, Modifier.fillMaxSize().hazeSource(water))
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.align(Alignment.Start).padding(top = 8.dp).rotate(90f)) {
                Control(Icons.drawable.media3_icon_play, "Close player", 22.dp, onClick = close)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                AnimatedContent(
                    player.currentMediaItem?.mediaId to art, label = "cover",
                    transitionSpec = { (fadeIn(tween(350)) togetherWith fadeOut(tween(350))) },
                ) { (_, image) ->
                    Cover(
                        image, title, CircleShape, 96.sp,
                        Modifier.fillMaxWidth(0.82f).aspectRatio(1f, matchHeightConstraintsFirst = false)
                            .graphicsLayer { scaleX = coverScale; scaleY = coverScale },
                    )
                }
            }
            Column(Modifier.padding(bottom = 16.dp).glass(water).padding(20.dp, 24.dp, 20.dp, 16.dp)) {
                AnimatedContent(
                    title to info.artist?.toString().orEmpty(), label = "title",
                    transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) },
                ) { (name, artist) ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
                        Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SeekBar(player, changes, length)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    val shuffle = player.shuffleModeEnabled
                    Control(
                        if (shuffle) Icons.drawable.media3_icon_shuffle_on else Icons.drawable.media3_icon_shuffle_off,
                        if (shuffle) "Shuffle is on" else "Shuffle is off",
                    ) { player.shuffleModeEnabled = !shuffle }
                    Control(Icons.drawable.media3_icon_previous, "Previous", 34.dp) { player.seekToPrevious() }
                    PlayPause(player, player.isPlaying, 44.dp)
                    Control(Icons.drawable.media3_icon_next, "Next", 34.dp) { player.seekToNext() }
                    when (player.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Control(Icons.drawable.media3_icon_repeat_off, "Repeat is off") { player.repeatMode = Player.REPEAT_MODE_ALL }
                        Player.REPEAT_MODE_ALL -> Control(Icons.drawable.media3_icon_repeat_all, "Repeating all") { player.repeatMode = Player.REPEAT_MODE_ONE }
                        else -> Control(Icons.drawable.media3_icon_repeat_one, "Repeating this song") { player.repeatMode = Player.REPEAT_MODE_OFF }
                    }
                }
            }
        }
    }
}

@Composable
private fun SeekBar(player: Player, changes: Int, length: Long) {
    var position by remember { mutableLongStateOf(player.currentPosition) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player, changes) {
        do {
            position = player.currentPosition
            delay(500)
        } while (player.isPlaying)
    }
    Slider(
        value = dragging ?: position.coerceIn(0, length).toFloat(),
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { player.seekTo(it.toLong()); position = it.toLong() }
            dragging = null
        },
        valueRange = 0f..length.coerceAtLeast(1).toFloat(),
        colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.outline),
        modifier = Modifier.padding(top = 20.dp).semantics { contentDescription = "Position in song" },
    )
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween) {
        Text(clock(dragging?.toLong() ?: position), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(clock(length), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val STILL = mutableFloatStateOf(0.3f)

/** Three bouncing bars next to the song that is playing. */
@Composable
fun PlayingBars(moving: Boolean) {
    val heights = if (moving) {
        val bounce = rememberInfiniteTransition()
        listOf(420, 610, 500).map { time -> bounce.animateFloat(0.25f, 1f, infiniteRepeatable(tween(time), RepeatMode.Reverse)) }
    } else {
        List(3) { STILL }
    }
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(18.dp)) {
        heights.forEachIndexed { i, height ->
            val x = size.width * (i + 0.5f) / 3
            val tall = size.height * height.value
            drawLine(color, Offset(x, size.height), Offset(x, size.height - tall), 3.dp.toPx())
        }
    }
}

fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
