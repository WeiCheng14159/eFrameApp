package io.github.weicheng14159.einknfc

import android.content.Context
import io.github.weicheng14159.einknfc.collection.CollectionStore
import io.github.weicheng14159.einknfc.frame.FramePublisher
import io.github.weicheng14159.einknfc.render.PageBuilder
import io.github.weicheng14159.einknfc.source.CalendarRepository
import io.github.weicheng14159.einknfc.source.ImageCache
import java.io.File

/** App-wide objects shared by the screen and the background refresh. */
class EFrame private constructor(context: Context) {
    val images = ImageCache(context.filesDir)
    val collections = CollectionStore(File(context.filesDir, "collections"))
    val calendarRepo = CalendarRepository(context)
    val pages = PageBuilder(context, calendarRepo, images)
    val publisher = FramePublisher(pages, collections, File(context.cacheDir, "frames"))

    /**
     * Held for a whole send (publish + recording what was sent), by the screen and the background
     * refresh alike, so a refresh can never prune a rotation that is being sent at the same time.
     */
    val publishLock = Any()

    companion object {
        @Volatile private var instance: EFrame? = null

        fun from(context: Context): EFrame =
            instance ?: synchronized(this) { instance ?: EFrame(context.applicationContext).also { instance = it } }
    }
}
