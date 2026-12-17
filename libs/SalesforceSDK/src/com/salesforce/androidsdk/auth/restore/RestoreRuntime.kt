package com.salesforce.androidsdk.auth.restore

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

internal object RestoreRuntime {
    private var instance: RestoreCoordinator? = null
    private var shared: SharedRestoreAttempt? = null
    private val foregroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    const val OPT_IN = "com.salesforce.androidsdk.DEBUG_SYNTHETIC_RESTORE"
    fun enabled(context: Context): Boolean = try {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        enabled(info.flags, info.metaData?.getBoolean(OPT_IN, false))
    } catch (_: Exception) { false }

    fun enabled(flags: Int, optIn: Any?): Boolean =
        flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 && optIn == true

    fun suppressAutomaticLogin(context: Context): Boolean {
        if (!enabled(context)) return false
        attempt(context).startStartup()
        // Every terminal outcome remains blocked, including no credential and cancellation.
        return true
    }

    @Synchronized fun attempt(context: Context): SharedRestoreAttempt {
        return shared ?: SharedRestoreAttempt(foregroundScope, coordinator(context)).also { shared = it }
    }

    @Synchronized fun existingAttempt(): SharedRestoreAttempt? = shared

    // Backup restore may use a restricted base Application rather than an app subclass.
    @Synchronized fun coordinator(context: Context): RestoreCoordinator {
        val operationContext = context.applicationContext ?: context
        return instance ?: RestoreCoordinator(CredentialProvider(operationContext), EvidenceStore(operationContext)::record)
            .also { instance = it }
    }
}

internal class EvidenceStore(context: Context) {
    private val directory by lazy { File(context.noBackupFilesDir, "evidence") }

    fun record(evidence: Evidence) = synchronized(WRITE_LOCK) {
        check(directory.isDirectory || directory.mkdirs())
        val json = JSONObject().put("runId", evidence.runId).put("timestampMs", evidence.timestampMs)
            .put("elapsedMs", evidence.elapsedMs).put("trigger", evidence.trigger.name)
            .put("stage", evidence.stage.name).put("status", evidence.status.name)
            .put("realSalesforceAuth", evidence.realAuth)
            .put("errorClass", evidence.errorClass ?: JSONObject.NULL)
            .put("cloudEnabled", evidence.cloudEnabled ?: JSONObject.NULL)
            .put("credentialSha256", evidence.credentialSha256 ?: JSONObject.NULL)
            .put("payloadSha256", evidence.payloadSha256 ?: JSONObject.NULL)
            .put("payloadBytes", evidence.payloadBytes ?: JSONObject.NULL)
            .put("domainSha256", evidence.domainSha256 ?: JSONObject.NULL)
        val file = AtomicFile(File(directory, "${evidence.runId}.json"))
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        // Bound retained evidence; only sanitized per-run snapshots are stored.
        directory.listFiles()?.filter { it.extension == "json" }?.sortedByDescending { it.lastModified() }
            ?.drop(32)?.forEach { check(it.delete()) }
    }

    companion object { private val WRITE_LOCK = Any() }
}
