package com.mediahub.grabber

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class QueueIsolationTest {
    private fun job(id: String) = Job(id = id, url = "https://example.com/$id", title = id,
        uploader = "", thumbnail = null, kind = Kind.VIDEO, qualityLabel = "Best", selector = "best")
    @After fun clear() = JobQueue.set(emptyList())
    @Test fun nextJobKeepsItsOwnProgressAfterFirstCompletes() {
        JobQueue.set(listOf(job("first")))
        assertEquals("first", JobQueue.claimNext(1)?.id)
        JobQueue.updateProgress("first", 41f, "4s", "1MB/s")
        JobQueue.update("first") { it.copy(status = JobStatus.DONE, progress = 100f) }
        JobQueue.add(job("second"))
        assertEquals("second", JobQueue.claimNext(1)?.id)
        JobQueue.updateProgress("second", 23f, "9s", "2MB/s")
        val jobs = JobQueue.jobs.value.associateBy { it.id }
        assertEquals(JobStatus.DONE, jobs.getValue("first").status)
        assertEquals(100f, jobs.getValue("first").progress, 0f)
        assertEquals(23f, jobs.getValue("second").progress, 0f)
    }
    @Test fun lateProgressCannotReviveCanceledOrFinishedJob() {
        JobQueue.set(listOf(job("a").copy(status = JobStatus.CANCELED)))
        JobQueue.updateProgress("a", 50f, "", "")
        assertEquals(JobStatus.CANCELED, JobQueue.jobs.value.single().status)
    }
    @Test fun concurrentAddsAreNotLost() {
        JobQueue.set(emptyList())
        val executor = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(200)
        repeat(200) { i -> executor.execute { try { JobQueue.add(job(i.toString())) } finally { done.countDown() } } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertEquals(200, JobQueue.jobs.value.map { it.id }.toSet().size)
    }
}
