package com.phms.app

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/**
 * Android platform backup stays disabled for the installed (merged-manifest) app, and both
 * rules files exclude every documented domain. This does not test the separate user-initiated
 * Google Drive backup, which does not use Android's backup system.
 */
@RunWith(AndroidJUnit4::class)
class BackupConfigurationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun installedAppDisallowsPlatformBackup() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun dataExtractionRulesExcludeEveryDomainFromCloudAndDeviceTransfer() {
        val sections = parse(R.xml.data_extraction_rules)
        assertEquals(setOf("cloud-backup", "device-transfer"), sections.keys)
        for ((section, rules) in sections) assertEverythingExcluded(section, rules)
    }

    @Test
    fun fullBackupRulesExcludeEveryDomain() {
        val sections = parse(R.xml.backup_rules)
        assertEquals(setOf("full-backup-content"), sections.keys)
        assertEverythingExcluded("full-backup-content", sections.getValue("full-backup-content"))
    }

    private fun assertEverythingExcluded(section: String, rules: List<Pair<String, Map<String, String>>>) {
        assertTrue("$section must not include anything", rules.none { it.first == "include" })
        val excluded = rules.filter { it.first == "exclude" && it.second["path"] == "." }
            .map { it.second.getValue("domain") }.toSet()
        assertEquals(section, DOMAINS, excluded)
    }

    /** Section name to its (tag, attributes) children. A root without sections is its own section. */
    private fun parse(resource: Int): Map<String, List<Pair<String, Map<String, String>>>> {
        val result = linkedMapOf<String, MutableList<Pair<String, Map<String, String>>>>()
        val parser = context.resources.getXml(resource)
        var section: String? = null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            val attributes = (0 until parser.attributeCount).associate { parser.getAttributeName(it) to parser.getAttributeValue(it) }
            when (parser.name) {
                "data-extraction-rules" -> Unit
                "full-backup-content", "cloud-backup", "device-transfer", "cross-platform-transfer" -> {
                    section = parser.name
                    result.getOrPut(parser.name) { mutableListOf() }
                }
                else -> result.getValue(checkNotNull(section)).add(parser.name to attributes)
            }
        }
        parser.close()
        return result
    }

    private companion object {
        val DOMAINS = setOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref"
        )
    }
}
