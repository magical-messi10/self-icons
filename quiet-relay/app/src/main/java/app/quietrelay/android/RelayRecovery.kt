package app.quietrelay.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** No wake locks or notification access requests. Android decides when maintenance can run. */
internal object RelayHealth {
    const val jobId = 3203
    fun sync(context: Context, active: Boolean): Boolean = runCatching {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val pending = scheduler.getPendingJob(jobId)
        if (!active) {
            if (pending != null) scheduler.cancel(jobId)
            false
        } else if (pending != null) true
        else {
            val job = JobInfo.Builder(jobId, ComponentName(context, RelayHealthJob::class.java))
                .setPeriodic(maxOf(15 * 60_000L, JobInfo.getMinPeriodMillis()))
                .build()
            scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
        }
    }.getOrDefault(false)
}

class RelayRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            (context.applicationContext as QuietRelayApp).relay.checkListener()
        }
    }
}

class RelayHealthJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        (application as QuietRelayApp).relay.checkListener()
        return false
    }
    override fun onStopJob(params: JobParameters?) = false
}
