package com.youplayer.kr.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.util.concurrent.Executors

/**
 * 앱이 꺼져 있거나 백그라운드에 있을 때도 주기적으로(1시간마다, 네트워크 연결 시)
 * 최신 GitHub 릴리즈를 확인해 새 업데이트가 있으면 상태바 알림을 띄워주는 JobService.
 */
class UpdateCheckJobService : JobService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        executor.execute {
            try {
                val release = AppUpdateManager.fetchLatestRelease()
                if (release != null && AppUpdateManager.isNewerThanCurrent(applicationContext, release)) {
                    AppUpdateManager.showUpdateAvailableNotification(applicationContext, release)
                } else {
                    AppUpdateManager.cancelUpdateNotification(applicationContext)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Background update check skipped: ${e.message}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        executor.shutdownNow()
        return true
    }

    companion object {
        private const val TAG = "UpdateCheckJobService"
        private const val JOB_ID = 3027
        private const val CHECK_INTERVAL_MS = 60 * 60 * 1000L

        fun schedulePeriodicCheck(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return

            val job = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, UpdateCheckJobService::class.java)
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(CHECK_INTERVAL_MS)
                .setPersisted(false)
                .build()

            scheduler.schedule(job)
        }
    }
}
