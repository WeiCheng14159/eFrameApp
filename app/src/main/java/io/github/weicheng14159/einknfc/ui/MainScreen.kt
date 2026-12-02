package io.github.weicheng14159.einknfc.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.weicheng14159.einknfc.FlashState
import io.github.weicheng14159.einknfc.epd.ReliableFlasher
import io.github.weicheng14159.einknfc.FrameState
import io.github.weicheng14159.einknfc.MainViewModel
import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.UiState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    nfcAvailable: Boolean,
    nfcEnabled: Boolean,
    openNfcSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }

    // Keep the screen awake while a write or upload is in progress.
    LocalView.current.keepScreenOn = state.flash is FlashState.Writing || state.flash is FlashState.Reconnecting || state.frame is FrameState.Busy

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("eFrame") },
                actions = { TextButton(onClick = { showSettings = true }) { Text("Settings") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutputChoice(state.settings.output) { output -> viewModel.update { it.copy(output = output) } }
            if (state.settings.output == Output.NFC) {
                when {
                    !nfcAvailable -> Banner("This phone has no NFC, so it can't update the display.", null, null)
                    !nfcEnabled -> Banner("NFC is turned off.", "Turn on", openNfcSettings)
                }
            }
            PreviewCard(state, viewModel)
            SourceChips(state.settings.source) { source -> viewModel.update { it.copy(source = source) } }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (state.settings.source) {
                        Source.COLLECTION -> CollectionPanel(state, viewModel)
                        Source.CALENDAR -> CalendarPanel(state, viewModel)
                        Source.PHOTO -> PhotoPanel(state, viewModel)
                        Source.BING -> DailyImagePanel(state, viewModel, Source.BING)
                        Source.NASA -> DailyImagePanel(state, viewModel, Source.NASA)
                        Source.NOTE -> NotePanel(state, viewModel)
                    }
                }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showSettings) SettingsSheet(state.settings, viewModel::update, state.frame, viewModel::checkFrame) { showSettings = false }
}

@Composable
private fun Banner(text: String, action: String?, onAction: (() -> Unit)?) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
            if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun OutputChoice(selected: Output, onSelect: (Output) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Output.entries.forEachIndexed { i, output ->
            SegmentedButton(
                selected = selected == output,
                onClick = { onSelect(output) },
                shape = SegmentedButtonDefaults.itemShape(i, Output.entries.size),
            ) { Text(output.label) }
        }
    }
}

/** What the panel will show, plus the send (Wi-Fi) or tap (NFC) status underneath. */
@Composable
private fun PreviewCard(state: UiState, viewModel: MainViewModel) {
    val s = state.settings
    val portrait = s.pageHeight > s.pageWidth
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .fillMaxWidth(if (portrait) 0.62f else 1f)
                    .aspectRatio(s.pageWidth / s.pageHeight.toFloat())
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) {
                val preview = state.preview
                if (preview != null) {
                    Image(
                        preview.asImageBitmap(),
                        contentDescription = "Display preview",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.Medium,
                    )
                } else if (!state.loading) {
                    Text(
                        emptyHint(state),
                        Modifier.padding(24.dp),
                        color = Color.DarkGray,
                        textAlign = TextAlign.Center,
                    )
                }
                if (state.loading) CircularProgressIndicator()
            }
            Spacer(Modifier.height(16.dp))
            if (s.output == Output.FRAME) FrameControls(state, viewModel) else FlashStatus(state.flash, hasPage = state.preview != null)
        }
    }
}

private fun emptyHint(state: UiState) = when (state.settings.source) {
    Source.COLLECTION -> "Import a folder of pictures below"
    Source.CALENDAR -> "Allow calendar access below to see your schedule"
    Source.PHOTO -> "Choose a photo below"
    Source.BING, Source.NASA -> "Load today's image below"
    Source.NOTE -> "Share a note from Google Keep, or type one below"
}

/** Status of the Wi-Fi frame plus the send / next buttons. */
@Composable
private fun FrameControls(state: UiState, vm: MainViewModel) {
    val busy = state.frame is FrameState.Busy
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (val f = state.frame) {
            FrameState.Idle -> {
                StatusTitle(if (state.preview != null) "Ready to send to the frame" else "Nothing to send yet")
                val url = state.settings.frameUrl
                StatusHint(if (url.isBlank()) "Set the frame's address in Settings" else url.removePrefix("https://").removePrefix("http://"))
            }
            is FrameState.Busy -> {
                StatusTitle(f.label)
                Spacer(Modifier.height(8.dp))
                if (f.total > 0) {
                    LinearProgressIndicator(progress = { f.done / f.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                    StatusHint("${f.done} of ${f.total}")
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            is FrameState.Done -> StatusTitle("✓ ${f.message}", MaterialTheme.colorScheme.primary)
            is FrameState.Failed -> {
                StatusTitle("Couldn't update the frame", MaterialTheme.colorScheme.error)
                StatusHint(f.reason)
            }
        }
        Spacer(Modifier.height(12.dp))
        val sendLabel = if (state.settings.source == Source.COLLECTION) "Send rotation to frame" else "Send to frame"
        PrimaryButton(sendLabel, enabled = !busy && state.preview != null, onClick = vm::sendToFrame)
        if (state.settings.source == Source.COLLECTION) {
            OutlinedButton(onClick = vm::frameNext, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Next picture on frame") }
        }
    }
}

@Composable
private fun FlashStatus(flash: FlashState, hasPage: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (flash) {
            FlashState.Waiting -> {
                StatusTitle(if (hasPage) "Ready — hold your phone against the display" else "Nothing to send yet")
                StatusHint("Rest the middle of the phone's back on the NFC mark and keep it still until it buzzes")
            }
            is FlashState.Writing -> {
                StatusTitle(if (flash.attempt > 1) "Reconnected — writing again, keep holding" else "Writing… keep holding still")
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { flash.percent / 100f }, modifier = Modifier.fillMaxWidth())
                StatusHint(if (flash.attempt > 1) "${flash.percent}% · attempt ${flash.attempt} of ${ReliableFlasher.MAX_ATTEMPTS}" else "${flash.percent}%")
            }
            is FlashState.Reconnecting -> {
                StatusTitle("Lost contact — put the phone back on the display", MaterialTheme.colorScheme.tertiary)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                StatusHint("It will start again by itself (attempt ${flash.nextAttempt} of ${ReliableFlasher.MAX_ATTEMPTS})")
            }
            is FlashState.Done -> {
                StatusTitle("✓ Display updated at ${flash.time}", MaterialTheme.colorScheme.primary)
                StatusHint("Tap again any time to refresh")
            }
            is FlashState.Failed -> {
                StatusTitle("Update failed", MaterialTheme.colorScheme.error)
                StatusHint(flash.reason)
            }
        }
    }
}

@Composable
private fun StatusTitle(text: String, color: Color = MaterialTheme.colorScheme.onSurface) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color, textAlign = TextAlign.Center)

@Composable
private fun StatusHint(text: String) =
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 4.dp),
    )

@Composable
private fun SourceChips(selected: Source, onSelect: (Source) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Source.entries.forEach { source ->
            FilterChip(
                selected = source == selected,
                onClick = { onSelect(source) },
                label = { Text(source.label, style = MaterialTheme.typography.labelLarge) },
            )
        }
    }
}

@Composable
internal fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(text) }

@Composable
internal fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
