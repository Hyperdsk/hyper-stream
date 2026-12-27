package com.lagradost.cloudstream4.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.lagradost.cloudstream4.desktop.Platform
import com.lagradost.cloudstream4.desktop.WatchNext
import com.lagradost.cloudstream4.desktop.shows.ShowTracker

/** Notifications for new episodes. Tapping one opens the show. */
class EpisodeAlerts(private val context: Context) : ShowTracker.Notifier {
    override fun notify(title: String, text: String, apiName: String, url: String) {
        // A TV doesn't show notifications; Up Next on its home screen has the episode
        if (Platform.isTv) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "New episodes", NotificationManager.IMPORTANCE_DEFAULT))
        val id = (apiName + url).hashCode()
        val open = Intent(Intent.ACTION_VIEW, WatchNext.titleLink(apiName, url, title), context, MainActivity::class.java)
        manager.notify(
            CHANNEL, id,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build(),
        )
    }

    companion object {
        private const val CHANNEL = "new-episodes"
        private const val JOB = 2001

        /** A look every few hours while the app is closed. Android keeps it until it's changed. */
        fun schedule(context: Context) {
            if (Platform.isTv) return
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB) != null) return
            runCatching { scheduler.schedule(JobInfo.Builder(JOB, ComponentName(context, EpisodeAlertsJob::class.java)).setPeriodic(4 * 60 * 60 * 1000L).build()) }
        }
    }
}

/** Runs with the app closed. Extensions need the app's screen, so this goes by the release dates already known. */
class EpisodeAlertsJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            runCatching { ShowTracker.tellReleased() }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
