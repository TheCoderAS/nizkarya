package com.nizkarya.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.nizkarya.app.widget.WidgetRefresh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Boot is a bad place to be holding a receiver open. */
private const val BOOT_REDRAW_TIMEOUT_MS = 5_000L

/**
 * Android drops every pending alarm on reboot, and again when the app is
 * replaced by an update. Both used to leave reminders silently dead until the
 * app happened to be opened. This rebuilds them.
 *
 * The rebuild needs a Firestore read, which is far too slow for onReceive, so
 * it hands off to a worker and returns immediately.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val app = context.applicationContext
                WorkManager.getInstance(app).enqueue(
                    OneTimeWorkRequestBuilder<ReminderSyncWorker>().build()
                )
                ReminderScheduler.enqueuePeriodicSync(app)

                // A launcher redraws a widget at boot from the views it kept
                // from last time, and those were built against the resource
                // ids of whichever build was installed when it cached them.
                // After an update those ids have moved, the inflate fails, and
                // the host puts up its own error card until something hands it
                // fresh views. Nothing did promptly: the worker above gets
                // there in the end, but it goes to the server first. This
                // sends them now, off the local cache, so the error is gone
                // by the time the home screen is looked at.
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                    try {
                        withTimeoutOrNull(BOOT_REDRAW_TIMEOUT_MS) {
                            WidgetRefresh.refreshAll(app)
                        }
                    } catch (e: Exception) {
                        // Boot is not a place to surface anything.
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
