package com.salesforce.androidsdk.auth.restore

import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun interface RestoreProvider {
    suspend fun get(request: String): String
}

internal enum class Trigger { FOREGROUND, BACKUP, DESTINATION_TEST, SOURCE_TEST, CLEAR_TEST }
internal enum class Status { RUNNING, AUTH_BLOCKED, NO_CREDENTIAL, METADATA_ERROR, ERROR, EVIDENCE_ERROR, TIMEOUT, CANCELLED, COALESCED, SOURCE_VERIFIED, CLEARED }
internal data class Evidence(
    val runId: String, val elapsedMs: Long, val status: Status,
    val errorClass: String? = null, val cloudEnabled: Boolean? = null, val realAuth: String = "BLOCKED",
    val trigger: Trigger = Trigger.FOREGROUND, val stage: Stage = Stage.OWNERSHIP,
    val timestampMs: Long = System.currentTimeMillis(), val credentialSha256: String? = null,
    val payloadSha256: String? = null, val payloadBytes: Int? = null,
    val domainSha256: String? = null,
)
internal enum class Stage { OWNERSHIP, PREFLIGHT, FIXTURE, CREATE, CLOUD_FALLBACK, SUPPORT, WRITE, READ, VALIDATE, CLEAR, FINISHED }

internal class RestoreCoordinator(
    private val provider: RestoreProvider,
    private val record: (Evidence) -> Unit,
    private val timeoutMs: Long = 8000,
) {
    private val ownership = Mutex()
    private val mutableResult = MutableStateFlow<RestoreResult?>(null)
    val result = mutableResult.asStateFlow()
    fun cancelled() { mutableResult.value = RestoreResult(Status.CANCELLED) }
    private class RecorderFailure(val failure: Exception) : Exception()

    internal class Run(private val trigger: Trigger, private val record: (Evidence) -> Unit) {
        private val id = UUID.randomUUID().toString()
        private val start = System.nanoTime()
        var stage = Stage.OWNERSHIP
        var cloud: Boolean? = null
        var credentialHash: String? = null
        var payloadHash: String? = null
        var payloadBytes: Int? = null
        var metadata: ParsedMetadata? = null
        var evidence: Evidence? = null
        fun at(value: Stage) { stage = value; emit(Status.RUNNING) }
        fun emit(status: Status, error: Exception? = null) {
            val evidence = Evidence(id, (System.nanoTime() - start) / 1_000_000, status,
                error?.javaClass?.simpleName?.takeIf { it.matches(Regex("[A-Za-z0-9_$]{1,100}")) }
                    ?: if (error != null) "Exception" else null,
                cloud, trigger = trigger, stage = stage, credentialSha256 = credentialHash,
                payloadSha256 = payloadHash, payloadBytes = payloadBytes,
                domainSha256 = metadata?.let { ProbeJson.hash(it.syntheticMyDomain.toByteArray()) })
            this.evidence = evidence
            try {
                record(evidence)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw RecorderFailure(e)
            }
        }
        fun inspect(response: String) {
            val json = ProbeJson.parse(response)
            val bytes = ProbeJson.blob(json)
            metadata = ProbeJson.inspect(bytes)
            credentialHash = ProbeJson.credentialHash(json)
            payloadHash = ProbeJson.hash(bytes)
            payloadBytes = bytes.size
        }
    }

    internal suspend fun execute(trigger: Trigger, operation: suspend (Run) -> Status): Status {
        coroutineContext.ensureActive()
        val run = Run(trigger, record)
        var acquired = false
        try {
            var providerError: Exception? = null
            val result = try {
                withTimeoutOrNull(timeoutMs) {
                    // There is no waiting queue: lifecycle triggers never outlive their caller waiting for ownership.
                    if (!ownership.tryLock()) return@withTimeoutOrNull Status.COALESCED
                    acquired = true
                    run.at(Stage.OWNERSHIP)
                    operation(run)
                } ?: Status.TIMEOUT
            } catch (e: RecorderFailure) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoCredentialException) {
                providerError = e
                Status.NO_CREDENTIAL
            } catch (e: GetCredentialCancellationException) {
                providerError = e
                Status.CANCELLED
            } catch (e: BoundaryViolation) {
                providerError = e
                Status.METADATA_ERROR
            } catch (e: Exception) {
                providerError = e
                Status.ERROR
            }
            run.emit(result, providerError)
            if (result != Status.COALESCED) mutableResult.value = RestoreResult(result, run.metadata?.syntheticMyDomain, run.evidence)
            return result
        } catch (e: RecorderFailure) {
            // Exactly one best-effort diagnostic attempt; never feed recorder failures back into provider handling.
            try { run.emit(Status.EVIDENCE_ERROR, e.failure) } catch (_: RecorderFailure) { /* Storage unavailable. */ }
            mutableResult.value = RestoreResult(Status.EVIDENCE_ERROR)
            return Status.EVIDENCE_ERROR
        } catch (e: CancellationException) {
            mutableResult.value = RestoreResult(Status.CANCELLED)
            // A diagnostic storage failure must never replace structured cancellation.
            try { run.emit(Status.CANCELLED, e) } catch (_: Exception) { /* Best effort evidence only. */ }
            throw e
        } finally {
            if (acquired) ownership.unlock()
        }
    }

    suspend fun query(trigger: Trigger): Status = execute(trigger) { run ->
        run.at(Stage.READ)
        val response = provider.get(ProbeJson.get())
        run.at(Stage.VALIDATE)
        run.inspect(response)
        Status.AUTH_BLOCKED
    }
}

internal class RestoreResult(val status: Status, val syntheticMyDomain: String? = null, val evidence: Evidence? = null)

@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
internal class SharedRestoreAttempt(private val scope: CoroutineScope, private val coordinator: RestoreCoordinator) {
    private var attempt: Deferred<Status>? = null
    private var startup: Deferred<Status>? = null
    private var tail: Job? = null
    private var generation = 0L
    private val mutableResult = MutableStateFlow<RestoreResult?>(null)
    val result = mutableResult.asStateFlow()
    val started: Boolean @Synchronized get() = attempt != null

    @Synchronized fun existing(): Deferred<Status>? = attempt

    // Ordinary resumes always reattach to the original startup, even after debug mutation.
    @Synchronized fun startStartup(): Deferred<Status> = startup ?: start(Trigger.FOREGROUND).also { startup = it }

    @Synchronized fun start(trigger: Trigger): Deferred<Status> {
        attempt?.let { return it }
        val predecessor = tail
        val queryGeneration = generation
        // Atomic entry guarantees the predecessor barrier runs even if cancelled before dispatch.
        val task = scope.async(start = CoroutineStart.ATOMIC) {
            try {
                predecessor?.join()
                coroutineContext.ensureActive()
                coordinator.query(trigger).also {
                    synchronized(this@SharedRestoreAttempt) {
                        if (generation == queryGeneration) mutableResult.value = coordinator.result.value
                    }
                }
            } finally {
                // A cancelled queued task must not let its successors overtake its predecessor.
                withContext(NonCancellable) { predecessor?.join() }
            }
        }
        attempt = task
        tail = task
        task.invokeOnCompletion {
            synchronized(this) {
                if (task.isCancelled && attempt === task) {
                    coordinator.cancelled()
                    mutableResult.value = RestoreResult(Status.CANCELLED)
                }
            }
        }
        return task
    }

    suspend fun mutate(operation: suspend () -> Status): Status {
        coroutineContext.ensureActive()
        val task = synchronized(this) {
            val predecessor = tail
            // Only explicitly gated mutations supersede the destination cache.
            attempt = null
            generation++
            mutableResult.value = null
            scope.async(start = CoroutineStart.ATOMIC) {
                try {
                    predecessor?.join()
                    coroutineContext.ensureActive()
                    operation()
                } finally {
                    withContext(NonCancellable) { predecessor?.join() }
                }
            }.also { tail = it }
        }
        return try { task.await() } catch (e: CancellationException) {
            task.cancel()
            throw e
        }
    }

    @Synchronized fun cancel() { attempt?.cancel() }
}
