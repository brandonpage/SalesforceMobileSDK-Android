package com.salesforce.androidsdk.auth.restore

import android.content.pm.ApplicationInfo
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.restorecredential.E2eeUnavailableException
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RestoreBoundaryTest {
    private fun response(bytes: ByteArray = SyntheticJson.fixture(), id: String = "AQID") =
        JSONObject().put("type", "public-key").put("rawId", id).put("clientExtensionResults",
            JSONObject().put("largeBlob", JSONObject().put("blob", ProbeJson.encode(bytes)))).toString()

    @Test fun gateRequiresBothDebuggableAndBooleanManifestOptin() {
        assertTrue(RestoreRuntime.enabled(ApplicationInfo.FLAG_DEBUGGABLE, true))
        for (value in listOf(null, false, "true", 1)) assertFalse(RestoreRuntime.enabled(ApplicationInfo.FLAG_DEBUGGABLE, value))
        assertFalse(RestoreRuntime.enabled(0, true))
    }

    @Test fun boundedJsonPreservesDomainAndMarkerButRejectsRealHostsAndTrailingContent() {
        val bytes = SyntheticJson.fixture()
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        val metadata = ProbeJson.inspect(bytes)
        assertEquals(json.getString("syntheticMyDomain"), metadata.syntheticMyDomain)
        assertEquals(json.getString("sourceMarker"), metadata.sourceMarker)
        assertFalse(bytes.contentEquals(SyntheticJson.fixture()))
        json.put("syntheticMyDomain", "https://login.salesforce.com")
        assertThrows(BoundaryViolation::class.java) { ProbeJson.inspect(json.toString().toByteArray()) }
        for (suffix in listOf("{}", "garbage", " true", "\u0000x")) {
            assertThrows(BoundaryViolation::class.java) { ProbeJson.parse(response() + suffix) }
            assertThrows(BoundaryViolation::class.java) { ProbeJson.inspect(bytes + suffix.toByteArray()) }
        }
        assertThrows(BoundaryViolation::class.java) { ProbeJson.inspect(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertThrows(BoundaryViolation::class.java) { ProbeJson.decodeBlob("A".repeat(21849)) }
        assertThrows(BoundaryViolation::class.java) { ProbeJson.parse(" ".repeat(131073)) }
        for (text in listOf("[]", "{}", "bad", "{\"type\":\"password\",\"rawId\":\"AQID\"}"))
            assertThrows(BoundaryViolation::class.java) { ProbeJson.parse(text) }
    }

    @Test fun sourceWriteSelectsOneCredentialAndDestinationReadIsUserless() {
        val read = JSONObject(ProbeJson.get())
        assertEquals(ProbeJson.RP, read.getString("rpId"))
        assertFalse(read.has("allowCredentials"))
        assertFalse(read.has("user"))
        val write = JSONObject(SyntheticJson.write(SyntheticJson.fixture(), "AQID"))
        assertEquals(1, write.getJSONArray("allowCredentials").length())
        assertEquals("AQID", write.getJSONArray("allowCredentials").getJSONObject(0).getString("id"))
        for (id in listOf("", "!", "A", "A".repeat(2049)))
            assertThrows(BoundaryViolation::class.java) { SyntheticJson.write(SyntheticJson.fixture(), id) }
    }

    @Test fun noCredentialProviderErrorTimeoutAndMetadataErrorRemainDistinctFromAuthBlocked() = runTest {
        val events = mutableListOf<Evidence>()
        assertEquals(Status.NO_CREDENTIAL, RestoreCoordinator(RestoreProvider { throw NoCredentialException() }, events::add).query(Trigger.BACKUP))
        assertEquals(Status.ERROR, RestoreCoordinator(RestoreProvider { throw IllegalStateException("private") }, events::add).query(Trigger.FOREGROUND))
        assertEquals(Status.TIMEOUT, RestoreCoordinator(RestoreProvider { awaitCancellation() }, events::add, 100).query(Trigger.BACKUP))
        assertEquals("CANCELLED", RestoreCoordinator(RestoreProvider {
            throw androidx.credentials.exceptions.GetCredentialCancellationException("private")
        }, events::add).query(Trigger.FOREGROUND).name)
        assertEquals("METADATA_ERROR", RestoreCoordinator(RestoreProvider { response("{}".toByteArray()) }, events::add).query(Trigger.FOREGROUND).name)
        assertFalse(events.toString().contains("private"))
    }

    @Test fun evidenceFailureDoesNotBecomeProviderErrorOrPersistResponse() = runTest {
        val events = mutableListOf<Evidence>()
        val coordinator = RestoreCoordinator(RestoreProvider { response() }, {
            if (it.status == Status.AUTH_BLOCKED) throw IOException("private")
            events.add(it)
        })
        assertEquals(Status.EVIDENCE_ERROR, coordinator.query(Trigger.FOREGROUND))
        assertEquals(Status.EVIDENCE_ERROR, events.last().status)
        assertFalse(events.toString().contains("private"))
        assertFalse(events.toString().contains("rawId"))
    }

    @Test fun mutationGateRejectsSuitesAndMismatchedArguments() {
        val selection = "com.salesforce.samples.headlessrestore.ProviderLifecycleTest#sourceEnroll"
        DebugGate.requireSelection(selection, "source", "I_UNDERSTAND_SYNTHETIC_CREATE", "sourceEnroll")
        for (bad in listOf(null, "", selection.substringBefore('#'), "$selection,other"))
            assertThrows(IllegalArgumentException::class.java) { DebugGate.requireSelection(bad, "source", "I_UNDERSTAND_SYNTHETIC_CREATE", "sourceEnroll") }
        assertThrows(IllegalArgumentException::class.java) { DebugGate.requireSelection(selection, "clear", "I_UNDERSTAND_SYNTHETIC_CREATE", "sourceEnroll") }
    }

    @Test fun sourceMarksBeforeCreateFallsBackOnlyOnE2eeAndRefusesRepeats() = runTest {
        val state = State()
        val clouds = mutableListOf<Boolean>()
        var saved = ByteArray(0)
        var first = true
        val provider = object : SyntheticProvider {
            override suspend fun get(request: String): String {
                if (first) { first = false; throw NoCredentialException() }
                val blob = JSONObject(request).getJSONObject("extensions").getJSONObject("largeBlob")
                if (blob.has("write")) {
                    saved = ProbeJson.decodeBlob(blob.getString("write"))
                    return JSONObject(response()).put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("written", true))).toString()
                }
                return response(saved)
            }
            override suspend fun create(request: String, cloud: Boolean): String {
                assertTrue(state.attempted)
                clouds.add(cloud)
                if (cloud) throw E2eeUnavailableException("synthetic")
                return JSONObject(response()).put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("supported", true))).toString()
            }
            override suspend fun clear() = Unit
        }
        val source = SourceEnrollment(provider, RestoreCoordinator(provider, {}), state)
        assertEquals(Status.SOURCE_VERIFIED, source.enroll(false))
        assertTrue(state.verified)
        assertEquals(listOf(true, false), clouds)
        assertEquals(Status.ERROR, source.enroll(false))
        assertEquals(2, clouds.size)
    }

    @Test fun sourcePreflightFailsClosedAndOtherCreateErrorsNeverFallback() = runTest {
        for (preflight in listOf("existing", "error", "timeout", "absent")) {
            val state = State()
            var creates = 0
            val provider = object : SyntheticProvider {
                override suspend fun get(request: String): String = when (preflight) {
                    "existing" -> "malformed existing response"
                    "error" -> throw IllegalStateException()
                    "timeout" -> awaitCancellation()
                    else -> throw NoCredentialException()
                }
                override suspend fun create(request: String, cloud: Boolean): String {
                    creates++
                    assertTrue(state.attempted)
                    assertTrue(cloud)
                    throw IllegalStateException()
                }
                override suspend fun clear() = Unit
            }
            val source = SourceEnrollment(provider, RestoreCoordinator(provider, {}, 100), state)
            source.enroll(false)
            assertEquals(if (preflight == "absent") 1 else 0, creates)
            assertEquals(preflight == "absent", state.attempted)
            assertFalse(state.verified)
        }
    }

    @Test fun sourceStopsOnUnsupportedWriteFailureCredentialMismatchOrChangedPayload() = runTest {
        for (failure in listOf("unsupported", "write", "write-id", "read-id", "read-bytes")) {
            val state = State()
            var saved = ByteArray(0)
            var gets = 0
            val provider = object : SyntheticProvider {
                override suspend fun create(request: String, cloud: Boolean): String = JSONObject(response())
                    .put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("supported", failure != "unsupported"))).toString()
                override suspend fun get(request: String): String {
                    if (gets++ == 0) throw NoCredentialException()
                    val extension = JSONObject(request).getJSONObject("extensions").getJSONObject("largeBlob")
                    return if (extension.has("write")) {
                        saved = ProbeJson.decodeBlob(extension.getString("write"))
                        JSONObject(response(id = if (failure == "write-id") "BAUG" else "AQID"))
                            .put("clientExtensionResults", JSONObject().put("largeBlob", JSONObject().put("written", failure != "write"))).toString()
                    } else response(if (failure == "read-bytes") SyntheticJson.fixture() else saved,
                        if (failure == "read-id") "BAUG" else "AQID")
                }
                override suspend fun clear() { fail("must never clear") }
            }
            val result = SourceEnrollment(provider, RestoreCoordinator(provider, {}), state).enroll(false)
            assertTrue(result == Status.ERROR || result == Status.METADATA_ERROR)
            assertFalse(state.verified)
        }
    }

    @Test fun sourceStateAndEvidenceExcludeRawAssertionsAndBackupContainsOnlyFixedSentinel() {
        val noBackup = java.nio.file.Files.createTempDirectory("restore-no-backup").toFile()
        val files = java.nio.file.Files.createTempDirectory("restore-files").toFile()
        try {
            val state = FileSourceState(noBackup, files)
            state.markAttempt(SyntheticJson.fixture())
            assertTrue(state.attempted)
            assertTrue(files.listFiles().orEmpty().isEmpty())
            state.markVerified()
            assertEquals(listOf("restore-sentinel.txt"), files.listFiles().orEmpty().map { it.name })
            assertEquals("synthetic app-data callback sentinel v1\n", java.io.File(files, "restore-sentinel.txt").readText())
            state.clearLocal()
            assertFalse(state.attempted)
        } finally { noBackup.deleteRecursively(); files.deleteRecursively() }
    }

    private class State : SourceState {
        override var attempted = false
        var verified = false
        override fun markAttempt(bytes: ByteArray) { attempted = true }
        override fun markVerified() { verified = true }
        override fun clearLocal() { attempted = false }
    }
}
