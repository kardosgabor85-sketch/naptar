package hu.kardos.naptar

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.provider.CalendarContract

/** Frissíti a widgetet, amikor a naptár tartalma megváltozik (pl. szinkron után). */
class CalendarChangeJob : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        WeekWidgetProvider.updateAll(applicationContext)
        Info.updateAsync(applicationContext)
        schedule(applicationContext)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val JOB_ID = 4242

        fun schedule(c: Context) {
            try {
                val js = c.getSystemService(JobScheduler::class.java) ?: return
                val job = JobInfo.Builder(JOB_ID, ComponentName(c, CalendarChangeJob::class.java))
                    .addTriggerContentUri(
                        JobInfo.TriggerContentUri(
                            CalendarContract.CONTENT_URI,
                            JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS
                        )
                    )
                    .setTriggerContentUpdateDelay(3000)
                    .setTriggerContentMaxDelay(15000)
                    .build()
                js.schedule(job)
            } catch (e: Exception) {
            }
        }
    }
}
