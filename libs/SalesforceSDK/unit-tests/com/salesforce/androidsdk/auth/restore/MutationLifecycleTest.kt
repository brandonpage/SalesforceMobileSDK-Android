package com.salesforce.androidsdk.auth.restore

import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MutationLifecycleTest {
    private fun response(): String = JSONObject().put("type", "public-key").put("rawId", "AQID")
        .put("clientExtensionResults", JSONObject().put("largeBlob",
            JSONObject().put("blob", ProbeJson.encode(SyntheticJson.fixture())))).toString()

    @Test fun queryEnrollQuerySupersedesCacheButResumeKeepsOriginalStartupResult() = runTest {
        var enrolled = false
        var gets = 0
        val coordinator = RestoreCoordinator(RestoreProvider { gets++; if (!enrolled) throw NoCredentialException(); response() }, {})
        val shared = SharedRestoreAttempt(backgroundScope, coordinator)
        val startup = shared.startStartup()
        assertEquals(Status.NO_CREDENTIAL, startup.await())
        shared.mutate { enrolled = true; coordinator.execute(Trigger.SOURCE_TEST) { Status.SOURCE_VERIFIED } }
        assertNull(shared.result.value)
        assertEquals(Status.AUTH_BLOCKED, shared.start(Trigger.DESTINATION_TEST).await())
        assertEquals(Status.AUTH_BLOCKED, shared.result.value?.status)
        assertSame(startup, shared.startStartup())
        assertEquals(Status.NO_CREDENTIAL, startup.await())
        assertEquals(2, gets)
    }

    @Test fun queryClearQueryCannotReturnOldRecoveryOrSourceStatus() = runTest {
        var enrolled = true
        val coordinator = RestoreCoordinator(RestoreProvider { if (!enrolled) throw NoCredentialException(); response() }, {})
        val shared = SharedRestoreAttempt(backgroundScope, coordinator)
        assertEquals(Status.AUTH_BLOCKED, shared.start(Trigger.DESTINATION_TEST).await())
        shared.mutate { enrolled = false; coordinator.execute(Trigger.CLEAR_TEST) { Status.CLEARED } }
        assertNull(shared.result.value)
        assertEquals(Status.NO_CREDENTIAL, shared.start(Trigger.DESTINATION_TEST).await())
        assertEquals(Status.NO_CREDENTIAL, shared.result.value?.status)
        assertEquals(Status.NO_CREDENTIAL, coordinator.result.value?.status)
    }

    @Test fun cancelThenClearOrEnrollWaitsForProviderTerminationWithoutInheritingCancellation() = runTest {
        for (operation in listOf(Status.CLEARED, Status.SOURCE_VERIFIED)) {
            val terminated = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            val coordinator = RestoreCoordinator(RestoreProvider {
                try { awaitCancellation() } finally {
                    withContext(NonCancellable) { releaseCleanup.await(); terminated.complete(Unit) }
                }
            }, {})
            val shared = SharedRestoreAttempt(backgroundScope, coordinator)
            shared.start(Trigger.FOREGROUND)
            runCurrent()
            shared.cancel()
            var mutated = false
            val mutation = async { shared.mutate { assertTrue(terminated.isCompleted); mutated = true; operation } }
            runCurrent()
            assertFalse(mutated)
            releaseCleanup.complete(Unit)
            assertEquals(operation, mutation.await())
            assertTrue(mutated)
            assertNull(shared.result.value)
        }
    }

    @Test fun cancellingMutationWaiterPropagatesWithoutCancellingProviderOrMutating() = runTest {
        val release = CompletableDeferred<Unit>()
        val coordinator = RestoreCoordinator(RestoreProvider { release.await(); throw NoCredentialException() }, {})
        val shared = SharedRestoreAttempt(backgroundScope, coordinator)
        val query = shared.start(Trigger.BACKUP)
        var mutated = false
        val mutation = async { shared.mutate { mutated = true; Status.CLEARED } }
        runCurrent()
        mutation.cancelAndJoin()
        assertFalse(mutated)
        assertFalse(query.isCancelled)
        release.complete(Unit)
        assertEquals(Status.NO_CREDENTIAL, query.await())
    }

    @Test fun observersNeverStartAnAttemptAndReattachWhileProviderIsSuspended() = runTest {
        var gets = 0
        val release = CompletableDeferred<Unit>()
        val shared = SharedRestoreAttempt(backgroundScope, RestoreCoordinator(RestoreProvider { gets++; release.await(); response() }, {}))
        assertFalse(shared.started)
        assertNull(shared.existing())
        assertNull(shared.result.value)
        assertEquals(0, gets)
        val startup = shared.startStartup()
        runCurrent()
        assertTrue(shared.started)
        assertSame(startup, shared.existing())
        assertSame(startup, shared.startStartup())
        release.complete(Unit)
        assertEquals(Status.AUTH_BLOCKED, shared.existing()?.await())
        assertEquals(1, gets)
    }

    @Test fun supersededQueryCannotPublishStaleResultWhileMutationWaits() = runTest {
        val releaseQuery = CompletableDeferred<Unit>()
        val releaseMutation = CompletableDeferred<Unit>()
        val shared = SharedRestoreAttempt(backgroundScope, RestoreCoordinator(RestoreProvider { releaseQuery.await(); response() }, {}))
        shared.start(Trigger.BACKUP)
        runCurrent()
        val mutation = async { shared.mutate { releaseMutation.await(); Status.CLEARED } }
        runCurrent()
        releaseQuery.complete(Unit)
        runCurrent()
        assertNull(shared.result.value)
        releaseMutation.complete(Unit)
        mutation.await()
        assertNull(shared.result.value)
    }

    @Test fun cancelledQueuedQueryCannotLetMutationOvertakeActiveProvider() = runTest {
        val releaseFirstMutation = CompletableDeferred<Unit>()
        val shared = SharedRestoreAttempt(backgroundScope, RestoreCoordinator(RestoreProvider { response() }, {}))
        val first = async { shared.mutate { releaseFirstMutation.await(); Status.CLEARED } }
        runCurrent()
        shared.start(Trigger.DESTINATION_TEST)
        shared.cancel() // Cancel before the queued coroutine's first dispatch.
        var nextRan = false
        val next = async { shared.mutate { nextRan = true; Status.SOURCE_VERIFIED } }
        runCurrent()
        assertFalse(nextRan)
        releaseFirstMutation.complete(Unit)
        first.await()
        assertEquals(Status.SOURCE_VERIFIED, next.await())
    }

    @Test fun cancelledQueryAllowsRealSourceEnrollmentAndClearWithoutProviderOverlap() = runTest {
        val state = object : SourceState {
            override var attempted = false
            override fun markAttempt(bytes: ByteArray) { attempted = true }
            override fun markVerified() = Unit
            override fun clearLocal() { attempted = false }
        }
        var block = true
        var blob: ByteArray? = null
        var active = false
        val provider = object : SyntheticProvider {
            override suspend fun get(request: String): String {
                check(!active)
                active = true
                try {
                    if (block) awaitCancellation()
                    val extension = JSONObject(request).getJSONObject("extensions").getJSONObject("largeBlob")
                    if (extension.has("write")) {
                        blob = ProbeJson.decodeBlob(extension.getString("write"))
                        return JSONObject().put("type", "public-key").put("rawId", "AQID")
                            .put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("written", true))).toString()
                    }
                    val saved = blob ?: throw NoCredentialException()
                    return JSONObject().put("type", "public-key").put("rawId", "AQID")
                        .put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("blob", ProbeJson.encode(saved)))).toString()
                } finally { active = false }
            }
            override suspend fun create(request: String, cloud: Boolean): String {
                check(!active)
                return JSONObject().put("type", "public-key").put("rawId", "AQID")
                    .put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("supported", true))).toString()
            }
            override suspend fun clear() { check(!active); blob = null }
        }
        val coordinator = RestoreCoordinator(provider, {})
        val source = SourceEnrollment(provider, coordinator, state)
        val shared = SharedRestoreAttempt(backgroundScope, coordinator)
        shared.start(Trigger.FOREGROUND)
        runCurrent()
        shared.cancel()
        block = false
        assertEquals(Status.SOURCE_VERIFIED, shared.mutate { source.enroll(false) })
        assertEquals(Status.AUTH_BLOCKED, shared.start(Trigger.DESTINATION_TEST).await())
        assertEquals(Status.CLEARED, shared.mutate { source.clear() })
        assertEquals(Status.NO_CREDENTIAL, shared.start(Trigger.DESTINATION_TEST).await())
        block = true
        shared.mutate { Status.CLEARED }
        shared.start(Trigger.DESTINATION_TEST)
        runCurrent()
        shared.cancel()
        assertEquals(Status.CLEARED, shared.mutate { source.clear() })
        assertFalse(state.attempted)
    }
}
