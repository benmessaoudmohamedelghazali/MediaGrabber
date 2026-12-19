package com.mediahub.grabber.data.repository

import android.content.Context
import android.util.AtomicFile
import com.mediahub.grabber.Job
import com.mediahub.grabber.JobPersistence
import com.mediahub.grabber.data.MediaGrabberDatabase
import com.mediahub.grabber.data.entity.toEntity
import com.mediahub.grabber.data.entity.toJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * Repository for download jobs. Handles Room persistence and transparent
 * migration from the legacy JSON format stored in history.json.
 */
class JobRepository(private val db: MediaGrabberDatabase, private val context: Context) {

    private val dao = db.jobDao()

    /** Observable stream of all jobs. */
    fun observeJobs(): Flow<List<Job>> =
        dao.observeAll().map { entities -> entities.map { it.toJob() } }

    /** One-shot snapshot of all jobs. */
    suspend fun getAllJobs(): List<Job> =
        dao.getAll().map { it.toJob() }

    suspend fun getJob(id: String): Job? =
        dao.getById(id)?.toJob()

    suspend fun upsert(job: Job) =
        dao.upsert(job.toEntity())

    suspend fun upsertAll(jobs: List<Job>) =
        dao.upsertAll(jobs.map { it.toEntity() })

    suspend fun delete(id: String) =
        dao.deleteById(id)

    suspend fun deleteFinished() =
        dao.deleteFinished()

    suspend fun count(): Int =
        dao.count()

    /**
     * Migrates jobs from legacy history.json file to Room.
     * Safe to call multiple times — skips if Room already has data.
     */
    suspend fun migrateIfNeeded() {
        if (dao.count() > 0) return  // already migrated

        val historyFile = File(context.filesDir, "history.json")
        if (!historyFile.exists()) return

        runCatching {
            val json = AtomicFile(historyFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            val jobs = JobPersistence.decode(json)
            if (jobs.isNotEmpty()) {
                dao.upsertAll(jobs.map { it.toEntity() })
            }
        }
    }
}
