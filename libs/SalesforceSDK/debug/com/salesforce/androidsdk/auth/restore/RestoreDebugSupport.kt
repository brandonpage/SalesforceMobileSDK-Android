package com.salesforce.androidsdk.auth.restore

import android.content.Context
import android.os.Bundle
import java.io.File
import org.json.JSONObject

/** Synthetic probe support. This entire surface is absent from the SDK release variant. */
object RestoreDebugSupport {
    fun status(context: Context): String? {
        check(RestoreRuntime.enabled(context))
        return RestoreRuntime.existingAttempt()?.result?.value?.status?.name
    }

    fun started(context: Context): Boolean {
        check(RestoreRuntime.enabled(context))
        return RestoreRuntime.existingAttempt()?.started == true
    }

    /** Observes existing work only; does not initialize a provider or start a query. */
    suspend fun awaitExisting(context: Context): String {
        check(RestoreRuntime.enabled(context))
        return checkNotNull(RestoreRuntime.existingAttempt()?.existing()) { "No restore query started" }.await().name
    }

    fun sourceStateAbsent(context: Context): Boolean {
        check(RestoreRuntime.enabled(context))
        return listOf("source-fixture.json", "source-attempted", "source-verified")
            .none { File(context.noBackupFilesDir, it).exists() }
    }

    /** Validates only nonsecret expectations; they are never used to construct provider requests. */
    suspend fun destinationGetOnly(context: Context, arguments: Bundle): String {
        requireSelection(context, arguments, "destinationGetOnly")
        val expected = DestinationExpectation(arguments.getString("expectedPayloadSha256"),
            arguments.getString("expectedDomainSha256"), arguments.getString("expectedCredentialSha256"),
            arguments.getString("expectedPayloadBytes")?.toIntOrNull())
        check(sourceStateAbsent(context)) { "Destination contains source state" }
        try {
            val shared = RestoreRuntime.attempt(context)
            val task = shared.start(Trigger.DESTINATION_TEST)
            check(task.await() == Status.AUTH_BLOCKED)
            check(shared.existing() === task) { "Destination query superseded" }
            val evidence = checkNotNull(shared.result.value?.evidence)
            expected.verify(evidence)
            // Correlate the returned query to its own durable snapshot, not a source/old run.
            val stored = JSONObject(File(context.noBackupFilesDir, "evidence/${evidence.runId}.json").readText())
            check(stored.getString("status") == Status.AUTH_BLOCKED.name)
            check(stored.getString("payloadSha256") == evidence.payloadSha256)
            check(stored.getString("domainSha256") == evidence.domainSha256)
            check(stored.getString("credentialSha256") == evidence.credentialSha256)
            check(stored.getInt("payloadBytes") == evidence.payloadBytes)
            return Status.AUTH_BLOCKED.name
        } finally {
            check(sourceStateAbsent(context)) { "Get-only destination created source state" }
        }
    }

    suspend fun query(context: Context, backup: Boolean = false): String {
        check(RestoreRuntime.enabled(context))
        return RestoreRuntime.attempt(context).start(if (backup) Trigger.BACKUP else Trigger.DESTINATION_TEST).await().name
    }

    fun cancel(context: Context) {
        check(RestoreRuntime.enabled(context))
        RestoreRuntime.attempt(context).cancel()
    }

    fun evidence(context: Context): List<String> {
        check(RestoreRuntime.enabled(context))
        return File(context.noBackupFilesDir, "evidence").listFiles()
            ?.filter { it.extension == "json" }?.map { it.readText() } ?: emptyList()
    }

    suspend fun enroll(context: Context, arguments: Bundle): String {
        requireSelection(context, arguments, "sourceEnroll")
        val replace = arguments.getString("replace")
        require(replace == null || replace == "I_AUTHORIZE_REPLACEMENT")
        return RestoreRuntime.attempt(context).mutate { source(context).enroll(replace != null) }.name
    }

    suspend fun clear(context: Context, arguments: Bundle): String {
        requireSelection(context, arguments, "clearSource")
        return RestoreRuntime.attempt(context).mutate { source(context).clear() }.name
    }

    private fun requireSelection(context: Context, args: Bundle, method: String) {
        check(RestoreRuntime.enabled(context))
        DebugGate.requireSelection(args.getString("class"), args.getString("operation"), args.getString("gate"), method)
    }

    private fun source(context: Context) = SourceEnrollment(DebugCredentialProvider(context),
        RestoreRuntime.coordinator(context), FileSourceState(context.noBackupFilesDir, context.filesDir))
}
