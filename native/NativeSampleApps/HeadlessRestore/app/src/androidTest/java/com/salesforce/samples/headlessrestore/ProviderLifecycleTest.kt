package com.salesforce.samples.headlessrestore

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.salesforce.androidsdk.auth.restore.RestoreDebugSupport

@RunWith(AndroidJUnit4::class)
class ProviderLifecycleTest {
    private fun gate(method: String) {
        val args = InstrumentationRegistry.getArguments()
        require(args.getString("class") == "com.salesforce.samples.headlessrestore.ProviderLifecycleTest#$method")
    }

    @Test fun sourceEnroll() {
        gate("sourceEnroll")
        val args = InstrumentationRegistry.getArguments()
        val replace = args.getString("replace")
        require(replace == null || replace == "I_AUTHORIZE_REPLACEMENT")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Use the same coordinator/ownership as lifecycle queries, including for debug source operations.
        val result = runBlocking(Dispatchers.IO) {
            RestoreDebugSupport.enroll(context, args)
        }
        assertEquals("SOURCE_VERIFIED", result)
    }

    @Test fun destinationGetOnly() {
        gate("destinationGetOnly")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(RestoreDebugSupport.sourceStateAbsent(context))
        val result = runBlocking(Dispatchers.IO) {
            RestoreDebugSupport.destinationGetOnly(context, InstrumentationRegistry.getArguments())
        }
        assertEquals("AUTH_BLOCKED", result)
        assertTrue(RestoreDebugSupport.sourceStateAbsent(context))
    }

    @Test fun clearSource() {
        gate("clearSource")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val result = runBlocking(Dispatchers.IO) {
            RestoreDebugSupport.clear(context, InstrumentationRegistry.getArguments())
        }
        assertEquals("CLEARED", result)
    }
}
