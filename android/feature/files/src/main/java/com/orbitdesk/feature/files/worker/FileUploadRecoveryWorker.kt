package com.orbitdesk.feature.files.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.orbitdesk.core.database.OrbitDatabase
import com.orbitdesk.feature.files.engine.SecureFileSharingManager
import java.io.File

/**
 * WorkManager recovery worker that resumes interrupted private uploads once connectivity is restored
 * or after an Android process restart.
 */
class FileUploadRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val db = OrbitDatabase.create(applicationContext)
        return try {
            val manager = SecureFileSharingManager(
                fileDao = db.fileSharingDao(),
                collaborationDao = db.collaborationDao(),
                privateStorageRoot = File(applicationContext.filesDir, PRIVATE_FILES_DIR),
                auditEventDao = db.auditEventDao(),
            )
            manager.resumeInterruptedUploads()
            Result.success()
        } catch (_: Throwable) {
            Result.retry()
        } finally {
            db.close()
        }
    }

    companion object {
        const val PRIVATE_FILES_DIR: String = "orbit_shared_files"
        private const val UNIQUE_WORK_NAME = "orbitdesk_file_upload_recovery"

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<FileUploadRecoveryWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
