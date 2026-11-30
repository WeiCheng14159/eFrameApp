package io.github.weicheng14159.einknfc

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.nfc.Tag
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.format.DateFormat
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.weicheng14159.einknfc.collection.CollectionStore
import io.github.weicheng14159.einknfc.collection.FolderImport
import io.github.weicheng14159.einknfc.epd.FlashEvent
import io.github.weicheng14159.einknfc.epd.FlashException
import io.github.weicheng14159.einknfc.epd.FrameEncoder
import io.github.weicheng14159.einknfc.epd.NfcFlasher
import io.github.weicheng14159.einknfc.frame.FrameClient
import io.github.weicheng14159.einknfc.frame.FrameRefresh
import io.github.weicheng14159.einknfc.frame.FrameStatus
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.source.CalendarInfo
import io.github.weicheng14159.einknfc.source.DailyImage
import io.github.weicheng14159.einknfc.source.DailyImages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

sealed interface FlashState {
    data object Waiting : FlashState
    /** [attempt] > 1 means the link dropped and the write started over. */
    data class Writing(val percent: Int, val attempt: Int = 1) : FlashState
    /** The link dropped; waiting for the display to come back before writing again. */
    data class Reconnecting(val nextAttempt: Int) : FlashState
    data class Done(val time: String) : FlashState
    data class Failed(val reason: String) : FlashState
}

/** Progress of talking to the Wi-Fi frame. */
sealed interface FrameState {
    data object Idle : FrameState
    data class Busy(val label: String, val done: Int = 0, val total: Int = 0) : FrameState
    data class Done(val message: String) : FrameState
    data class Failed(val reason: String) : FrameState
}

data class CollectionSummary(val name: String, val count: Int)

/** What a preview was drawn from; a write rebuilds the page if this no longer matches. */
data class PreviewKey(val settings: Settings, val image: String?)

data class UiState(
    val settings: Settings,
    /** 1-bit page exactly as it will appear on the panel (before rotation). */
    val preview: Bitmap? = null,
    val previewFor: PreviewKey? = null,
    val loading: Boolean = false,
    val flash: FlashState = FlashState.Waiting,
    val frame: FrameState = FrameState.Idle,
    val frameStatus: FrameStatus? = null,
    val error: String? = null,
    val hasCalendarPermission: Boolean = false,
    val calendars: List<CalendarInfo> = emptyList(),
    /** Image sources that already have a picture loaded. */
    val loadedImages: Set<Source> = emptySet(),
    val collections: List<CollectionSummary> = emptyList(),
    /** Position of the previewed picture in the collection rotation. */
    val collectionIndex: Int = 0,
    val rotationSize: Int = 0,
    val importing: Int? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val eframe = EFrame.from(app)
    private val store = SettingsStore(app)
    private val flashing = AtomicBoolean(false)
    private val lastSuccessAt = AtomicLong(0)
    /** The newest tag Android has handed us; a running write reconnects to it after a drop. */
    private val currentTag = AtomicReference<Tag?>(null)
    @Volatile private var lastFlashed: PreviewKey? = null
    private var renderJob: Job? = null // main thread only
    private var frameJob: Job? = null // main thread only

    private val _state = MutableStateFlow(UiState(store.load()))
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val settings get() = _state.value.settings

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { eframe.images.loaded() }
            _state.update { it.copy(loadedImages = loaded) }
            refreshCollections()
            onPermissionsChanged()
        }
        scheduleRefresh()
    }

    // ------------------------------------------------------------------ settings

    /** Main thread only. */
    fun update(transform: (Settings) -> Settings) {
        val old = settings
        val new = transform(old)
        if (new == old) return
        store.save(new)
        _state.update { it.copy(settings = new, error = null) }
        if (old.collections != new.collections) refreshCollections() else if (old.pageKey() != new.pageKey()) render()
        // The refresh follows what was last sent; only the switch and the connection details matter here.
        if (old.autoRefresh != new.autoRefresh || old.frameToken != new.frameToken || old.frameUrl != new.frameUrl) scheduleRefresh()
    }

    private fun scheduleRefresh(sent: Settings? = null) {
        // Scheduling must never take the screen down (e.g. WorkManager not initialised in tests).
        runCatching {
            if (sent != null) FrameRefresh.recordSent(getApplication(), sent) else FrameRefresh.schedule(getApplication())
        }.onFailure { Log.w(TAG, "Couldn't schedule refresh", it) }
    }

    fun onPermissionsChanged() {
        val granted = eframe.pages.hasCalendarPermission()
        _state.update { it.copy(hasCalendarPermission = granted) }
        viewModelScope.launch {
            val calendars = withContext(Dispatchers.IO) {
                if (granted) runCatching { eframe.calendarRepo.calendars() }.getOrDefault(emptyList()) else emptyList()
            }
            _state.update { it.copy(calendars = calendars) }
            render()
        }
    }

    // ------------------------------------------------------------------ sources

    fun pickPhoto(uri: Uri) = loadImage(Source.PHOTO) {
        DailyImage(getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes() }, "")
    }

    fun loadBing() = loadImage(Source.BING) { DailyImages.bing() }

    fun loadNasa() = loadImage(Source.NASA) { DailyImages.nasaApod(settings.nasaApiKey) }

    fun setNote(title: String, body: String) = update { it.copy(source = Source.NOTE, noteTitle = title, noteBody = body) }

    private fun loadImage(source: Source, fetch: () -> DailyImage) {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { eframe.images.put(source, fetch()) }
                _state.update { it.copy(loadedImages = it.loadedImages + source) }
                if (settings.source == source) render() else update { it.copy(source = source) }
            } catch (e: Exception) {
                Log.w(TAG, "Loading $source failed", e)
                _state.update { it.copy(loading = false, error = "Couldn't load image: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------------ collections

    /** Copies every picture in a picked folder into a new (or existing) collection named after it. */
    fun importFolder(treeUri: Uri) = import { context ->
        val name = FolderImport.folderName(context, treeUri)
        val count = FolderImport.importTree(context, eframe.collections, treeUri, name) { n ->
            _state.update { it.copy(importing = n) }
        }
        name to "Imported $count pictures into “$name”"
    }

    fun importPhotos(uris: List<Uri>, collection: String) = import { context ->
        val count = FolderImport.importFiles(context, eframe.collections, uris, collection)
        CollectionStore.safeName(collection) to "Added $count pictures to “$collection”"
    }

    /** [work] returns the collection it filled and a message. */
    private fun import(work: (Application) -> Pair<String, String>) {
        _state.update { it.copy(importing = 0, error = null) }
        viewModelScope.launch {
            val done = try {
                withContext(Dispatchers.IO) { work(getApplication()) }
            } catch (e: Exception) {
                Log.w(TAG, "Import failed", e)
                _state.update { it.copy(error = "Import failed: ${e.message}") }
                null
            }
            _state.update { it.copy(importing = null, frame = done?.let { (_, message) -> FrameState.Done(message) } ?: it.frame) }
            // A new collection joins an explicit selection, so importing never leaves it out of the rotation.
            update { s ->
                val chosen = done?.first?.let { name -> if (s.collections.isEmpty()) s.collections else s.collections + name } ?: s.collections
                s.copy(source = Source.COLLECTION, collections = chosen)
            }
            refreshCollections()
        }
    }

    fun deleteCollection(name: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { eframe.collections.delete(name) }
            // Deleting the only chosen collection falls back to all remaining ones (an empty choice).
            if (name in settings.collections) update { it.copy(collections = it.collections - name) } else refreshCollections()
        }
    }

    /** Includes or leaves out collection [name]. Leaving out every collection isn't allowed. */
    fun toggleCollection(name: String, on: Boolean) {
        val all = _state.value.collections.map { it.name }.toSet()
        val current = settings.collections.ifEmpty { all }
        val next = if (on) current + name else current - name
        if (next.isEmpty()) return
        update { it.copy(collections = if (next.containsAll(all)) emptySet() else next) }
    }

    /** Pages through the rotation in the preview. */
    fun stepCollection(delta: Int) {
        val size = _state.value.rotationSize
        if (size == 0) return
        _state.update { it.copy(collectionIndex = Math.floorMod(it.collectionIndex + delta, size)) }
        render()
    }

    private fun refreshCollections() {
        viewModelScope.launch {
            val (summaries, size) = withContext(Dispatchers.IO) {
                eframe.collections.list().map { CollectionSummary(it.name, it.images.size) } to rotation().size
            }
            _state.update { it.copy(collections = summaries, rotationSize = size, collectionIndex = if (size == 0) 0 else it.collectionIndex % size) }
            render()
        }
    }

    private fun rotation(s: Settings = settings): List<File> = eframe.collections.rotation(s.collections)

    private fun currentImage(s: Settings, index: Int): File? =
        if (s.source != Source.COLLECTION) null else rotation(s).let { if (it.isEmpty()) null else it[index % it.size] }

    // ------------------------------------------------------------------ rendering

    /** Main thread only. A newer call cancels an older one, so a stale page is never published. */
    fun render() {
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val s = settings
            val index = _state.value.collectionIndex
            _state.update { it.copy(loading = true) }
            var key: PreviewKey? = null
            val page = try {
                withContext(Dispatchers.Default) {
                    val image = currentImage(s, index)
                    key = PreviewKey(s.pageKey(), image?.path)
                    eframe.pages.build(s, s.output, image)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Render failed", e)
                _state.update { it.copy(error = "Couldn't build page: ${e.message}") }
                null
            }
            _state.update { it.copy(preview = page, previewFor = key, loading = false) }
        }
    }

    // ------------------------------------------------------------------ Wi-Fi frame

    private fun client(s: Settings): FrameClient? {
        if (s.frameToken.isBlank()) {
            _state.update { it.copy(frame = FrameState.Failed("Add the frame's access token in Settings first.")) }
            return null
        }
        return runCatching { FrameClient(s.frameUrl, s.frameToken) }.getOrElse { e ->
            _state.update { it.copy(frame = FrameState.Failed(e.message ?: "Bad frame address")) }
            null
        }
    }

    /** Sends the selected source to the frame: a collection as a rotation, anything else as one page. */
    fun sendToFrame() = frameCall("Connecting…") { s, api ->
        val result = synchronized(eframe.publishLock) {
            eframe.publisher.publish(s, api) { done, total ->
                if (total > 0) _state.update { it.copy(frame = FrameState.Busy("Uploading pictures", done, total)) }
            }.also { scheduleRefresh(sent = it.applyTo(s)) }
        }
        withContext(Dispatchers.Main) { update(result::applyTo) }
        val what = if (result.frames == 1) "1 page" else "${result.frames} pictures, changing every ${rotationLabel(s.rotationMinutes)}"
        val skipped = if (result.skipped > 0) " (${result.skipped} unreadable pictures left out)" else ""
        result.status to "Sent $what at ${now()}$skipped"
    }

    fun frameNext() = frameCall("Next picture…") { _, api -> api.next() to "Showing the next picture" }

    fun checkFrame() = frameCall("Connecting…") { _, api ->
        val status = api.status()
        withContext(Dispatchers.Main) { update { it.copy(frameWidth = status.width, frameHeight = status.height) } }
        status to "Connected: ${status.panel} ${status.width}×${status.height}, ${status.frameCount} frames stored"
    }

    private fun frameCall(label: String, call: suspend (Settings, FrameClient) -> Pair<FrameStatus, String>) {
        if (frameJob?.isActive == true) return
        val s = settings
        val api = client(s) ?: return
        _state.update { it.copy(frame = FrameState.Busy(label), error = null) }
        frameJob = viewModelScope.launch {
            try {
                val (status, message) = withContext(Dispatchers.IO) { call(s, api) }
                val warning = status.lastError?.let { " (panel reported: $it)" }.orEmpty()
                _state.update { it.copy(frame = FrameState.Done(message + warning), frameStatus = status) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Frame call failed", e)
                _state.update { it.copy(frame = FrameState.Failed(e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    // ------------------------------------------------------------------ NFC

    /** Called on an NFC binder thread when a tag comes into range. Always writes with the NFC panel settings. */
    fun onTagDiscovered(tag: Tag) {
        currentTag.set(tag)
        val s = settings
        val index = _state.value.collectionIndex
        val image = currentImage(s, index)
        val key = PreviewKey(s.pageKey(), image?.path)
        // The panel often drops off and re-appears as the refresh finishes; don't rewrite the
        // same page straight away. A changed page is written immediately - except in a collection,
        // where every write moves on to the next picture and would otherwise loop while held.
        val recent = System.currentTimeMillis() - lastSuccessAt.get() < REFLASH_COOLDOWN_MS
        if (recent && (lastFlashed == key || s.source == Source.COLLECTION)) return
        if (!flashing.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(flash = FlashState.Writing(0), error = null) }
                val current = _state.value
                val refreshCalendar = s.source == Source.CALENDAR && s.refreshOnTap
                val reuse = s.output == Output.NFC && !refreshCalendar && current.previewFor == key && current.preview != null
                val page = if (reuse) current.preview else eframe.pages.build(s, Output.NFC, image)
                if (page == null) {
                    fail("Nothing to show yet: pick a source first")
                    return@launch
                }
                val panel = Bitmaps.rotate(page, s.orientation.degrees)
                val frame = FrameEncoder.encode(s.model, Bitmaps.pixels(panel))
                try {
                    NfcFlasher.flash(currentTag::get, s.model, frame, onEvent = ::onFlashEvent)
                } catch (e: IOException) {
                    Log.w(TAG, "Flash failed", e)
                    if (e is FlashException && e.afterRefresh) {
                        // The panel is probably drawing this page and will re-appear when done;
                        // the cooldown stops that from starting a second full write.
                        lastFlashed = key
                        lastSuccessAt.set(System.currentTimeMillis())
                    }
                    fail(friendlyFlash(e))
                    return@launch
                }
                lastFlashed = key
                lastSuccessAt.set(System.currentTimeMillis())
                _state.update { it.copy(flash = FlashState.Done(now())) }
                vibrate(success = true)
                // Each tap of a collection shows the next picture.
                if (s.source == Source.COLLECTION) withContext(Dispatchers.Main) { stepCollection(1) }
            } catch (e: Exception) {
                Log.w(TAG, "Flash failed", e)
                fail(friendly(e))
            } finally {
                flashing.set(false)
            }
        }
    }

    private fun fail(reason: String) {
        _state.update { it.copy(flash = FlashState.Failed(reason)) }
        vibrate(success = false)
    }

    private fun onFlashEvent(event: FlashEvent) {
        val flash = when (event) {
            is FlashEvent.Progress -> FlashState.Writing(event.percent, event.attempt)
            is FlashEvent.Retrying -> {
                Log.w(TAG, "NFC attempt ${event.failedAttempt} broke at ${event.percent}%; retrying", event.cause)
                FlashState.Reconnecting(event.failedAttempt + 1)
            }
        }
        _state.update { it.copy(flash = flash) }
    }

    private fun friendlyFlash(e: IOException): String = when {
        e is FlashException -> e.message.orEmpty()
        else -> "Lost contact with the display. Rest the phone flat on the NFC mark, keep it still, and tap again."
    }

    private fun friendly(e: Exception): String = when {
        e.message.isNullOrBlank() -> e.javaClass.simpleName
        else -> e.message!!
    }

    private fun vibrate(success: Boolean) {
        val vibrator = getApplication<Application>().getSystemService(Vibrator::class.java) ?: return
        val effect = if (success) VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        else VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1)
        vibrator.vibrate(effect)
    }

    private fun now(): String =
        LocalTime.now().format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(getApplication())) "HH:mm" else "h:mm a"))

    private companion object {
        const val TAG = "EFrame"
        const val REFLASH_COOLDOWN_MS = 15_000L
    }
}

/** "5 min", "1 h", "1 day". */
fun rotationLabel(minutes: Int): String = when {
    minutes % 1440 == 0 -> if (minutes == 1440) "1 day" else "${minutes / 1440} days"
    minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "$minutes min"
}
