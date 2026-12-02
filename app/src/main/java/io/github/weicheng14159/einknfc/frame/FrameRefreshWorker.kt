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
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Keeps a time-dependent page on the frame current while the app is closed. It redraws exactly what
 * was last *sent* (not whatever is selected on screen): the calendar, or the new picture of the day.
 * An unchanged page keeps its id, so nothing is uploaded and the panel isn't refreshed.
 */
class FrameRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = EFrame.from(applicationContext)
        synchronized(app.publishLock) { refresh(app) }
    }

    /** Runs under [EFrame.publishLock]; re-reads the snapshot so a send that just finished wins. */
    private fun refresh(app: EFrame): Result {
        val sent = FrameRefresh.sentSettings(applicationContext) ?: return Result.success()
        if (!FrameRefresh.wanted(sent)) return Result.success()
        if (sent.source == Source.CALENDAR && !app.pages.hasCalendarPermission()) {
            Log.w(TAG, "Calendar permission was revoked; not refreshing")
            return Result.failure()
        }
        try {
            refreshDailyImage(app, sent)
        } catch (e: IOException) {
            Log.w(TAG, "Picture of the day unavailable; will retry", e)
            return Result.retry()
        }
        return try {
            val result = app.publisher.publish(sent, FrameClient(sent.frameUrl, sent.frameToken))
            SettingsStore(applicationContext, SettingsStore.SENT_FILE).save(result.applyTo(sent))
            Log.i(TAG, "Frame refreshed (${result.uploaded} new frame(s))")
            Result.success()
        } catch (e: FrameException) {
            Log.w(TAG, "Frame refresh failed", e)
            if (e.transient) Result.retry() else Result.failure()
        } catch (e: Exception) {
            Log.w(TAG, "Frame refresh failed", e)
            Result.failure()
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

/** Remembers what was last sent to the frame and schedules or cancels [FrameRefreshWorker] for it. */
object FrameRefresh {
    private const val WORK_NAME = "frame-refresh"
    private val REFRESHED_SOURCES = setOf(Source.CALENDAR, Source.BING, Source.NASA)

    fun wanted(sent: Settings): Boolean =
        sent.autoRefresh && sent.output == Output.FRAME && sent.source in REFRESHED_SOURCES &&
            sent.frameUrl.isNotBlank() && sent.frameToken.isNotBlank()

    /**
     * What was last sent, with today's connection details and auto-refresh switch from the live
     * settings. Null if nothing has been sent yet.
     */
    fun sentSettings(context: Context): Settings? {
        val sentStore = SettingsStore(context, SettingsStore.SENT_FILE)
        if (!sentStore.exists()) return null
        val live = SettingsStore(context).load()
        return sentStore.load().copy(frameUrl = live.frameUrl, frameToken = live.frameToken, autoRefresh = live.autoRefresh)
    }

    /** Records a successful send and (re)schedules the refresh for it. */
    fun recordSent(context: Context, sent: Settings) {
        SettingsStore(context, SettingsStore.SENT_FILE).save(sent)
        schedule(context)
    }

    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        val sent = sentSettings(context)
        if (sent == null || !wanted(sent)) {
            work.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<FrameRefreshWorker>(1, TimeUnit.HOURS)
            .setInitialDelay(1, TimeUnit.HOURS) // the page was just sent
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
