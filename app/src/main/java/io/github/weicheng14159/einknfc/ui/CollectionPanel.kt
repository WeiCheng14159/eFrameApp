package io.github.weicheng14159.einknfc.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.weicheng14159.einknfc.CollectionSummary
import io.github.weicheng14159.einknfc.InkStyle
import io.github.weicheng14159.einknfc.MainViewModel
import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.ROTATION_CHOICES
import io.github.weicheng14159.einknfc.UiState
import io.github.weicheng14159.einknfc.rotationLabel

/** Photo collections: import, choose which rotate, how they're drawn, and how often they change. */
@Composable
internal fun CollectionPanel(state: UiState, vm: MainViewModel) {
    val s = state.settings
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::importFolder)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) vm.importPhotos(uris, state.collections.lastOrNull()?.name ?: "Photos")
    }
    var deleting by remember { mutableStateOf<String?>(null) }

    PanelTitle("Photo collections")
    if (state.collections.isEmpty()) {
        Hint("Copy a folder of pictures to the phone (for example the zen_img folder), then import it. The pictures are copied into the app.")
    }
    state.importing?.let { n ->
        Hint("Importing… $n pictures")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) {
            PrimaryButton("Import folder", enabled = state.importing == null) { folder.launch(null) }
        }
        OutlinedButton(
            onClick = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = state.importing == null,
            modifier = Modifier.weight(1f),
        ) { Text("Add photos") }
    }

    state.collections.forEach { c ->
        CollectionRow(c, included = s.collections.isEmpty() || c.name in s.collections, onToggle = { on -> vm.toggleCollection(c.name, on) }) {
            deleting = c.name
        }
    }

    if (state.rotationSize > 0) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.stepCollection(-1) }) { Text("‹ Prev") }
            Text("Preview ${state.collectionIndex + 1} of ${state.rotationSize}", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton(onClick = { vm.stepCollection(1) }) { Text("Next ›") }
        }
    }

    PanelTitle("Black and white")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        InkStyle.entries.forEachIndexed { i, style ->
            SegmentedButton(
                selected = s.inkStyle == style,
                onClick = { vm.update { it.copy(inkStyle = style) } },
                shape = SegmentedButtonDefaults.itemShape(i, InkStyle.entries.size),
                icon = {},
            ) { Text(style.label, maxLines = 1) }
        }
    }
    when (s.inkStyle) {
        InkStyle.INK_AUTO -> Hint("For drawings and scans: trims the paper border and picks a black-white level per picture.")
        InkStyle.INK_FIXED -> LevelSlider(s.inkLevel) { level -> vm.update { it.copy(inkLevel = level) } }
        InkStyle.PHOTO -> Hint("For photos: dithered, so shades of grey come out as dot patterns.")
    }

    if (s.output == Output.FRAME) {
        PanelTitle("Change picture every")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ROTATION_CHOICES.forEachIndexed { i, minutes ->
                SegmentedButton(
                    selected = s.rotationMinutes == minutes,
                    onClick = { vm.update { it.copy(rotationMinutes = minutes) } },
                    shape = SegmentedButtonDefaults.itemShape(i, ROTATION_CHOICES.size),
                    icon = {},
                ) { Text(rotationLabel(minutes).replace(" ", ""), maxLines = 1) }
            }
        }
        SwitchRow("Shuffle", "Random order, reshuffled every round", s.shuffle) { on -> vm.update { it.copy(shuffle = on) } }
        Hint("Changes apply when you tap “Send rotation to frame”. The frame keeps rotating on its own after that.")
    } else {
        Hint("Each tap writes the next picture.")
    }

    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “$name”?") },
            text = { Text("Removes the copied pictures from this app. The originals on your phone are not touched.") },
            confirmButton = { TextButton(onClick = { vm.deleteCollection(name); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CollectionRow(c: CollectionSummary, included: Boolean, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = included, onCheckedChange = onToggle)
        Text("${c.name} · ${c.count}", Modifier.weight(1f))
        TextButton(onClick = onDelete) { Text("Delete") }
    }
}

@Composable
private fun LevelSlider(level: Int, onChange: (Int) -> Unit) {
    var value by remember(level) { mutableFloatStateOf(level.toFloat()) }
    Hint("Level ${value.toInt()}: lighter greys above it turn white, darker turn black.")
    Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onChange(value.toInt()) }, valueRange = 32f..224f)
}
