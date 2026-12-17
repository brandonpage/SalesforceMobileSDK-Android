package com.salesforce.samples.headlessrestore

import com.salesforce.androidsdk.ui.SalesforceActivity
import com.salesforce.androidsdk.rest.RestClient
import android.os.Bundle
import android.widget.TextView

class MainActivity : SalesforceActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { setText(R.string.sf__status) })
    }
    override fun onResume(client: RestClient?) = Unit
}
