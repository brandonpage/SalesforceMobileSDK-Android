package com.salesforce.androidsdk.auth.restore

import android.content.Context
import android.os.Bundle
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class DebugBridgeTest {
    @Test fun statusStartedAndAwaitExistingNeverInitializeOrTriggerProvider() = runTest {
        val context = mockk<Context>()
        mockkObject(RestoreRuntime)
        try {
            every { RestoreRuntime.enabled(context) } returns true
            every { RestoreRuntime.existingAttempt() } returns null
            assertFalse(RestoreDebugSupport.started(context))
            assertNull(RestoreDebugSupport.status(context))
            try { RestoreDebugSupport.awaitExisting(context); fail("must reject missing attempt") }
            catch (_: IllegalStateException) { }
            verify(exactly = 0) { RestoreRuntime.attempt(any()) }
            verify(exactly = 0) { RestoreRuntime.coordinator(any()) }
        } finally { unmockkObject(RestoreRuntime) }
    }

    @Test fun destinationRequiresIndependentEvidenceAndAbsentSourceMarkersBeforeProviderRead() = runTest {
        val context = mockk<Context>()
        val directory = java.nio.file.Files.createTempDirectory("restore-destination").toFile()
        every { context.noBackupFilesDir } returns directory
        val bytes = SyntheticJson.fixture()
        val payload = ProbeJson.hash(bytes)
        val domain = ProbeJson.hash(ProbeJson.inspect(bytes).syntheticMyDomain.toByteArray())
        val credential = ProbeJson.hash(byteArrayOf(1, 2, 3))
        val args = Bundle().apply {
            putString("class", "com.salesforce.samples.headlessrestore.ProviderLifecycleTest#destinationGetOnly")
            putString("operation", "destination")
            putString("gate", "GET_ONLY")
            putString("expectedPayloadSha256", payload)
            putString("expectedDomainSha256", domain)
            putString("expectedCredentialSha256", credential)
            putString("expectedPayloadBytes", bytes.size.toString())
        }
        var gets = 0
        var createMarkerOnRead = false
        val provider = RestoreProvider { request ->
            gets++
            assertFalse(request.contains(payload))
            assertFalse(request.contains(domain))
            assertFalse(request.contains(credential))
            assertFalse(JSONObject(request).has("allowCredentials"))
            if (createMarkerOnRead) File(directory, "source-verified").writeText("marker")
            JSONObject().put("type", "public-key").put("rawId", "AQID")
                .put("clientExtensionResults", JSONObject().put("largeBlob",
                    JSONObject().put("blob", ProbeJson.encode(bytes)))).toString()
        }
        val shared = SharedRestoreAttempt(backgroundScope, RestoreCoordinator(provider, EvidenceStore(context)::record))
        mockkObject(RestoreRuntime)
        try {
            every { RestoreRuntime.enabled(context) } returns true
            every { RestoreRuntime.attempt(context) } returns shared
            every { RestoreRuntime.existingAttempt() } returns shared
            for (key in listOf("expectedPayloadSha256", "expectedDomainSha256", "expectedCredentialSha256", "expectedPayloadBytes")) {
                val missing = Bundle(args).apply { remove(key) }
                try { RestoreDebugSupport.destinationGetOnly(context, missing); fail("must require $key") }
                catch (_: IllegalArgumentException) { }
            }
            assertEquals(0, gets)
            for (marker in listOf("source-fixture.json", "source-attempted", "source-verified")) {
                val file = File(directory, marker).apply { writeText("marker") }
                try { RestoreDebugSupport.destinationGetOnly(context, args); fail("source state accepted") }
                catch (_: IllegalStateException) { }
                file.delete()
            }
            assertEquals(0, gets)
            assertEquals("AUTH_BLOCKED", RestoreDebugSupport.destinationGetOnly(context, args))
            assertEquals("AUTH_BLOCKED", RestoreDebugSupport.status(context))
            assertTrue(RestoreDebugSupport.sourceStateAbsent(context))
            val mismatch = Bundle(args).apply { putString("expectedPayloadSha256", "0".repeat(64)) }
            try { RestoreDebugSupport.destinationGetOnly(context, mismatch); fail("mismatch accepted") }
            catch (_: IllegalStateException) { }
            // A marker appearing during retrieval must also fail the after-check.
            shared.mutate { Status.CLEARED }
            createMarkerOnRead = true
            try { RestoreDebugSupport.destinationGetOnly(context, args); fail("post-read marker accepted") }
            catch (_: IllegalStateException) { }
            assertEquals(2, gets)
        } finally { unmockkObject(RestoreRuntime); directory.deleteRecursively() }
    }
}
