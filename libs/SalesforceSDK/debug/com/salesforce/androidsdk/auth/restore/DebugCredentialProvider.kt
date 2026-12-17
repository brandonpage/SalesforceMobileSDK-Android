package com.salesforce.androidsdk.auth.restore

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreateRestoreCredentialRequest
import androidx.credentials.CreateRestoreCredentialResponse

internal class DebugCredentialProvider(context: Context) : CredentialProvider(context), SyntheticProvider {
    override suspend fun create(request: String, cloud: Boolean): String {
        val result = manager.createCredential(appContext,
            CreateRestoreCredentialRequest(request, isCloudBackupEnabled = cloud))
        if (result !is CreateRestoreCredentialResponse) throw BoundaryViolation()
        return result.responseJson
    }
    override suspend fun clear() {
        manager.clearCredentialState(ClearCredentialStateRequest(
            ClearCredentialStateRequest.TYPE_CLEAR_RESTORE_CREDENTIAL))
    }
}
