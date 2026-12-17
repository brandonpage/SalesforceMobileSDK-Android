package com.salesforce.androidsdk.auth.restore

import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.restorecredential.E2eeUnavailableException

internal interface SourceState {
    val attempted: Boolean
    fun markAttempt(bytes: ByteArray)
    fun markVerified()
    fun clearLocal()
}

internal class SourceEnrollment(
    private val provider: SyntheticProvider,
    private val coordinator: RestoreCoordinator,
    private val state: SourceState,
) {
    suspend fun enroll(replace: Boolean): Status = coordinator.execute(Trigger.SOURCE_TEST) { run ->
        run.at(Stage.PREFLIGHT)
        if (!replace) {
            check(!state.attempted)
            // A missing local marker is not evidence that a transferred provider credential is absent.
            val exists = try { provider.get(ProbeJson.get()); true } catch (_: NoCredentialException) { false }
            check(!exists)
        }
        run.at(Stage.FIXTURE)
        val fixture = SyntheticJson.fixture()
        state.markAttempt(fixture)
        run.at(Stage.CREATE)
        val request = SyntheticJson.create()
        run.cloud = true
        val registration = try { provider.create(request, true) } catch (_: E2eeUnavailableException) {
            run.cloud = false
            run.at(Stage.CLOUD_FALLBACK)
            provider.create(request, false)
        }
        run.at(Stage.SUPPORT)
        val created = ProbeJson.parse(registration)
        ProbeJson.requireFlag(created, "supported")
        val id = ProbeJson.credentialHash(created)
        run.credentialHash = id
        run.at(Stage.WRITE)
        val written = ProbeJson.parse(provider.get(SyntheticJson.write(fixture, created.getString("rawId"))))
        ProbeJson.requireFlag(written, "written")
        check(ProbeJson.credentialHash(written) == id)
        run.at(Stage.READ)
        val read = provider.get(ProbeJson.get())
        val json = ProbeJson.parse(read)
        check(ProbeJson.credentialHash(json) == id)
        check(ProbeJson.blob(json).contentEquals(fixture))
        run.at(Stage.VALIDATE)
        run.inspect(read)
        state.markVerified()
        Status.SOURCE_VERIFIED
    }

    suspend fun clear(): Status = coordinator.execute(Trigger.CLEAR_TEST) { run ->
        run.at(Stage.CLEAR)
        provider.clear()
        state.clearLocal()
        Status.CLEARED
    }
}

internal interface SyntheticProvider : RestoreProvider {
    suspend fun create(request: String, cloud: Boolean): String
    suspend fun clear()
}

internal object DebugGate {
    fun requireSelection(selection: String?, operation: String?, gate: String?, method: String) {
        val expected = when (method) {
            "sourceEnroll" -> "source" to "I_UNDERSTAND_SYNTHETIC_CREATE"
            "destinationGetOnly" -> "destination" to "GET_ONLY"
            "clearSource" -> "clear" to "I_AUTHORIZE_SYNTHETIC_CLEAR"
            else -> throw IllegalArgumentException()
        }
        require(selection == "com.salesforce.samples.headlessrestore.ProviderLifecycleTest#$method")
        require(operation == expected.first && gate == expected.second)
    }
}
