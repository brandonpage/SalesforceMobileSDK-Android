package com.salesforce.samples.headlessrestore

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import com.salesforce.androidsdk.auth.restore.RestoreDebugSupport

class RestoreBackupAgent : BackupAgent() {
    override fun onRestoreFinished() {
        super.onRestoreFinished()
        // The synchronous callback does not return while the bounded get-only attempt is in flight.
        runBlocking(Dispatchers.IO) {
            RestoreDebugSupport.query(this@RestoreBackupAgent, backup = true)
        }
    }

    // Required key/value API methods; fullBackupOnly keeps this app on framework full backup.
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit
}
