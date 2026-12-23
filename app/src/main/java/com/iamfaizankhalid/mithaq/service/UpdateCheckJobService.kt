package com.iamfaizankhalid.mithaq.service

import android.app.job.JobParameters
import android.app.job.JobService
import com.iamfaizankhalid.mithaq.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Runs the persisted hourly Mithaq release check in the background. */
class UpdateCheckJobService : JobService() {
    private var work: Job? = null
    private var scope: CoroutineScope? = null
    private var stopped: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work?.cancel()
        scope?.cancel()
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val wasStopped = AtomicBoolean(false)
        scope = jobScope
        stopped = wasStopped
        work = jobScope.launch {
            try {
                if (params.jobId == UpdateManager.REMINDER_JOB_ID) {
                    UpdateManager.runInstallReminder(applicationContext)
                } else {
                    UpdateManager.runPeriodicCheck(applicationContext)
                }
            } finally {
                if (!wasStopped.get()) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped?.set(true)
        work?.cancel()
        scope?.cancel()
        work = null
        scope = null
        return true
    }

    override fun onDestroy() {
        stopped?.set(true)
        work?.cancel()
        scope?.cancel()
        super.onDestroy()
    }
}
