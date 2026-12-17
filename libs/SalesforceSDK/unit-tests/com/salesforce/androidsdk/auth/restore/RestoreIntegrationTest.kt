package com.salesforce.androidsdk.auth.restore

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

@OptIn(ExperimentalCoroutinesApi::class)
class RestoreIntegrationTest {
    @Test fun recoveredMetadataIsAuthBlockedAndReturnedWithoutPersistence() = runTest {
        val payload = SyntheticJson.fixture()
        val expected = JSONObject(payload.toString(Charsets.UTF_8)).getString("syntheticMyDomain")
        val response = JSONObject().put("type", "public-key").put("rawId", "AQID")
            .put("clientExtensionResults", JSONObject().put("largeBlob",
                JSONObject().put("blob", ProbeJson.encode(payload)))).toString()
        val events = mutableListOf<Evidence>()
        val coordinator = RestoreCoordinator(RestoreProvider { response }, events::add)
        assertEquals(Status.AUTH_BLOCKED, coordinator.query(Trigger.BACKUP))
        assertEquals(expected, coordinator.result.value?.syntheticMyDomain)
        assertFalse(events.toString().contains(expected))
        assertNotNull(events.last().domainSha256)
    }

    @Test fun observerCancellationAndRecreationDoNotCancelOrRepeatProcessAttempt() = runTest {
        var calls = 0
        val release = CompletableDeferred<Unit>()
        val coordinator = RestoreCoordinator(RestoreProvider { calls++; release.await(); throw IllegalStateException() }, {})
        val attempt = SharedRestoreAttempt(backgroundScope, coordinator)
        val observer = async { attempt.start(Trigger.BACKUP).await() }
        runCurrent()
        observer.cancel()
        val next = attempt.start(Trigger.FOREGROUND)
        release.complete(Unit)
        assertEquals(Status.ERROR, next.await())
        assertSame(next, attempt.start(Trigger.FOREGROUND))
        assertEquals(1, calls)
    }

    @Test fun explicitCancellationIsObservableAndTerminal() = runTest {
        val coordinator = RestoreCoordinator(RestoreProvider { awaitCancellation() }, {})
        val attempt = SharedRestoreAttempt(backgroundScope, coordinator)
        attempt.start(Trigger.BACKUP)
        runCurrent()
        attempt.cancel()
        runCurrent()
        assertEquals(Status.CANCELLED, coordinator.result.value?.status)
        assertTrue(attempt.start(Trigger.FOREGROUND).isCancelled)
    }

    @Test fun cancellationBeforeDispatchStillPublishesTerminalResult() = runTest {
        val coordinator = RestoreCoordinator(RestoreProvider { error("must not run") }, {})
        val attempt = SharedRestoreAttempt(backgroundScope, coordinator)
        attempt.start(Trigger.FOREGROUND)
        attempt.cancel()
        runCurrent()
        assertEquals(Status.CANCELLED, coordinator.result.value?.status)
    }

    @Test fun terminalNoCredentialTimeoutAndErrorAreSharedWithoutAutomaticRetry() = runTest {
        for (outcome in listOf(Status.NO_CREDENTIAL, Status.TIMEOUT, Status.ERROR)) {
            var calls = 0
            val coordinator = RestoreCoordinator(RestoreProvider {
                calls++
                when (outcome) {
                    Status.NO_CREDENTIAL -> throw androidx.credentials.exceptions.NoCredentialException()
                    Status.TIMEOUT -> awaitCancellation()
                    else -> throw IllegalStateException()
                }
            }, {}, 100)
            val shared = SharedRestoreAttempt(backgroundScope, coordinator)
            val backup = shared.start(Trigger.BACKUP)
            val foreground = shared.start(Trigger.FOREGROUND)
            assertSame(backup, foreground)
            assertEquals(outcome, foreground.await())
            assertSame(backup, shared.start(Trigger.FOREGROUND))
            assertEquals(1, calls)
        }
    }
}
