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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.weicheng14159.einknfc.FrameState
import io.github.weicheng14159.einknfc.Orientation
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.epd.DisplayModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    frame: FrameState,
    checkFrame: () -> Unit,
    onDismiss: () -> Unit,
) {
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

            FrameSettings(settings, update, frame, checkFrame)

            HorizontalDivider()
            SectionTitle("NFC display")
            DisplayModel.entries.forEach { model ->
                RadioRow(model.label, settings.model == model) { update { it.copy(model = model) } }
            }

            HorizontalDivider()
            SectionTitle("NFC display orientation")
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
private fun FrameSettings(settings: Settings, update: ((Settings) -> Settings) -> Unit, frame: FrameState, checkFrame: () -> Unit) {
    var showToken by remember { mutableStateOf(false) }
    SectionTitle("Wi-Fi frame")
    Hint("The Raspberry Pi frame server. Over Tailscale use its https://…ts.net address; the phone needs the Tailscale app connected.")
    val badUrl = settings.frameUrl.isNotBlank() && !settings.frameUrl.matches(Regex("^https?://.+"))
    OutlinedTextField(
        value = settings.frameUrl,
        onValueChange = { url -> update { it.copy(frameUrl = url.trim()) } },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Address") },
        placeholder = { Text("https://my-pi.my-tailnet.ts.net") },
        isError = badUrl,
        supportingText = if (badUrl) {
            { Text("Start the address with https:// (or http:// on a local network)") }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
    OutlinedTextField(
        value = settings.frameToken,
        onValueChange = { token -> update { it.copy(frameToken = token.trim()) } },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("Access token") },
        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") } },
    )
    Hint("The token is printed by the Pi's deploy script, and stored in ~/.config/eframe/env on the Pi.")
    OutlinedButton(onClick = checkFrame, enabled = frame !is FrameState.Busy, modifier = Modifier.fillMaxWidth()) { Text("Test connection") }
    when (frame) {
        is FrameState.Busy -> Hint(frame.label)
        is FrameState.Done -> Text("✓ ${frame.message}", color = MaterialTheme.colorScheme.primary)
        is FrameState.Failed -> Text(frame.reason, color = MaterialTheme.colorScheme.error)
        FrameState.Idle -> Unit
    }

    SectionTitle("Frame orientation")
    Hint("How the frame hangs on the wall.")
    Orientation.entries.forEach { o ->
        RadioRow(o.label, settings.frameOrientation == o) { update { it.copy(frameOrientation = o) } }
    }
    SwitchRow(
        "Keep the frame up to date",
        "Hourly in the background: redraws the calendar and fetches the new picture of the day",
        settings.autoRefresh,
    ) { on -> update { it.copy(autoRefresh = on) } }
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
