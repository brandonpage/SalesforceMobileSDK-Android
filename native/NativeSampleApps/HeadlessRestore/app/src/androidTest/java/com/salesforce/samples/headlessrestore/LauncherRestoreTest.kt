package com.salesforce.samples.headlessrestore

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.app.Instrumentation.ActivityResult
import android.content.pm.PackageManager
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasComponent
import androidx.test.platform.app.InstrumentationRegistry
import com.salesforce.androidsdk.auth.restore.RestoreDebugSupport
import com.salesforce.androidsdk.ui.LoginActivity
import com.salesforce.androidsdk.app.SalesforceSDKManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import java.util.concurrent.atomic.AtomicInteger

class LauncherRestoreTest {
    private fun optedIn(): Boolean {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            .metaData?.getBoolean("com.salesforce.androidsdk.DEBUG_SYNTHETIC_RESTORE", false) == true
    }

    @Test fun optOutRequestsRealLoginButSafeInterceptorPreventsItsCreation() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("class") == "com.salesforce.samples.headlessrestore.LauncherRestoreTest#optOutRequestsRealLoginButSafeInterceptorPreventsItsCreation")
        assumeTrue(args.getString("gate") == "SAFE_LOGIN_INTERCEPT")
        assumeFalse(optedIn())
        Intents.init()
        try {
            Intents.intending(hasComponent(LoginActivity::class.java.name)).respondWith(ActivityResult(Activity.RESULT_CANCELED, null))
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            ActivityScenario.launch<MainActivity>(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))).use {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                Intents.intended(hasComponent(LoginActivity::class.java.name))
            }
        } finally { Intents.release() }
    }

    @Test fun actualLauncherRecreationNeverStartsOrCreatesLogin() {
        assumeTrue(optedIn())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val application = context.applicationContext as Application
        assertNull(SalesforceSDKManager.getInstance().userAccountManager.currentAccount)
        assertFalse("Run launcher test in a fresh process, without a prior restore trigger", RestoreDebugSupport.started(context))
        val created = AtomicInteger()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) { if (activity is LoginActivity) created.incrementAndGet() }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        Intents.init()
        try {
            // Fail on any login intent without letting a regression execute real authentication.
            Intents.intending(hasComponent(LoginActivity::class.java.name)).respondWith(ActivityResult(Activity.RESULT_CANCELED, null))
            ActivityScenario.launch<MainActivity>(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))).use { scenario ->
                instrumentation.waitForIdleSync()
                assertTrue("SDK delegate must start the restore query", RestoreDebugSupport.started(context))
                Intents.intended(hasComponent(LoginActivity::class.java.name), androidx.test.espresso.intent.VerificationModes.times(0))
                scenario.recreate()
                instrumentation.waitForIdleSync()
                assertTrue(RestoreDebugSupport.started(context))
                val first = runBlocking { RestoreDebugSupport.awaitExisting(context) }
                assertEquals(first, RestoreDebugSupport.status(context))
                assertEquals(0, created.get())
                assertNull(SalesforceSDKManager.getInstance().userAccountManager.currentAccount)
                Intents.intended(hasComponent(LoginActivity::class.java.name), androidx.test.espresso.intent.VerificationModes.times(0))
            }
        } finally {
            Intents.release()
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }
}
