package com.salesforce.samples.headlessrestore

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HarnessBoundaryTest {
    private val root = File(System.getProperty("harnessRoot"), "src")
    @Test fun backupContainsExactSentinelOnly() {
        val rules = File(root, "main/res/xml/data_extraction_rules.xml").readText()
        assertEquals(2, Regex("<include domain=\"file\" path=\"restore-sentinel.txt\"").findAll(rules).count())
        assertFalse(rules.contains("path=\".\""))
        assertTrue(File(root, "main/AndroidManifest.xml").readText().contains("android:fullBackupOnly=\"true\""))
    }
    @Test fun launcherUsesNormalSdkDelegateAndNoAppProvider() {
        val main = File(root, "main/java/com/salesforce/samples/headlessrestore")
        val activity = File(main, "MainActivity.kt").readText()
        assertTrue(activity.contains(": SalesforceActivity()"))
        assertFalse(activity.contains("isBuildRestClientOnResumeEnabled"))
        assertFalse(activity.contains("intent."))
        assertFalse(main.walkTopDown().filter { it.isFile }.any { it.readText().contains("CredentialManager") })
        val manifest = File(root, "debug/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("DEBUG_SYNTHETIC_RESTORE"))
        assertFalse(File(root, "main/AndroidManifest.xml").readText().contains("RestoreBackupAgent"))
    }
}
