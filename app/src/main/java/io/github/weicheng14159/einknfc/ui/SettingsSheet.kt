package io.github.weicheng14159.einknfc.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.weicheng14159.einknfc.Orientation
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.epd.DisplayModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(settings: Settings, update: ((Settings) -> Settings) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.titleLarge)

            SectionTitle("Display")
            DisplayModel.entries.forEach { model ->
                RadioRow(model.label, settings.model == model) { update { it.copy(model = model) } }
            }

            HorizontalDivider()
            SectionTitle("Orientation")
            Hint("How the display is mounted. Pick a ↻ option if the picture comes out upside down.")
            Orientation.entries.forEach { o ->
                RadioRow(o.label, settings.orientation == o) { update { it.copy(orientation = o) } }
            }

            HorizontalDivider()
            SwitchRow("Invert colours", "White text on black", settings.invert) { on -> update { it.copy(invert = on) } }

            HorizontalDivider()
            SectionTitle("NASA API key")
            Hint("Optional. Get a free key at api.nasa.gov. Leave empty to use the shared demo key.")
            OutlinedTextField(
                value = settings.nasaApiKey,
                onValueChange = { key -> update { it.copy(nasaApiKey = key.trim()) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("DEMO_KEY") },
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun RadioRow(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
