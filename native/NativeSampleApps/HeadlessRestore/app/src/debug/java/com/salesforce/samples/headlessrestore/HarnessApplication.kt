package com.salesforce.samples.headlessrestore

import android.app.Application
import com.salesforce.androidsdk.app.SalesforceSDKManager

class HarnessApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SalesforceSDKManager.initNative(this, MainActivity::class.java)
    }
}
