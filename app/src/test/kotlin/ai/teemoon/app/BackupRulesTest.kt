// android-only: 1.1.1 audit B1 read (3) — nothing of the app's leaves the device by backup or transfer.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The sent-sealed list (TierDowngrade's SealedModels, SharedPreferences teemoon-settings) must never reach a backup or a
 * device transfer, nor must keys, chats or settings. allowBackup=false does it today, and data_extraction_rules
 * excluded domain "root"; this pins every domain by name too (sharedpref, file, database, plus root), for API 31+
 * (data_extraction_rules) and below (fullBackupContent, minSdk 29), so no one has to rely on "root covers it".
 */
class BackupRulesTest {
    private val res = File("src/main/res/xml")
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val domains = setOf("root", "file", "database", "sharedpref")

    private fun excludes(file: String, section: String?): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, file))
        val scope = section?.let { doc.getElementsByTagName(it).item(0) } ?: doc.documentElement
        val nodes = (scope as org.w3c.dom.Element).getElementsByTagName("exclude")
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttribute("domain") }.toSet()
    }

    @Test fun backupIsOff() {
        assertTrue("allowBackup must be false", Regex("""android:allowBackup="false"""").containsMatchIn(manifest))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertTrue(manifest.contains("""android:fullBackupContent="@xml/backup_rules""""))
    }

    @Test fun cloudBackupAndDeviceTransferExcludeEveryDomainByName() {
        assertEquals(domains, excludes("data_extraction_rules.xml", "cloud-backup").intersect(domains))
        assertEquals(domains, excludes("data_extraction_rules.xml", "device-transfer").intersect(domains))
    }

    @Test fun theBelow31RulesExcludeEveryDomainByName() {
        assertEquals(domains, excludes("backup_rules.xml", null).intersect(domains))
    }
}
