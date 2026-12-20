package com.mediahub.grabber

import com.mediahub.grabber.data.downloads.DownloadRepositories

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class QueueIsolationTest {
    private fun job(id: String) = Job(id = id, url = "https://example.com/$id", title = id,
        uploader = "", thumbnail = null, kind = Kind.VIDEO, qualityLabel = "Best", selector = "best")
    @After fun clear() = DownloadRepositories.queue.set(emptyList())
    @Test fun nextJobKeepsItsOwnProgressAfterFirstCompletes() {
        DownloadRepositories.queue.set(listOf(job("first")))
        assertEquals("first", DownloadRepositories.queue.claimNext(1)?.id)
        DownloadRepositories.queue.updateProgress("first", 41f, "4s", "1MB/s")
        DownloadRepositories.queue.update("first") { it.copy(status = JobStatus.DONE, progress = 100f) }
        DownloadRepositories.queue.add(job("second"))
        assertEquals("second", DownloadRepositories.queue.claimNext(1)?.id)
        DownloadRepositories.queue.updateProgress("second", 23f, "9s", "2MB/s")
        val jobs = DownloadRepositories.queue.jobs.value.associateBy { it.id }
        assertEquals(JobStatus.DONE, jobs.getValue("first").status)
        assertEquals(100f, jobs.getValue("first").progress, 0f)
        assertEquals(23f, jobs.getValue("second").progress, 0f)
    }
    @Test fun lateProgressCannotReviveCanceledOrFinishedJob() {
        DownloadRepositories.queue.set(listOf(job("a").copy(status = JobStatus.CANCELED)))
        DownloadRepositories.queue.updateProgress("a", 50f, "", "")
        assertEquals(JobStatus.CANCELED, DownloadRepositories.queue.jobs.value.single().status)
    }
    @Test fun concurrentAddsAreNotLost() {
        DownloadRepositories.queue.set(emptyList())
        val executor = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(200)
        repeat(200) { i -> executor.execute { try { DownloadRepositories.queue.add(job(i.toString())) } finally { done.countDown() } } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertEquals(200, DownloadRepositories.queue.jobs.value.map { it.id }.toSet().size)
    }
}
