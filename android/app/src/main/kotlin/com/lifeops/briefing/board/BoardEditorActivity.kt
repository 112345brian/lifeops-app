package com.lifeops.briefing.board

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.location.Geocoder
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card as MaterialCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.fetchOneShotLocation
import com.lifeops.briefing.hasLocationPermission
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.ThemePref
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Edits the scheduled widgets; also what the launcher opens when one is placed. */
class BoardEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widget = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out of a first placement removes the widget.
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
        enableEdgeToEdge()
        actionBar?.hide()
        ThemePref.load(this)
        setContent {
            LifeOpsTheme(darkTheme = ThemePref.isDark()) {
                Surface(Modifier.fillMaxSize()) {
                    BoardEditor(widget.takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }, ::finish) {
                        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
                        finish()
                    }
                }
            }
        }
    }
}

private enum class Sheet { NONE, PLACES, TRAVEL, JSON, LEAVE, DELETE }

@Composable
internal fun BoardEditor(widget: Int?, close: () -> Unit, savedForWidget: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by BoardStore.revision.collectAsState()
    val boards = remember(revision) { BoardStore.boards(context) }
    val places = remember(revision) { BoardStore.places(context) }
    // The draft is its JSON, so it survives rotation as it is.
    var draftJson by rememberSaveable {
        mutableStateOf(BoardStore.board(context, widget?.let { BoardStore.boardFor(context, it) }).toJson().toString())
    }
    val draft = remember(draftJson) { Board.fromJson(draftJson) }
    var loaded by rememberSaveable { mutableStateOf(draftJson) }
    // Remounts the fields when another board, or hand-written JSON, replaces the draft.
    var generation by rememberSaveable { mutableIntStateOf(0) }
    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    var message by rememberSaveable { mutableStateOf("") }
    val changed = draftJson != loaded

    fun edit(board: Board) {
        draftJson = board.toJson().toString()
        message = ""
    }

    fun open(board: Board) {
        edit(board)
        loaded = draftJson
        generation++
    }

    fun save() {
        BoardStore.save(context, draft)
        widget?.let { BoardStore.assign(context, it, draft.id) }
        loaded = draftJson
        message = "Saved"
        if (widget != null || BoardRefresh.placed(context).isNotEmpty()) BoardRefresh.start(context)
        scope.launch {
            // Before closing, which would cancel this.
            BoardRefresh.redraw(context.applicationContext)
            if (widget != null) savedForWidget()
        }
    }

    BackHandler(enabled = changed) { sheet = Sheet.LEAVE }

    Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Scheduled widget", style = MaterialTheme.typography.headlineSmall)
        if (BoardStore.isSynced(context)) {
            Text("This schedule comes from widgets.yaml on your computer. Change it there.")
            Pick("Showing", draft.id, boards.map { it.id }, { id -> boards.find { it.id == id }?.name ?: draft.name }) { id ->
                boards.find { it.id == id }?.let(::open)
            }
            Preview(draft, places)
            TextButton(onClick = { sheet = Sheet.PLACES }) { Text("Places (${places.size})") }
            TextButton(onClick = { sheet = Sheet.TRAVEL }) {
                Text("Travel times from: ${BoardStore.commuteSource(context).label}")
            }
            if (widget != null) {
                Button(onClick = { BoardStore.assign(context, widget, draft.id); savedForWidget() }) {
                    Text("Use for this widget")
                }
            }
            TextButton(onClick = close) { Text("Close") }
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pick("Editing", draft.id, (boards.map { it.id } + draft.id).distinct(),
                { id -> if (id == draft.id) draft.name else boards.first { it.id == id }.name }) { id ->
                boards.find { it.id == id }?.let(::open)
            }
            TextButton(onClick = {
                open(exampleBoard(UUID.randomUUID().toString()).copy(name = "Widget ${boards.size + 1}"))
                loaded = ""
            }) { Text("New") }
        }
        key(generation) { StringField("Name", draft.name, { edit(draft.copy(name = it)) }) }

        Preview(draft, places)

        Text("Scenes", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(draft.stack, { edit(draft.copy(stack = it)) })
            Text(if (draft.stack) "  Every scene that matches shows" else "  The first scene that matches shows")
        }
        val names = places.map { it.name }.ifEmpty { listOf("Home") }
        key(generation, draft.scenes.size) {
            draft.scenes.forEachIndexed { index, scene ->
                SceneCard(scene, names, index, draft.scenes.size,
                    onChange = { next -> edit(draft.copy(scenes = draft.scenes.replaced(index, next))) },
                    onMove = { by -> edit(draft.copy(scenes = draft.scenes.moved(index, by))); generation++ },
                    onDelete = { edit(draft.copy(scenes = draft.scenes.filterIndexed { i, _ -> i != index })); generation++ },
                )
            }
        }
        TextButton(onClick = {
            edit(draft.copy(scenes = draft.scenes + Scene("New scene", ConditionKind.TIME.start(), listOf(Block(Block.Content.Weather)))))
        }) { Text("Add a scene") }

        HorizontalDivider()
        TextButton(onClick = { sheet = Sheet.PLACES }) { Text("Places (${places.size})") }
        TextButton(onClick = { sheet = Sheet.TRAVEL }) {
            Text("Travel times from: ${BoardStore.commuteSource(context).label}")
        }
        TextButton(onClick = { sheet = Sheet.JSON }) { Text("Edit as JSON") }
        if (boards.any { it.id == draft.id } && boards.size > 1) {
            TextButton(onClick = { sheet = Sheet.DELETE }) { Text("Delete this board") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = ::save) { Text(if (widget != null) "Save for this widget" else "Save") }
            TextButton(onClick = { if (changed) sheet = Sheet.LEAVE else close() }) { Text("Close") }
            Text(message)
        }
    }

    val done = { sheet = Sheet.NONE }
    when (sheet) {
        Sheet.NONE -> Unit
        Sheet.PLACES -> PlacesDialog(places, done)
        Sheet.TRAVEL -> TravelDialog(done)
        // The id stays, so the widgets showing this board keep showing it.
        Sheet.JSON -> SourceDialog("Board as JSON", draft.toJson().toString(2),
            { Board.fromJson(it).copy(id = draft.id) }, done) { edit(it); generation++ }
        Sheet.LEAVE -> AlertDialog(
            onDismissRequest = done, title = { Text("Leave without saving?") },
            confirmButton = { TextButton(onClick = close) { Text("Discard") } },
            dismissButton = { TextButton(onClick = done) { Text("Keep editing") } },
        )
        Sheet.DELETE -> AlertDialog(
            onDismissRequest = done, title = { Text("Delete \"${draft.name}\"?") },
            confirmButton = {
                TextButton(onClick = {
                    BoardStore.delete(context, draft.id)
                    open(BoardStore.board(context, null))
                    done()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = done) { Text("Keep") } },
        )
    }
}

private fun <T> List<T>.replaced(at: Int, value: T) = mapIndexed { i, old -> if (i == at) value else old }

private fun <T> List<T>.moved(at: Int, by: Int): List<T> {
    val to = (at + by).coerceIn(indices)
    return toMutableList().apply { add(to, removeAt(at)) }
}

/** The board as it would look on a chosen day at a chosen time, from today's data. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Preview(board: Board, places: List<Place>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var day by rememberSaveable { mutableStateOf(LocalDate.now().dayOfWeek) }
    var quarter by rememberSaveable { mutableIntStateOf(LocalTime.now().let { it.hour * 4 + it.minute / 15 }) }
    var at by rememberSaveable { mutableStateOf<String?>(null) }
    var fetching by remember { mutableStateOf(false) }
    val revision by BoardStore.revision.collectAsState()
    val when_ = LocalDateTime.of(LocalDate.now().with(TemporalAdjusters.nextOrSame(day)), LocalTime.of(quarter / 4, quarter % 4 * 15))
    val pretend = places.find { it.name == at }
    val view by produceState<BoardView?>(null, board, when_, pretend, revision) {
        value = BoardData.view(context, board, when_, pretend)
    }

    Text("Preview", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DayOfWeek.entries.forEach { d ->
            FilterChip(d == day, { day = d }, label = { Text(d.short().replaceFirstChar { it.uppercase() }) })
        }
    }
    Text(when_.format(DateTimeFormatter.ofPattern("EEEE h:mm a", Locale.US)))
    Slider(quarter.toFloat(), { quarter = it.toInt() }, valueRange = 0f..95f)
    if (places.isNotEmpty()) {
        Pick("As if at", at, listOf<String?>(null) + places.map { it.name }, { it ?: "where I am" }) { at = it }
    }
    MaterialCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val shown = view
            if (shown == null) {
                Text("Reading…")
            } else {
                Text(shown.scenes.joinToString(" · ").ifEmpty { "Nothing scheduled then" }, style = MaterialTheme.typography.labelLarge)
                shown.cards.forEach { card ->
                    Column {
                        if (card.title.isNotEmpty()) Text(card.title, style = MaterialTheme.typography.labelMedium)
                        card.headline?.let { Text(it, style = MaterialTheme.typography.headlineMedium) }
                        card.lines.forEach { Text(it) }
                    }
                }
                shown.errors.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    Text("Weather and travel times are the latest read, not a forecast for that time.",
        style = MaterialTheme.typography.bodySmall)
    TextButton(enabled = !fetching, onClick = {
        fetching = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val app = context.applicationContext
                    BoardData.locate(app)
                    val moment = BoardData.moment(app, when_).let { if (pretend != null) it.copy(location = pretend.point) else it }
                    BoardData.fetch(app, BoardData.resolver.active(board, moment).second, force = true)
                }
            } finally {
                fetching = false
                BoardStore.changed()
            }
        }
    }) { Text(if (fetching) "Reading…" else "Read weather, travel and news now") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SceneCard(
    scene: Scene, places: List<String>, index: Int, count: Int,
    onChange: (Scene) -> Unit, onMove: (Int) -> Unit, onDelete: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var blocksChanged by remember { mutableIntStateOf(0) }
    MaterialCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(scene.name, style = MaterialTheme.typography.titleSmall)
                    Text(scene.blocks.joinToString(", ") { it.kind().label }, style = MaterialTheme.typography.bodySmall)
                }
                Switch(scene.enabled, { onChange(scene.copy(enabled = it)) })
                TextButton(onClick = { open = !open }) { Text(if (open) "Done" else "Edit") }
            }
            if (!open) return@Column
            StringField("Scene name", scene.name, { onChange(scene.copy(name = it)) })
            Text("When", style = MaterialTheme.typography.labelLarge)
            ConditionEditor(scene.condition, places, "Always") { onChange(scene.copy(condition = it)) }
            HorizontalDivider()
            key(blocksChanged, scene.blocks.size) {
                scene.blocks.forEachIndexed { i, block ->
                    fun set(next: Block) = onChange(scene.copy(blocks = scene.blocks.replaced(i, next)))
                    fun reorder(blocks: List<Block>) { blocksChanged++; onChange(scene.copy(blocks = blocks)) }
                    FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                        Pick("Block", block.kind(), BlockKind.entries, { it.label }) {
                            blocksChanged++; set(block.copy(content = it.start()))
                        }
                        TextButton(onClick = { reorder(scene.blocks.moved(i, -1)) }, enabled = i > 0) { Text("↑", Modifier.semantics { contentDescription = "Move block up" }) }
                        TextButton(onClick = { reorder(scene.blocks.moved(i, 1)) }, enabled = i < scene.blocks.lastIndex) { Text("↓", Modifier.semantics { contentDescription = "Move block down" }) }
                        TextButton(onClick = { reorder(scene.blocks.filterIndexed { j, _ -> j != i }) }) { Text("✕", Modifier.semantics { contentDescription = "Remove block" }) }
                    }
                    StringField("Heading (optional)", block.title, { set(block.copy(title = it)) })
                    BlockFields(block, places, ::set)
                    ConditionEditor(block.showIf, places, "Shows whenever the scene does") { set(block.copy(showIf = it)) }
                    HorizontalDivider()
                }
            }
            AddBlock { onChange(scene.copy(blocks = scene.blocks + Block(it.start()))) }
            Row {
                TextButton(onClick = { onMove(-1) }, enabled = index > 0) { Text("Move up") }
                TextButton(onClick = { onMove(1) }, enabled = index < count - 1) { Text("Move down") }
                TextButton(onClick = onDelete) { Text("Delete scene") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddBlock(add: (BlockKind) -> Unit) {
    Text("Add a block", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BlockKind.entries.forEach { kind -> FilterChip(false, { add(kind) }, label = { Text(kind.label) }) }
    }
}

@Composable
private fun SourceDialog(
    title: String, source: String, read: (String) -> Board, done: () -> Unit, apply: (Board) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(source) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = done,
        title = { Text(title) },
        text = {
            Column {
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching { read(text) }
                    .onSuccess { apply(it); done() }
                    .onFailure { error = it.message ?: "Not a board" }
            }) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
}

@Composable
private fun PlacesDialog(places: List<Place>, done: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(if (places.isEmpty()) "Home" else "") }
    var where by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        note = if (granted) "Allowed. Press again." else "Location was not allowed"
    }
    fun point(): GeoPoint? {
        val parts = where.split(",").map { it.trim().toDoubleOrNull() }
        val (lat, lon) = parts.takeIf { it.size == 2 } ?: return null
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }
    fun show(p: GeoPoint) { where = "%.5f, %.5f".format(Locale.US, p.lat, p.lon) }

    AlertDialog(
        onDismissRequest = done,
        title = { Text("Places") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                places.forEach { place ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(place.name, Modifier.weight(1f))
                        TextButton(onClick = { BoardStore.savePlaces(context, places - place) }) { Text("Remove") }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(address, { address = it }, label = { Text("Address to look up") }, singleLine = true)
                TextButton(enabled = address.isNotBlank(), onClick = {
                    scope.launch {
                        // Android's own geocoder: no key; the phone's provider sees the address.
                        @Suppress("DEPRECATION")
                        val found = withContext(Dispatchers.IO) {
                            runCatching { Geocoder(context).getFromLocationName(address, 1)?.firstOrNull() }.getOrNull()
                        }
                        if (found == null) note = "Not found" else { show(GeoPoint(found.latitude, found.longitude)); note = "" }
                    }
                }) { Text("Look up") }
                TextButton(onClick = {
                    if (!hasLocationPermission(context)) ask.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                    else scope.launch {
                        val fix = runCatching { fetchOneShotLocation(context) }.getOrNull()
                        if (fix == null) note = "No location right now" else show(GeoPoint(fix.first, fix.second))
                    }
                }) { Text("Use where I am") }
                OutlinedTextField(where, { where = it }, label = { Text("Latitude, longitude") }, singleLine = true)
                if (note.isNotEmpty()) Text(note)
                Text("For the widget to know where you are while the app is closed, set LifeOps' location permission to \"Allow all the time\" in Android's settings.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !name.trim().equals(HERE, true) && point() != null, onClick = {
                val place = Place(name.trim(), point()!!)
                BoardStore.savePlaces(context, places.filterNot { it.name.equals(place.name, true) } + place)
                name = ""; where = ""; address = ""
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Done") } },
    )
}

@Composable
private fun TravelDialog(done: () -> Unit) {
    val context = LocalContext.current
    var source by remember { mutableStateOf(BoardStore.commuteSource(context)) }
    var typed by remember(source) { mutableStateOf(BoardStore.commuteKey(context, source)) }
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Travel times") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CommuteSource.entries.forEach { option ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(source == option, { source = option })
                        Column {
                            Text(option.label)
                            Text(option.needs, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (source.needsKey) {
                    OutlinedTextField(typed, { typed = it }, label = { Text("Your key") }, singleLine = true)
                }
                if (source != CommuteSource.MANUAL) {
                    Text("Both ends of a commute are sent to the source you pick.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (source.needsKey) BoardStore.setCommuteKey(context, source, typed)
                BoardStore.setCommuteSource(context, source)
                done()
            }) { Text("Use") }
        },
        dismissButton = { TextButton(onClick = done) { Text("Cancel") } },
    )
}
