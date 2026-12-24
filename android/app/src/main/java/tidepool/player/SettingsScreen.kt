package tidepool.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.session.R as Icons

@Composable
fun SettingsScreen(close: () -> Unit) {
    BackHandler(onBack = close)
    // The empty pointerInput stops taps from reaching the list underneath.
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pointerInput(Unit) {}
            .safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.rotate(180f)) { Control(Icons.drawable.media3_icon_play, "Back", 22.dp, onClick = close) }
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }
        Title("Theme")
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(10.dp)) {
            themes.chunked(4).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { Swatch(it, Modifier.weight(1f)) } }
            }
        }
        Note("Your PC panel gets the same theme while it is connected.")
        Title("Effects")
        Effect.entries.forEach { effect ->
            SwitchRow(effect.label, effect.about, effect in Library.effects, { Library.use(effect, it) })
        }
        Note("Turn these off if the app feels slow, or to save battery.")

        val context = LocalContext.current.applicationContext
        Title("Lock screen")
        var lock by remember { mutableStateOf(LockScreen.isOn(context)) }
        SwitchRow("Player on the lock screen", "Also in your notifications", lock, { lock = it; LockScreen.use(context, it) })
        Title("Home screen widgets")
        Widget.entries.forEach { widget ->
            var on by remember { mutableStateOf(widget.isOn(context)) }
            SwitchRow(widget.label, widget.about, on, { on = it; widget.use(context, it) }) {
                if (on) Pill("Add", "Add ${widget.label} to your home screen", solid = false) { widget.add(context) }
            }
        }
        Note("Tap Add to put one on your home screen. Turning one off removes it from there.")
    }
}

@Composable
private fun SwitchRow(label: String, about: String, on: Boolean, change: (Boolean) -> Unit, extra: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(4.dp, 12.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(label)
        Text(about, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    extra()
    Switch(on, null)
}

@Composable
private fun Title(text: String) = Text(text, Modifier.padding(4.dp, 24.dp, 4.dp, 12.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun Note(text: String) =
    Text(text, Modifier.padding(4.dp, 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Swatch(theme: Look, modifier: Modifier) {
    val on = theme == Library.look
    val shape = RoundedCornerShape(Corner)
    Column(
        modifier.clip(shape).background(theme.panel)
            .border(if (on) 2.dp else 1.dp, if (on) theme.accent else MaterialTheme.colorScheme.outlineVariant, shape)
            .selectable(on, role = Role.RadioButton) { Library.useTheme(theme) }.padding(vertical = 14.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(44.dp).background(theme.background, CircleShape), Alignment.Center) {
            Box(Modifier.size(18.dp).background(theme.ripple, CircleShape))
        }
        Text(theme.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
    }
}
