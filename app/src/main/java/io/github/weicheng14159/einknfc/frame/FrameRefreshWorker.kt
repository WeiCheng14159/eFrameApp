package io.github.weicheng14159.einknfc.frame

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.weicheng14159.einknfc.EFrame
import io.github.weicheng14159.einknfc.Output
import io.github.weicheng14159.einknfc.Settings
import io.github.weicheng14159.einknfc.SettingsStore
import io.github.weicheng14159.einknfc.Source
import io.github.weicheng14159.einknfc.source.DailyImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Keeps time-dependent pages on the frame current while the app is closed: re-draws the calendar and
 * fetches the new picture of the day, then pushes the frame. An unchanged page has the same id, so
 * nothing is uploaded and the panel isn't refreshed.
 */
class FrameRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = SettingsStore(applicationContext)
        val s = store.load()
        if (!FrameRefresh.wanted(s)) return@withContext Result.success()
        val app = EFrame.from(applicationContext)
        try {
            refreshDailyImage(app, s)
            val result = app.publisher.publish(s, FrameClient(s.frameUrl, s.frameToken))
            store.save(result.applyTo(store.load()))
            Log.i(TAG, "Frame refreshed (${result.uploaded} new frame(s))")
            Result.success()
        } catch (e: FrameException) {
            Log.w(TAG, "Frame refresh failed", e)
            // Network trouble is worth retrying; an auth or server error won't fix itself.
            if (e.status == null) Result.retry() else Result.failure()
        } catch (e: Exception) {
            Log.w(TAG, "Frame refresh failed", e)
            Result.retry()
        }
    }

    private fun refreshDailyImage(app: EFrame, s: Settings) {
        val fetch = when (s.source) {
            Source.BING -> { -> DailyImages.bing() }
            Source.NASA -> { -> DailyImages.nasaApod(s.nasaApiKey) }
            else -> return
        }
        val age = System.currentTimeMillis() - (app.images[s.source]?.savedAt ?: 0L)
        if (age > DAILY_IMAGE_MAX_AGE_MS) app.images.put(s.source, fetch())
    }

    private companion object {
        const val TAG = "EFrameRefresh"
        val DAILY_IMAGE_MAX_AGE_MS = TimeUnit.HOURS.toMillis(6)
    }
}

/** Schedules or cancels [FrameRefreshWorker] to match the settings. */
object FrameRefresh {
    private const val WORK_NAME = "frame-refresh"
    private val REFRESHED_SOURCES = setOf(Source.CALENDAR, Source.BING, Source.NASA)

    fun wanted(s: Settings): Boolean =
        s.autoRefresh && s.output == Output.FRAME && s.source in REFRESHED_SOURCES && s.frameToken.isNotBlank()

    fun schedule(context: Context, s: Settings) {
        val work = WorkManager.getInstance(context)
        if (!wanted(s)) {
            work.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<FrameRefreshWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
