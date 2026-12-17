package com.salesforce.androidsdk.auth.restore

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.accounts.Account
import com.salesforce.androidsdk.accounts.UserAccount
import com.salesforce.androidsdk.rest.ClientManager
import com.salesforce.androidsdk.rest.RestClient
import com.salesforce.androidsdk.app.SalesforceSDKManager
import com.salesforce.androidsdk.accounts.UserAccountManager
import com.salesforce.androidsdk.ui.LoginActivity
import io.mockk.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class StartupGateTest {
    @Test fun everyTerminalQueryBranchSuppressesLoginOnNextSdkResume() = kotlinx.coroutines.test.runTest {
        val activity = mockk<Activity>(relaxed = true)
        val users = mockk<UserAccountManager>()
        val sdk = mockk<SalesforceSDKManager>(relaxed = true)
        every { users.currentAccount } returns null
        every { sdk.userAccountManager } returns users
        every { sdk.getRestClient(any(), any()) } answers { callOriginal() }
        mockkObject(RestoreRuntime)
        try {
            every { RestoreRuntime.enabled(activity) } returns true
            for (outcome in listOf(Status.AUTH_BLOCKED, Status.NO_CREDENTIAL, Status.METADATA_ERROR,
                Status.ERROR, Status.TIMEOUT, Status.CANCELLED, Status.EVIDENCE_ERROR)) {
                var reads = 0
                val provider = RestoreProvider {
                    reads++
                    when (outcome) {
                        Status.NO_CREDENTIAL -> throw androidx.credentials.exceptions.NoCredentialException()
                        Status.METADATA_ERROR -> throw BoundaryViolation()
                        Status.ERROR -> throw IllegalStateException()
                        Status.TIMEOUT -> kotlinx.coroutines.awaitCancellation()
                        Status.CANCELLED -> throw androidx.credentials.exceptions.GetCredentialCancellationException("synthetic")
                        else -> org.json.JSONObject().put("type", "public-key").put("rawId", "AQID")
                            .put("clientExtensionResults", org.json.JSONObject().put("largeBlob",
                                org.json.JSONObject().put("blob", ProbeJson.encode(SyntheticJson.fixture())))).toString()
                    }
                }
                val shared = SharedRestoreAttempt(backgroundScope, RestoreCoordinator(provider, {
                    if (outcome == Status.EVIDENCE_ERROR && it.status == Status.AUTH_BLOCKED) throw java.io.IOException()
                }, 100))
                every { RestoreRuntime.attempt(activity) } returns shared
                sdk.getRestClient(activity) { fail("Must not publish authentication") }
                assertEquals(outcome, shared.existing()?.await())
                sdk.getRestClient(activity) { fail("Must not publish authentication") }
                assertEquals(1, reads)
                verify(exactly = 0) { activity.startActivityForResult(any<Intent>(), any()) }
            }
        } finally { unmockkObject(RestoreRuntime) }
    }
    @Test fun durableEvidenceContainsHashesOnlyAndNoRawDomainOrAssertion() {
        val context = mockk<Context>()
        val directory = java.nio.file.Files.createTempDirectory("restore-evidence").toFile()
        every { context.noBackupFilesDir } returns directory
        try {
            val fixture = SyntheticJson.fixture()
            val domain = ProbeJson.inspect(fixture).syntheticMyDomain
            EvidenceStore(context).record(Evidence("synthetic-run", 1, Status.AUTH_BLOCKED,
                domainSha256 = ProbeJson.hash(domain.toByteArray()), payloadSha256 = ProbeJson.hash(fixture)))
            val text = java.io.File(directory, "evidence/synthetic-run.json").readText()
            assertFalse(text.contains(domain))
            assertFalse(text.contains("rawId"))
            assertFalse(text.contains("sourceMarker"))
            assertEquals(ProbeJson.hash(domain.toByteArray()), org.json.JSONObject(text).getString("domainSha256"))
        } finally { directory.deleteRecursively() }
    }
    @Test fun restrictedBackupContextDoesNotRequireCustomApplicationOrSdkSingleton() {
        val context = mockk<Context>()
        every { context.applicationContext } returns null
        val provider = CredentialProvider(context)
        assertNotNull(provider)
        assertNotNull(RestoreRuntime.coordinator(context))
    }
    @Test fun optedInRuntimeStartsOperationWithProvidedRestrictedContext() {
        val context = mockk<Context>()
        val packages = mockk<PackageManager>()
        val info = ApplicationInfo().apply {
            flags = ApplicationInfo.FLAG_DEBUGGABLE
            metaData = Bundle().apply { putBoolean(RestoreRuntime.OPT_IN, true) }
        }
        every { context.packageManager } returns packages
        every { context.packageName } returns "com.salesforce.test"
        every { packages.getApplicationInfo("com.salesforce.test", PackageManager.GET_META_DATA) } returns info
        val attempt = mockk<SharedRestoreAttempt>(relaxed = true)
        mockkObject(RestoreRuntime)
        try {
            every { RestoreRuntime.attempt(context) } returns attempt
            assertTrue(RestoreRuntime.suppressAutomaticLogin(context))
            verify { attempt.startStartup() }
        } finally { unmockkObject(RestoreRuntime) }
    }

    @Test fun validAccountDeliversExistingClientWithoutEvaluatingRestoreGate() {
        val sdk = mockk<SalesforceSDKManager>(relaxed = true)
        val users = mockk<UserAccountManager>()
        val account = mockk<Account>()
        val user = mockk<UserAccount>()
        val manager = mockk<ClientManager>()
        val client = mockk<RestClient>()
        val activity = mockk<Activity>(relaxed = true)
        every { sdk.userAccountManager } returns users
        every { users.currentAccount } returns account
        every { users.buildUserAccount(account) } returns user
        every { sdk["resolveClientManager"](user) } returns manager
        every { manager["peekRestClient"](user) } returns client
        every { sdk.getRestClient(any(), any()) } answers { callOriginal() }
        mockkObject(RestoreRuntime)
        try {
            var delivered: RestClient? = null
            sdk.getRestClient(activity) { delivered = it }
            assertSame(client, delivered)
            verify(exactly = 0) { RestoreRuntime.suppressAutomaticLogin(any()) }
            verify(exactly = 0) { activity.startActivityForResult(any<Intent>(), any()) }
        } finally { unmockkObject(RestoreRuntime) }
    }
    @Test fun defaultNoAccountStartsRealConfiguredLoginIntent() {
        val activity = mockk<Activity>(relaxed = true)
        val users = mockk<UserAccountManager>()
        val sdk = mockk<SalesforceSDKManager>(relaxed = true)
        every { users.currentAccount } returns null
        every { sdk.userAccountManager } returns users
        every { sdk.loginActivityClass } returns LoginActivity::class.java
        every { activity.packageName } returns "com.salesforce.test"
        every { sdk.getRestClient(any(), any()) } answers { callOriginal() }
        val intent = slot<Intent>()
        sdk.getRestClient(activity) { fail("No authenticated callback") }
        verify(exactly = 1) { activity.startActivityForResult(capture(intent), 0) }
        assertEquals(LoginActivity::class.java.name, intent.captured.component?.className)
    }

    @Test fun enabledGateInvokesProcessOperationAndNeverFallsThroughOnNextResume() {
        val activity = mockk<Activity>(relaxed = true)
        val users = mockk<UserAccountManager>()
        val sdk = mockk<SalesforceSDKManager>(relaxed = true)
        every { users.currentAccount } returns null
        every { sdk.userAccountManager } returns users
        every { sdk.getRestClient(any(), any()) } answers { callOriginal() }
        mockkObject(RestoreRuntime)
        try {
            every { RestoreRuntime.suppressAutomaticLogin(activity) } returns true
            repeat(2) { sdk.getRestClient(activity) { fail("No authenticated callback") } }
            verify(exactly = 2) { RestoreRuntime.suppressAutomaticLogin(activity) }
            verify(exactly = 0) { activity.startActivityForResult(any<Intent>(), any()) }
        } finally { unmockkObject(RestoreRuntime) }
    }
}
