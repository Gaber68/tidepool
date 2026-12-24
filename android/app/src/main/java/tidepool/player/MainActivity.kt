package tidepool.player

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.R as Icons
import androidx.media3.session.SessionToken
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) // light icons on the dark background
        enableEdgeToEdge(bars, bars)
        Library.open(applicationContext)
        // Only while the app is on screen. Tries less often when the PC is off.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) delay(if (Library.sync()) 4_000 else 20_000) }
        }
        window.decorView.compositionContext = window.decorView.createLifecycleAwareWindowRecomposer(motionScale(), lifecycle)
        setContent { TidepoolTheme(Library.look) { App() } }
    }

    /** Lets the Animations switch turn off every animation at once. */
    private fun motionScale() = object : MotionDurationScale {
        val phone = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        override val scaleFactor get() = if (Effect.MOTION in Library.effects) phone else 0f
    }
}

@Composable
private fun rememberPlayer(): Player? {
    // The app context, because the screen's own context is gone after a rotation and releasing then crashes.
    val context = LocalContext.current.applicationContext
    val player by produceState<Player?>(null) {
        val future = MediaController.Builder(
            context, SessionToken(context, ComponentName(context, PlaybackService::class.java)),
        ).buildAsync()
        future.addListener({ if (!future.isCancelled) value = future.get() }, ContextCompat.getMainExecutor(context))
        awaitDispose { MediaController.releaseFuture(future) }
    }
    return player
}

fun mediaItem(path: String) = MediaItem.Builder().setMediaId(path).setMediaMetadata(
    MediaMetadata.Builder().setTitle(Song(path, 0).title).setArtworkUri(Library.coverFile(path)?.let(Uri::fromFile)).build(),
).build()

private fun Player.play(songs: List<Song>, start: Song) {
    setMediaItems(
        songs.map { mediaItem(it.path) },
        songs.indexOf(start), 0,
    )
    prepare()
    play()
}

@Composable
private fun App() {
    val player = rememberPlayer()
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { changes++ }
            override fun onPlayerError(error: PlaybackException) {
                Library.message = "Can't play ${player?.mediaMetadata?.title}"
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    // Shows a new cover on the lock screen too, without stopping the song.
    LaunchedEffect(player, Library.covers) {
        for (i in 0 until (player?.mediaItemCount ?: 0)) {
            val old = player!!.getMediaItemAt(i)
            val new = mediaItem(old.mediaId)
            if (old.mediaMetadata.artworkUri != new.mediaMetadata.artworkUri) player.replaceMediaItem(i, new)
        }
    }
    val app = LocalContext.current.applicationContext
    LaunchedEffect(Library.look, Library.covers) { Widgets.draw(app) }
    val playing = remember(player, changes) { player?.currentMediaItem?.mediaId }

    val moving = remember(player, changes) { player?.isPlaying == true }

    var pcPage by rememberSaveable { mutableStateOf(false) }
    BackHandler(pcPage) { pcPage = false }
    var search by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Library.message) {
        Library.message?.let { snackbar.showSnackbar(it); Library.message = null }
    }

    val pool = rememberHazeState()    // the ripples, which all the glass sees through to
    val scrolling = remember { mutableStateOf(false) }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, LocalScrolling provides scrolling) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            // While the full player is open, screen readers should not read the list behind it.
            Box(Modifier.fillMaxSize().then(if (open || settings) Modifier.clearAndSetSemantics {} else Modifier)) {
                Ripples(moving && !open && !settings && !scrolling.value, Offset(0.85f, 0.05f), 1f, Modifier.fillMaxSize().hazeSource(pool).background(MaterialTheme.colorScheme.background))
                Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                    Row(
                        Modifier.heightIn(min = 72.dp).padding(start = if (pcPage) 8.dp else 20.dp, end = 12.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (pcPage) Box(Modifier.rotate(180f)) { Control(Icons.drawable.media3_icon_play, "Back", 22.dp) { pcPage = false } }
                        Text(if (pcPage) "My PC" else "Tidepool", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                        if (!pcPage) {
                            Control(R.drawable.ic_computer, "My PC", 26.dp) { pcPage = true }
                            Control(R.drawable.ic_settings, "Settings", 26.dp) { settings = true }
                        }
                    }
                    TextField(
                        search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 12.dp).glass(pool),
                        placeholder = { Text("Search songs and folders") }, singleLine = true, colors = clearField(),
                    )
                    AnimatedContent(
                        pcPage, label = "page",
                        transitionSpec = {
                            val side = if (targetState) 1 else -1
                            (slideInHorizontally { side * it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -side * it / 3 } + fadeOut())
                        },
                    ) { pc ->
                        Column(Modifier.fillMaxSize()) {
                            if (!pc) PhoneSongs(search, playing, moving && !open && !settings, orderChosen = { player?.shuffleModeEnabled = false }) { songs, start ->
                                player?.play(songs, start)
                            }
                            else PcSongs(search, pool)
                        }
                    }
                }
            }
            AnimatedVisibility(
                player != null && playing != null && !open && !settings, Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(spring(0.7f, 300f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
            ) {
                player?.let { Box(Modifier.background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to MaterialTheme.colorScheme.background))) {
                        MiniPlayer(it, changes, pool, Modifier.navigationBarsPadding().padding(12.dp, 40.dp, 12.dp, 12.dp)) { open = true }
                    } }
            }
            AnimatedVisibility(
                player != null && playing != null && open,
                enter = slideInVertically(spring(0.85f, 260f)) { it } + fadeIn(), exit = slideOutVertically(tween(300)) { it } + fadeOut(),
            ) {
                player?.let { FullPlayer(it, changes) { open = false } }
            }
            AnimatedVisibility(
                settings, enter = slideInHorizontally(spring(0.9f, 300f)) { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(),
            ) { SettingsScreen { settings = false } }
            val report = Library.report
            val offer = Library.offer
            if (report != null) {
                val close = { Library.report = null }
                if (report.missing.isEmpty()) {
                    AlertDialog(close, { TextButton(close) { Text("OK") } }, title = { Text(report.title) }, text = { Text(report.text) })
                } else {
                    Confirm(report.title, report.text, "Get ${count(report.missing.size)}", close, "Not now") {
                        Library.savedPc()?.let { Library.download(it, report.missing) }
                    }
                }
            } else if (offer != null && !Library.connecting) {
                val missing = Library.missingFrom(offer).size
                AlertDialog(
                    onDismissRequest = { Library.answer(offer, false) },
                    title = { Text("New playlist on your PC") },
                    text = {
                        Text(
                            "Do you want \"${offer.name}\" on this phone too? It has ${count(offer.songs.size)}" +
                                if (missing > 0) ", and ${count(missing)} will be downloaded." else ".",
                        )
                    },
                    confirmButton = { TextButton({ Library.answer(offer, true) }) { Text("Add") } },
                    dismissButton = { TextButton({ Library.answer(offer, false) }) { Text("Not now") } },
                )
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 90.dp))
        }
    }
}

/** Whether a list is being scrolled. The ripples wait for it, so the phone only has to draw the list. */
private val LocalScrolling = staticCompositionLocalOf { mutableStateOf(false) }

@Composable
fun trackedListState(): LazyListState {
    val state = rememberLazyListState()
    val scrolling = LocalScrolling.current
    LaunchedEffect(state.isScrollInProgress) { scrolling.value = state.isScrollInProgress }
    DisposableEffect(Unit) { onDispose { scrolling.value = false } }
    return state
}

@Composable
fun clearField() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
)

@Composable
fun Pill(text: String, label: String = text, solid: Boolean = true, onClick: () -> Unit) = Text(
    text,
    Modifier.squeezeClick(onClick).semantics { contentDescription = label; role = Role.Button }
        .minimumInteractiveComponentSize().background(MaterialTheme.colorScheme.primary.copy(alpha = if (solid) 1f else 0.16f), CircleShape).padding(16.dp, 7.dp),
    color = if (solid) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
)

@Composable
private fun PcSongs(search: String, behind: HazeState) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("pc", 0) }
    var address by rememberSaveable { mutableStateOf(prefs.getString("address", "")!!) }
    var code by rememberSaveable { mutableStateOf(prefs.getString("code", "")!!) }
    val focus = LocalFocusManager.current
    val pc = Pc(address.trim(), code.trim().uppercase())

    Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        TextField(address, { address = it }, Modifier.weight(1.2f).glass(behind), label = { Text("PC address") }, singleLine = true, colors = clearField())
        TextField(code, { code = it }, Modifier.weight(1f).glass(behind), label = { Text("Code") }, singleLine = true, colors = clearField())
    }
    Row(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
      Button(
        {
            prefs.edit { putString("address", address); putString("code", code) }
            focus.clearFocus() // closes the keyboard, which would cover the songs and any message
            Library.connect(pc)
        },
        enabled = !Library.connecting && address.isNotBlank() && code.isNotBlank(),
      ) {
        if (Library.connecting) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(18.dp), strokeWidth = 2.dp)
        Text(if (Library.connecting) "Connecting…" else if (Library.linked) "Refresh" else "Connect")
      }
      if (Library.linked && !Library.connecting) Text("Connected", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    val phone = Library.onPhone.toSet()
    SongList(
        Library.onPc, search,
        if (Library.linked) "Connected, but there are no songs on your PC yet. Drag music into the Tidepool window on your PC, then tap Refresh."
        else "Start Tidepool on your PC, then type the address and code it shows.",
        first = {
            if (Library.offers.isNotEmpty()) item("offers") {
                Text("Playlists on your PC", Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            }
            items(Library.offers, { "offer:${it.id}" }) { list ->
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(count(list.songs.size), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                    Pill("Add", "Add ${list.name}") { Library.answer(list, true) }
                }
            }
        },
        folderAction = { songs ->
            val missing = songs.filter { it !in phone && it !in Library.queue }
            if (missing.isNotEmpty()) Pill("Get all ${missing.size}") { Library.download(pc, missing) }
        },
        songAction = { song ->
            when (song) {
                in phone -> Text("On phone", color = MaterialTheme.colorScheme.onSurfaceVariant)
                in Library.queue -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else -> Pill("Get", "Get ${song.title}") { Library.download(pc, listOf(song)) }
            }
        },
    )
}

@Composable
private fun SongList(
    all: List<Song>,
    search: String,
    emptyText: String,
    first: LazyListScope.() -> Unit,
    folderAction: @Composable (List<Song>) -> Unit,
    songAction: @Composable (Song) -> Unit,
) {
    val folders = remember(all, search) {
        all.filter { it.path.contains(search.trim(), ignoreCase = true) }.groupBy { it.folder }.toSortedMap()
    }
    if (folders.isEmpty()) {
        Text(
            if (all.isEmpty()) emptyText else "Nothing matches \"$search\".",
            Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    LazyColumn(Modifier.fillMaxSize(), trackedListState(), contentPadding = PaddingValues(bottom = 130.dp)) {
        first()
        folders.forEach { (folder, songs) ->
            item("folder:$folder") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        folder.ifEmpty { "Loose songs" }.replace("/", " / "),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    )
                    folderAction(songs)
                }
            }
            items(songs, { it.path }) { song ->
                Row(
                    Modifier.animateItem().fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(song.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    songAction(song)
                }
            }
        }
    }
}
