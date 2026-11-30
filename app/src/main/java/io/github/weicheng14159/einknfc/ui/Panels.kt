package io.github.weicheng14159.einknfc.ui

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.weicheng14159.einknfc.MainViewModel
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.UiState
import io.github.weicheng14159.einknfc.source.CalendarInfo
import io.github.weicheng14159.einknfc.source.CalendarRange

// ---------------------------------------------------------------------------- Calendar

@Composable
internal fun CalendarPanel(state: UiState, vm: MainViewModel) {
    val s = state.settings
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onPermissionsChanged()
    }
    if (!state.hasCalendarPermission) {
        PanelTitle("Your schedule")
        Hint("Shows events from every calendar synced to this phone: Google, Outlook, Samsung and more. Nothing leaves your phone.")
        PrimaryButton("Allow calendar access") { permission.launch(Manifest.permission.READ_CALENDAR) }
        return
    }

    var choosing by remember { mutableStateOf(false) }
    PanelTitle("Show")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        CalendarRange.entries.forEachIndexed { i, range ->
            SegmentedButton(
                selected = s.range == range,
                onClick = { vm.update { it.copy(range = range) } },
                shape = SegmentedButtonDefaults.itemShape(i, CalendarRange.entries.size),
                icon = {},
            ) { Text(range.label, maxLines = 1) }
        }
    }
    SettingRow(
        title = "Calendars",
        subtitle = calendarSummary(state.calendars, s.calendarIds),
        onClick = { choosing = true },
    ) { TextButton(onClick = { choosing = true }) { Text("Choose") } }
    SwitchRow("Hide finished events", "Skip today's events that are already over", s.hideFinished) { on ->
        vm.update { it.copy(hideFinished = on) }
    }
    SwitchRow("Refresh on every NFC tap", "Re-reads your calendar each time you tap the display", s.refreshOnTap) { on ->
        vm.update { it.copy(refreshOnTap = on) }
    }
    OutlinedButton(onClick = vm::render, modifier = Modifier.fillMaxWidth()) { Text("Refresh preview") }

    if (choosing) {
        CalendarChooser(state.calendars, s.calendarIds, onDismiss = { choosing = false }) { ids ->
            vm.update { it.copy(calendarIds = ids) }
            choosing = false
        }
    }
}

private fun calendarSummary(all: List<CalendarInfo>, selected: Set<Long>): String = when {
    all.isEmpty() -> "No calendars found. Check that calendar sync is on."
    selected.isEmpty() -> "All calendars (${all.size})"
    else -> all.filter { it.id in selected }.joinToString { it.name }.ifEmpty { "None selected" }
}

/** Multi-select list grouped by account. An empty selection means "all calendars". */
@Composable
private fun CalendarChooser(
    calendars: List<CalendarInfo>,
    initial: Set<Long>,
    onDismiss: () -> Unit,
    onConfirm: (Set<Long>) -> Unit,
) {
    val allIds = calendars.map { it.id }.toSet()
    var selected by remember { mutableStateOf(if (initial.isEmpty()) allIds else initial intersect allIds) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Calendars to show") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    CheckRow("All calendars", selected == allIds, bold = true) { on -> selected = if (on) allIds else emptySet() }
                    HorizontalDivider()
                }
                calendars.groupBy { "${it.provider} · ${it.account}" }.forEach { (account, list) ->
                    item {
                        Text(
                            account,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    items(list, key = { it.id }) { cal ->
                        CheckRow(cal.name, cal.id in selected, dotColor = Color(cal.color)) { on ->
                            selected = if (on) selected + cal.id else selected - cal.id
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected.isNotEmpty(),
                onClick = { onConfirm(if (selected == allIds) emptySet() else selected) },
            ) { Text("Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CheckRow(text: String, checked: Boolean, bold: Boolean = false, dotColor: Color? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        dotColor?.let { Box(Modifier.size(12.dp).background(it, CircleShape)) }
        Text(
            text,
            Modifier.padding(start = if (dotColor != null) 10.dp else 0.dp),
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

// ---------------------------------------------------------------------------- Photos

@Composable
internal fun PhotoPanel(state: UiState, vm: MainViewModel) {
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::pickPhoto)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let(vm::pickPhoto)
    }
    PanelTitle("Photo")
    Hint("Pick any picture. It is converted to black and white with dithering.")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            PrimaryButton("Gallery") {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        OutlinedButton(onClick = { files.launch("image/*") }, modifier = Modifier.weight(1f)) { Text("Files") }
    }
    FitChoice(state, vm)
}

@Composable
internal fun DailyImagePanel(state: UiState, vm: MainViewModel, source: Source) {
    val loaded = source in state.loadedImages
    if (source == Source.BING) {
        PanelTitle("Bing image of the day")
        Hint("Today's photo from the Bing home page.")
        PrimaryButton(if (loaded) "Get latest image" else "Get today's image", enabled = !state.loading, onClick = vm::loadBing)
    } else {
        PanelTitle("NASA picture of the day")
        Hint("Astronomy Picture of the Day. If it says \"rate limited\", add a free API key in Settings.")
        PrimaryButton(if (loaded) "Get latest image" else "Get today's image", enabled = !state.loading, onClick = vm::loadNasa)
    }
    FitChoice(state, vm)
    SwitchRow("Show caption", "Image title along the bottom", state.settings.showCaption) { on ->
        vm.update { it.copy(showCaption = on) }
    }
}

@Composable
private fun FitChoice(state: UiState, vm: MainViewModel) {
    val options = listOf(true to "Fill screen", false to "Whole image")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (crop, label) ->
            SegmentedButton(
                selected = state.settings.cropPhotos == crop,
                onClick = { vm.update { it.copy(cropPhotos = crop) } },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label) }
        }
    }
}

// ---------------------------------------------------------------------------- Note

@Composable
internal fun NotePanel(state: UiState, vm: MainViewModel) {
    val context = LocalContext.current
    val s = state.settings
    var title by rememberSaveable(s.noteTitle) { mutableStateOf(s.noteTitle) }
    var body by rememberSaveable(s.noteBody) { mutableStateOf(s.noteBody) }

    PanelTitle("Note")
    Hint("From Google Keep: open a note, tap ⋮ › Send › Send via other apps › eFrame.")
    val keep = remember { context.packageManager.getLaunchIntentForPackage(KEEP_PACKAGE) }
    if (keep != null) {
        OutlinedButton(onClick = { context.startActivity(keep.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Open Google Keep")
        }
    }
    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
    OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(), label = { Text("Note") }, minLines = 4, maxLines = 10)
    PrimaryButton("Show note", enabled = title.isNotBlank() || body.isNotBlank()) { vm.setNote(title, body) }
}

private const val KEEP_PACKAGE = "com.google.android.keep"

// ---------------------------------------------------------------------------- shared rows

@Composable
internal fun PanelTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium)

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingRow(title, subtitle, onClick = { onChange(!checked) }) { Switch(checked = checked, onCheckedChange = onChange) }

@Composable
internal fun SettingRow(title: String, subtitle: String, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}
