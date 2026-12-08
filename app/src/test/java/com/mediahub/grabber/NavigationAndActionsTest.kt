package com.mediahub.grabber

import org.junit.Assert.*
import org.junit.Test

class NavigationAndActionsTest {
    private fun job(status: JobStatus) = Job(url="https://example.com/post", title="Title", uploader="", thumbnail=null,
        kind=Kind.IMAGE, qualityLabel="All photos", selector="photos-all", status=status)
    @Test fun retryIsExplicitAndPreservesThePlanAndIdentity() {
        val failed=job(JobStatus.FAILED).copy(error="Expired", bytes=12, progress=50f, finishedAt=100,
            playlistIndex=2, extraArgs=listOf("--foo" to "bar"), clipRange="1-5")
        val actual=QueueActions.apply(listOf(failed),setOf(failed.id),QueueAction.RETRY,200).single()
        assertEquals(failed.copy(status=JobStatus.QUEUED,error=null,finishedAt=0,progress=0f),actual)
    }
    @Test fun retryNeverRestartsDoneCanceledPausedOrRunning() {
        JobStatus.values().filter { it!=JobStatus.FAILED }.forEach { status ->
            val j=job(status)
            assertEquals(j,QueueActions.apply(listOf(j),setOf(j.id),QueueAction.RETRY,200).single())
        }
    }
    @Test fun staleAndUnknownSelectionsAreHarmless() {
        val j=job(JobStatus.FAILED)
        assertEquals(listOf(j),QueueActions.apply(listOf(j),setOf("missing"),QueueAction.RETRY,2))
    }
    @Test fun saveFailuresRetainPublishedFilesAndCheckpointOnRetry() {
        val j=job(JobStatus.FAILED).copy(savePending=true,pendingOutputs=listOf("a.jpg","b.jpg"),mediaUri="content://media/1",bytes=50)
        val a=QueueActions.apply(listOf(j),setOf(j.id),QueueAction.RETRY,2).single()
        assertTrue(a.savePending);assertEquals(j.pendingOutputs,a.pendingOutputs);assertEquals(j.mediaUri,a.mediaUri);assertEquals(50L,a.bytes)
    }
    @Test fun legacyPartialSaveWithoutUriAlsoUsesSaveRecovery() {
        val j=job(JobStatus.FAILED).copy(error="Saved 0 of 2 files; unsaved files remain in app storage")
        assertTrue(QueueActions.apply(listOf(j),setOf(j.id),QueueAction.RETRY,2).single().savePending)
    }
    @Test fun saveCheckpointPersistsAcrossProcessDeath() {
        val j=job(JobStatus.FAILED).copy(savePending=true,pendingOutputs=listOf("album/a.jpg","album/b.jpg"))
        val restored=JobPersistence.decode(JobPersistence.encode(listOf(j))).single()
        assertTrue(restored.savePending);assertEquals(j.pendingOutputs,restored.pendingOutputs)
    }
    @Test fun oldHistoryStillDecodes() {
        val j=JobPersistence.decode("""[{"id":"old","title":"Old","status":"FAILED","error":"Saved 0 of 3 files"}]""").single()
        assertTrue(j.savePending);assertTrue(j.pendingOutputs.isEmpty())
    }
    @Test fun removeHistoryCannotRemoveActiveWork() {
        val jobs=JobStatus.values().map { job(it) }
        val kept=QueueActions.apply(jobs,jobs.map { it.id }.toSet(),QueueAction.REMOVE_HISTORY,10)
        assertEquals(setOf(JobStatus.QUEUED,JobStatus.RUNNING,JobStatus.PAUSED),kept.map { it.status }.toSet())
    }
    @Test fun pauseAndResumeOnlyEligibleJobs() {
        val jobs=JobStatus.values().map { job(it) }; val ids=jobs.map { it.id }.toSet()
        val paused=QueueActions.apply(jobs,ids,QueueAction.PAUSE,1)
        assertEquals(3,paused.count { it.status==JobStatus.PAUSED })
        val resumed=QueueActions.apply(jobs,ids,QueueAction.RESUME,1)
        assertEquals(2,resumed.count { it.status==JobStatus.QUEUED })
    }
    @Test fun cancelLeavesFinishedJobsAlone() {
        val jobs=JobStatus.values().map { job(it) }
        val results=QueueActions.apply(jobs,jobs.map { it.id }.toSet(),QueueAction.CANCEL,42)
        jobs.zip(results).forEach { (old,new) -> if(old.isFinished) assertEquals(old,new) else {assertEquals(JobStatus.CANCELED,new.status);assertEquals(42L,new.finishedAt)} }
    }
    @Test fun selectionUsesStableIdsAndSelectVisibleReplacesScope() {
        val s=MediaSelection(listOf("one","two")); s.toggle("one");assertEquals(setOf("two"),s.ids)
        s.all(listOf("three","three"));assertEquals(setOf("three"),s.ids)
        s.retain(listOf("other"));assertTrue(s.ids.isEmpty())
        s.toggle("x");s.clear();assertTrue(s.ids.isEmpty())
    }
    @Test fun selectionSnapshotCannotMutateInternalSet() {
        val s=MediaSelection(listOf("a"));val snapshot=s.ids;s.toggle("b");assertEquals(setOf("a"),snapshot)
    }
    @Test fun navigationMatchesVisibleOrderAndDoesNotWrap() {
        assertEquals(1,TabNavigation.next(0,1));assertEquals(3,TabNavigation.next(1,1));assertEquals(2,TabNavigation.next(3,1))
        assertEquals(3,TabNavigation.next(2,-1));assertEquals(0,TabNavigation.next(0,-1));assertEquals(2,TabNavigation.next(2,1))
    }
    @Test fun shortVerticalAndDiagonalGesturesDoNotNavigate() {
        assertEquals(0,TabNavigation.swipe(60f,0f,1f,false))
        assertEquals(0,TabNavigation.swipe(80f,80f,1f,false))
        assertEquals(0,TabNavigation.swipe(80f,0f,2f,false))
    }
    @Test fun navigationSupportsRtl() {
        assertEquals(1,TabNavigation.swipe(-150f,10f,1f,false));assertEquals(-1,TabNavigation.swipe(-150f,10f,1f,true))
        assertEquals(-1,TabNavigation.swipe(150f,10f,1f,false))
    }
    private fun media(path: String) = SavedMedia("id","job","content://media/1","title","a.jpg","image/jpeg",10,1,sourcePath=path)
    @Test fun publicationMatchesExactPathNotAnotherAlbumsSameFilename() {
        val entries=listOf(media("first/a.jpg"))
        assertTrue(PublicationRecovery.published(entries,"first/a.jpg"))
        assertFalse(PublicationRecovery.published(entries,"second/a.jpg"))
    }
    @Test fun legacyCatalogHasFilenameFallback() {
        assertTrue(PublicationRecovery.published(listOf(media("")),"first/a.jpg"))
    }
    @Test fun catalogRecoveryKeySurvivesSerialization() {
        val entry=media("first/a.jpg")
        assertEquals(entry.sourcePath,CatalogRules.decode(CatalogRules.encode(listOf(entry))).single().sourcePath)
    }
}
