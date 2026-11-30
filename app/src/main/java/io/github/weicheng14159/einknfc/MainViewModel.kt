package io.github.weicheng14159.einknfc

import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.nfc.Tag
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.format.DateFormat
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.weicheng14159.einknfc.epd.FrameEncoder
import io.github.weicheng14159.einknfc.epd.NfcFlasher
import io.github.weicheng14159.einknfc.image.Bitmaps
import io.github.weicheng14159.einknfc.render.CalendarRenderer
import io.github.weicheng14159.einknfc.render.NoteRenderer
import io.github.weicheng14159.einknfc.render.PhotoRenderer
import io.github.weicheng14159.einknfc.source.CalendarInfo
import io.github.weicheng14159.einknfc.source.CalendarRepository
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
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface FlashState {
    data object Waiting : FlashState
    data class Writing(val percent: Int) : FlashState
    data class Done(val time: String) : FlashState
    data class Failed(val reason: String) : FlashState
}

data class UiState(
    val settings: Settings,
    /** 1-bit page exactly as it will appear on the panel (before rotation). */
    val preview: Bitmap? = null,
    /** Settings the preview was built with; a tap rebuilds the page if they no longer match. */
    val previewFor: Settings? = null,
    val loading: Boolean = false,
    val flash: FlashState = FlashState.Waiting,
    val error: String? = null,
    val hasCalendarPermission: Boolean = false,
    val calendars: List<CalendarInfo> = emptyList(),
    /** Image sources that already have a picture loaded. */
    val loadedImages: Set<Source> = emptySet(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val calendarRepo = CalendarRepository(app)
    private val images = ConcurrentHashMap<Source, Pair<Bitmap, String>>()
    private val flashing = AtomicBoolean(false)
    private val lastSuccessAt = AtomicLong(0)
    @Volatile private var lastFlashed: Settings? = null
    private var renderJob: Job? = null // main thread only

    private val _state = MutableStateFlow(UiState(store.load()))
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val settings get() = _state.value.settings

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { listOf(Source.PHOTO, Source.BING, Source.NASA).forEach { restoreImage(it) } }
            _state.update { it.copy(loadedImages = images.keys.toSet()) }
            onPermissionsChanged()
        }
    }

    // ------------------------------------------------------------------ settings

    /** Main thread only. */
    fun update(transform: (Settings) -> Settings) {
        val old = settings
        val new = transform(old)
        if (new == old) return
        store.save(new)
        _state.update { it.copy(settings = new, error = null) }
        if (old.copy(nasaApiKey = new.nasaApiKey) != new) render()
    }

    fun onPermissionsChanged() {
        val granted = ContextCompat.checkSelfPermission(getApplication(), android.Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(hasCalendarPermission = granted) }
        viewModelScope.launch {
            val calendars = withContext(Dispatchers.IO) {
                if (granted) runCatching { calendarRepo.calendars() }.getOrDefault(emptyList()) else emptyList()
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
                withContext(Dispatchers.IO) {
                    val image = fetch()
                    val bitmap = Bitmaps.decode(image.bytes)
                    images[source] = bitmap to image.caption
                    saveImage(source, bitmap, image.caption)
                }
                _state.update { it.copy(loadedImages = images.keys.toSet()) }
                if (settings.source == source) render() else update { it.copy(source = source) }
            } catch (e: Exception) {
                Log.w(TAG, "Loading $source failed", e)
                _state.update { it.copy(loading = false, error = "Couldn't load image: ${e.message}") }
            }
        }
    }

    // ------------------------------------------------------------------ rendering

    /** Main thread only. A newer call cancels an older one, so a stale page is never published. */
    fun render() {
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            val s = settings
            _state.update { it.copy(loading = true) }
            val page = try {
                withContext(Dispatchers.Default) { buildPage(s) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Render failed", e)
                _state.update { it.copy(error = "Couldn't build page: ${e.message}") }
                null
            }
            _state.update { it.copy(preview = page, previewFor = s, loading = false) }
        }
    }

    /** Builds the 1-bit page for the current source, or null if there is nothing to show yet. */
    private fun buildPage(s: Settings): Bitmap? {
        val w = s.pageWidth
        val h = s.pageHeight
        val (page, isPhoto) = when (s.source) {
            Source.CALENDAR -> {
                if (!_state.value.hasCalendarPermission) return null
                val days = calendarRepo.agenda(LocalDate.now(), s.range.days, s.calendarIds, s.hideFinished)
                CalendarRenderer(DateFormat.is24HourFormat(getApplication())).render(days, w, h) to false
            }
            Source.NOTE -> {
                if (s.noteTitle.isBlank() && s.noteBody.isBlank()) return null
                NoteRenderer.render(s.noteTitle, s.noteBody, w, h) to false
            }
            Source.PHOTO, Source.BING, Source.NASA -> {
                val (bitmap, caption) = images[s.source] ?: return null
                PhotoRenderer.render(bitmap, w, h, s.cropPhotos, caption.takeIf { s.showCaption }) to true
            }
        }
        return Bitmaps.toMonochrome(page, dither = isPhoto, invert = s.invert)
    }

    // ------------------------------------------------------------------ NFC

    /** Called on an NFC binder thread when a tag comes into range. */
    fun onTagDiscovered(tag: Tag) {
        // The panel often drops off and re-appears as the refresh finishes; don't rewrite the
        // same page straight away. A changed page is written immediately.
        val recent = System.currentTimeMillis() - lastSuccessAt.get() < REFLASH_COOLDOWN_MS
        if (recent && lastFlashed == settings) return
        if (!flashing.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(flash = FlashState.Writing(0), error = null) }
                val current = _state.value
                val s = current.settings
                val refreshCalendar = s.source == Source.CALENDAR && s.refreshOnTap
                val page = if (!refreshCalendar && current.previewFor == s && current.preview != null) {
                    current.preview
                } else {
                    buildPage(s)?.also { fresh -> _state.update { it.copy(preview = fresh, previewFor = s) } }
                }
                if (page == null) {
                    fail("Nothing to show yet: pick a source first")
                    return@launch
                }
                val panel = Bitmaps.rotate(page, s.orientation.degrees)
                val frame = FrameEncoder.encode(s.model, Bitmaps.pixels(panel))
                NfcFlasher.flash(tag, s.model, frame) { p -> _state.update { it.copy(flash = FlashState.Writing(p)) } }
                val time = LocalTime.now().format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(getApplication())) "HH:mm" else "h:mm a"))
                lastFlashed = s
                lastSuccessAt.set(System.currentTimeMillis())
                _state.update { it.copy(flash = FlashState.Done(time)) }
                vibrate(success = true)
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

    private fun friendly(e: Exception): String = when {
        e is android.nfc.TagLostException -> "Connection lost. Hold the phone still against the display and try again."
        e.message.isNullOrBlank() -> e.javaClass.simpleName
        else -> e.message!!
    }

    private fun vibrate(success: Boolean) {
        val vibrator = getApplication<Application>().getSystemService(Vibrator::class.java) ?: return
        val effect = if (success) VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        else VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1)
        vibrator.vibrate(effect)
    }

    // ------------------------------------------------------------------ image cache on disk

    private fun imageFile(source: Source) = File(getApplication<Application>().filesDir, "${source.name.lowercase()}.jpg")
    private fun captionFile(source: Source) = File(getApplication<Application>().filesDir, "${source.name.lowercase()}.txt")

    private fun saveImage(source: Source, bitmap: Bitmap, caption: String) {
        imageFile(source).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        captionFile(source).writeText(caption)
    }

    private fun restoreImage(source: Source) {
        val file = imageFile(source)
        if (!file.exists()) return
        runCatching {
            if (images.containsKey(source)) return // a newer image was loaded meanwhile
            images[source] = Bitmaps.decode(file.readBytes()) to captionFile(source).takeIf { it.exists() }?.readText().orEmpty()
        }
    }

    private companion object {
        const val TAG = "EInkNfc"
        const val REFLASH_COOLDOWN_MS = 15_000L
    }
}
