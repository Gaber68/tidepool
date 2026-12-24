package tidepool.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.session.R as Icons

/** Something with songs in it: one of your playlists, or a folder from the PC when [playlist] is null. */
private class Shelf(val key: String, val name: String, val songs: List<Song>, val playlist: Playlist? = null)

/** The name box that is open: what it is for and what happens with the name. */
private class Naming(val title: String, val start: String = "", val renaming: String? = null, val save: (String) -> Unit)

private val Song.artist get() = Library.details[path]?.artist.orEmpty()
private fun count(songs: Int) = if (songs == 1) "1 song" else "$songs songs"

@Composable
fun PhoneSongs(
    search: String, playing: String?, moving: Boolean, orderChosen: () -> Unit, play: (List<Song>, Song) -> Unit,
) {
    val onPhone = Library.onPhone
    val shelves = remember(onPhone, Library.playlists) {
        val byPath = onPhone.associateBy { it.path }
        Library.playlists.map { Shelf("playlist:${it.id}", it.name, it.songs.mapNotNull(byPath::get), it) } +
            onPhone.filter { it.folder.isNotEmpty() }.groupBy { it.folder }.toSortedMap()
                .map { (folder, songs) -> Shelf("folder:$folder", folder.replace("/", " / "), songs) }
    }
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(page != null) { page = null }
    LaunchedEffect(shelves, page) { if (shelves.none { it.key == page }) page = null }

    var naming by remember { mutableStateOf<Naming?>(null) }
    var filing by remember { mutableStateOf<Song?>(null) }
    var removing by remember { mutableStateOf<Song?>(null) }
    var deleting by remember { mutableStateOf<Playlist?>(null) }
    var filling by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current.applicationContext
    var covering by rememberSaveable { mutableStateOf<String?>(null) } // saved, as Android may close the app while you pick
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picture ->
        val song = Library.onPhone.find { it.path == covering }
        if (picture != null && song != null) Library.chooseCover(context, song, picture)
    }

    val row = rememberLazyListState()
    var playlistCount by remember { mutableIntStateOf(Library.playlists.size) }
    LaunchedEffect(Library.playlists.size) {
        // A new playlist goes before the folders, which can be out of sight.
        if (Library.playlists.size > playlistCount) row.animateScrollToItem(Library.playlists.lastIndex)
        playlistCount = Library.playlists.size
    }

    fun ordered(songs: List<Song>, playlist: Playlist? = null): List<Song> {
        val wanted = search.trim()
        val found = songs.filter { it.path.contains(wanted, ignoreCase = true) || it.artist.contains(wanted, ignoreCase = true) }
        // In a playlist, "date added" means added to that playlist, newest first.
        return if (playlist != null && Library.order == Order.ADDED) found.asReversed()
        else found.inOrder(Library.order, Library.details, Library.seed)
    }

    AnimatedContent(
        page, label = "page",
        transitionSpec = {
            val side = if (targetState != null) 1 else -1
            (slideInHorizontally { side * it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -side * it / 3 } + fadeOut())
        },
    ) { key ->
        val shelf = shelves.find { it.key == key }
        val songs = remember(shelf, shelves, search, Library.order, Library.seed, Library.details) {
            ordered(shelf?.songs ?: onPhone, shelf?.playlist)
        }
        LazyColumn(Modifier.fillMaxSize(), trackedListState(), contentPadding = PaddingValues(bottom = 130.dp)) {
            if (shelf == null) {
                item("playlists") {
                    Heading("Playlists") {
                        Pill("New playlist") { naming = Naming("New playlist") { Library.createPlaylist(it) } }
                    }
                }
                item("shelves") {
                    val found = shelves.filter { it.name.contains(search.trim(), ignoreCase = true) }
                    if (shelves.isEmpty()) Hint("Make a playlist, or download a folder from your PC.")
                    LazyRow(state = row, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(found, { it.key }) { Tile(it, Modifier.animateItem()) { page = it.key } }
                    }
                }
                item("all") {
                    Heading("All songs", count(songs.size)) { if (songs.isNotEmpty()) Pill("Play") { play(songs, songs.first()) } }
                }
            } else {
                item("top") {
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.rotate(180f)) { Control(Icons.drawable.media3_icon_play, "Back", 22.dp) { page = null } }
                        Column(Modifier.weight(1f)) {
                            Text(shelf.name, style = MaterialTheme.typography.titleLarge)
                            Text(count(shelf.songs.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (songs.isNotEmpty()) Pill("Play") { play(songs, songs.first()) }
                    }
                    FlowRow(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
                        val mine = shelf.playlist
                        if (mine != null) {
                            val missing = Library.onPc.filter { it.path in mine.songs && it !in onPhone && it !in Library.queue }
                            if (missing.isNotEmpty()) Pill("Get ${count(missing.size)} from PC") { Library.savedPc()?.let { Library.download(it, missing) } }
                            Pill("Add songs", solid = false) { filling = mine.id }
                            Pill("Rename", solid = false) { naming = Naming("Rename playlist", mine.name, mine.id) { Library.renamePlaylist(mine.id, it) } }
                            Pill("Delete", solid = false) { deleting = mine }
                        } else {
                            Pill("Copy to a playlist", solid = false) { naming = Naming("New playlist", shelf.name) { Library.createPlaylist(it, shelf.songs) } }
                        }
                    }
                }
            }
            item("orders") { Orders(orderChosen) }
            if (songs.isEmpty()) item("empty") {
                Hint(
                    if (search.isNotBlank()) "Nothing matches \"$search\"."
                    else if (shelf == null) "No songs here yet. Tap the computer at the top to get some from your PC."
                    else "This playlist is empty. Tap \"Add songs\".",
                )
            }
            songRows(songs, playing, moving, shelf?.playlist, { filing = it }, { removing = it }, {
                covering = it.path
                pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) { play(songs, it) }
        }
    }

    filing?.let { song ->
        FilingDialog(song, close = { filing = null }) {
            filing = null
            naming = Naming("New playlist") { Library.createPlaylist(it, listOf(song)) }
        }
    }
    naming?.let { NameDialog(it) { naming = null } }
    Library.playlists.find { it.id == filling }?.let { FillDialog(it) { filling = null } }
    removing?.let { song ->
        Confirm("Delete from phone?", "${song.title} will be deleted from this phone. The copy on your PC stays.", "Delete", { removing = null }) { Library.remove(song) }
    }
    deleting?.let { playlist ->
        Confirm("Delete playlist?", "${playlist.name} will be deleted. Its songs stay on your phone.", "Delete", { deleting = null }) { Library.deletePlaylist(playlist.id) }
    }
}

@Composable
private fun Hint(text: String) = Text(text, Modifier.padding(20.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Heading(text: String, small: String? = null, action: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.titleLarge)
            if (small != null) Text(small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }

/** A playlist card, with up to three of its covers floating in a row. */
@Composable
private fun Tile(shelf: Shelf, modifier: Modifier, open: () -> Unit) = Column(
    modifier.squeezeClick(open).width(156.dp).clip(RoundedCornerShape(Corner))
        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f))
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f), RoundedCornerShape(Corner)).padding(16.dp),
) {
    Row(Modifier.height(56.dp), Arrangement.spacedBy((-22).dp)) {
        shelf.songs.take(3).forEach {
            SongCover(it, CircleShape, Modifier.size(56.dp).border(2.dp, MaterialTheme.colorScheme.background, CircleShape))
        }
        if (shelf.songs.isEmpty()) Box(Modifier.size(56.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
    }
    Text(shelf.name, Modifier.padding(top = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
    Text(count(shelf.songs.size) + if (shelf.playlist == null) ", PC" else "", maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Orders(chosen: () -> Unit) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 10.dp).selectableGroup(), Arrangement.spacedBy(8.dp),
) {
    Order.entries.forEach { order ->
        val on = Library.order == order
        val back by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f))
        val front by animateColorAsState(if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
        Box(
            Modifier.height(48.dp).clip(CircleShape)
                .selectable(on, role = Role.RadioButton) { Library.choose(order); chosen() }.wrapContentHeight()
                .background(back, CircleShape).border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f), CircleShape).padding(16.dp, 8.dp),
        ) { Text(order.label, color = front, fontWeight = FontWeight.SemiBold) }
    }
}

private fun LazyListScope.songRows(
    songs: List<Song>, playing: String?, moving: Boolean, playlist: Playlist?,
    file: (Song) -> Unit, remove: (Song) -> Unit, cover: (Song) -> Unit, play: (Song) -> Unit,
) = items(songs, { "song:${it.path}" }) { song ->
    Row(
        Modifier.animateItem().clickable { play(song) }.fillMaxWidth().heightIn(min = 68.dp).padding(start = 20.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SongCover(song, RoundedCornerShape(12.dp), Modifier.size(48.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (song.path == playing) FontWeight.Bold else FontWeight.Normal)
            Text(
                song.artist.ifEmpty { "Unknown artist" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (song.path == playing) PlayingBars(moving)
        Box {
            var open by remember { mutableStateOf(false) }
            IconButton({ open = true }) {
                Icon(painterResource(R.drawable.ic_more), "Options for ${song.title}", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(open, { open = false }, shape = RoundedCornerShape(18.dp)) {
                DropdownMenuItem({ Text("Add to a playlist") }, { open = false; file(song) })
                if (playlist != null) DropdownMenuItem({ Text("Remove from this playlist") }, { open = false; Library.putInPlaylist(playlist.id, song, false) })
                DropdownMenuItem({ Text("Choose a cover") }, { open = false; cover(song) })
                if (Library.coverFile(song.path) != null) DropdownMenuItem({ Text("Use the original cover") }, { open = false; Library.useOwnCover(song) })
                DropdownMenuItem({ Text("Delete from phone") }, { open = false; remove(song) })
            }
        }
    }
}

@Composable
private fun Confirm(title: String, text: String, yes: String, close: () -> Unit, act: () -> Unit) = AlertDialog(
    onDismissRequest = close, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ close(); act() }) { Text(yes) } },
    dismissButton = { TextButton(close) { Text("Keep") } },
)

@Composable
private fun NameDialog(naming: Naming, close: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(naming.start) }
    val problem = nameProblem(name, Library.playlists, naming.renaming)
    val focus = remember { FocusRequester() }
    val save = { if (problem == null) { close(); naming.save(name) } }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = close, title = { Text(naming.title) },
        text = {
            OutlinedTextField(
                name, { name = it.take(60) }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Playlist name") }, singleLine = true,
                supportingText = { if (name.isNotEmpty() && problem != null) Text(problem) }, shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions { save() },
            )
        },
        confirmButton = { TextButton({ save() }, enabled = problem == null) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

/** Ticks which playlists [song] is in. */
@Composable
private fun FilingDialog(song: Song, close: () -> Unit, new: () -> Unit) = AlertDialog(
    onDismissRequest = close, title = { Text("Add to a playlist") },
    text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (Library.playlists.isEmpty()) item { Text("You have no playlists yet.") }
            items(Library.playlists, { it.id }) { list ->
                Tick(list.name, song.path in list.songs) { Library.putInPlaylist(list.id, song, it) }
            }
        }
    },
    confirmButton = { TextButton(close) { Text("Done") } },
    dismissButton = { TextButton(new) { Text("New playlist") } },
)

/** Ticks which songs are in [playlist]. */
@Composable
private fun FillDialog(playlist: Playlist, close: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val songs = remember(search, Library.onPhone, Library.details) {
        Library.onPhone.filter { it.title.contains(search.trim(), true) || it.artist.contains(search.trim(), true) }
            .inOrder(Order.NAME, Library.details, 0)
    }
    AlertDialog(
        onDismissRequest = close, title = { Text("Add songs") },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Search") }, singleLine = true, shape = RoundedCornerShape(16.dp))
                LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 360.dp)) {
                    items(songs, { it.path }) { song -> Tick(song.title, song.path in playlist.songs) { Library.putInPlaylist(playlist.id, song, it) } }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}

@Composable
private fun Tick(text: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).heightIn(min = 52.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(on, null, Modifier.padding(end = 14.dp))
    Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
}
