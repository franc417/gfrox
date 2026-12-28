package com.gfrox.mpesa

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/** Checks for a new build in the background, so updates arrive without opening the app. */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // The back-online check doesn't queue another if GitHub still can't be reached; the hourly one covers that.
        Updater.check(applicationContext, retryWhenOnline = params.jobId != ONLINE) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val PERIODIC = 1
        private const val SOON = 2
        private const val ONLINE = 3
        private const val SOON_DELAY = 60_000L
        private const val EVERY = 60 * 60 * 1000L

        /** Background updates are a convenience: a phone that refuses the job must not take the app down. */
        fun schedule(ctx: Context) {
            runCatching {
                val jobs = ctx.getSystemService(JobScheduler::class.java)
                // Also replaces the six-hourly job that earlier builds set up.
                if (jobs.getPendingJob(PERIODIC)?.intervalMillis != EVERY) {
                    jobs.schedule(job(ctx, PERIODIC).setPeriodic(EVERY).setPersisted(true).build())
                }
            }.onFailure { Log.w("gfrox", "update job not scheduled", it) }
        }

        /** A check that couldn't reach GitHub runs again as soon as there's a connection. */
        fun whenOnline(ctx: Context) {
            runCatching {
                ctx.getSystemService(JobScheduler::class.java)
                    .schedule(job(ctx, ONLINE).setMinimumLatency(SOON_DELAY).build())
            }.onFailure { Log.w("gfrox", "update job not scheduled", it) }
        }

        /** A downloaded update waits for the app to be closed; this installs it shortly afterwards. */
        fun soon(ctx: Context) {
            runCatching {
                ctx.getSystemService(JobScheduler::class.java)
                    .schedule(job(ctx, SOON).setMinimumLatency(SOON_DELAY).setOverrideDeadline(SOON_DELAY * 5).build())
            }.onFailure { Log.w("gfrox", "update job not scheduled", it) }
        }

        private fun job(ctx: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(ctx, UpdateJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
    }
}

/** Says when an automatic update has gone in, so it never happens unnoticed. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        UpdateJob.schedule(context)
        Notifier.note(context, "M-PESA Report updated", "Now on build ${Updater.currentBuild(context)}.")
    }
}
