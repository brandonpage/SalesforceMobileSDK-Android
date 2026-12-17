package com.salesforce.androidsdk.auth.restore

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetRestoreCredentialOption
import androidx.credentials.RestoreCredential

internal open class CredentialProvider(context: Context) : RestoreProvider {
    protected val appContext: Context = context.applicationContext ?: context
    protected val manager by lazy { CredentialManager.create(appContext) }

    override suspend fun get(request: String): String {
        val credential = manager.getCredential(appContext,
            GetCredentialRequest(listOf(GetRestoreCredentialOption(request)))).credential
        if (credential !is RestoreCredential) throw BoundaryViolation()
        return credential.authenticationResponseJson
    }

}
