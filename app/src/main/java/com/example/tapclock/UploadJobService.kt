package com.example.tapclock

import android.app.job.JobParameters
import android.app.job.JobService

class UploadJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext
        Thread({
            try {
                UploadManager.doUpload(app)
            } catch (e: Exception) {
                // 忽略
            } finally {
                jobFinished(params, false)
            }
        }, "genglou-upload").start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}
