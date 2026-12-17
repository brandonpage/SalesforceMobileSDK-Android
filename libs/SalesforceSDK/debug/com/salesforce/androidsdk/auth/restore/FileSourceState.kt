package com.salesforce.androidsdk.auth.restore

import java.io.File

internal class FileSourceState(private val noBackup: File, private val files: File) : SourceState {
    private val marker = File(noBackup, "source-attempted")
    private val fixture = File(noBackup, "source-fixture.json")
    private val verified = File(noBackup, "source-verified")
    private val sentinel = File(files, "restore-sentinel.txt")
    override val attempted: Boolean get() = marker.exists() || fixture.exists() || verified.exists()
    override fun markAttempt(bytes: ByteArray) {
        // Mark before invoking create so interruption cannot silently reenroll next time.
        marker.writeText("synthetic enrollment attempted")
        fixture.writeBytes(bytes)
    }
    override fun markVerified() {
        verified.writeText("synthetic roundtrip verified")
        sentinel.writeText("synthetic app-data callback sentinel v1\n")
    }
    override fun clearLocal() {
        for (file in listOf(marker, fixture, verified, sentinel)) check(!file.exists() || file.delete())
    }
}
