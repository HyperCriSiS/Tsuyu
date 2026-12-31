package moe.shizuku.manager.utils

import moe.shizuku.manager.authorization.ScopeTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.server.Scopes
import java.io.File

class BackupTest {

    private val signer = "ab".repeat(32)
    private val grant = Backup.Grant("com.example.app", 0, 5, listOf("android.content.pm.IPackageManager"), listOf(signer))

    private fun file(grants: String = "[]", settings: String = "{}", format: String = "1") =
        """{"format":$format,"app_version":"1.0","created":1700000000000,"settings":$settings,"grants":$grants}"""

    private fun grantJson(
        name: String = "\"com.example.app\"", user: String = "0", scopes: String = "5", services: String = "[]",
        signers: String = "[\"$signer\"]",
    ) = """[{"package":$name,"user":$user,"scopes":$scopes,"services":$services,"signers":$signers}]"""

    @Test
    fun whatIsWrittenIsReadBack() {
        val data = Backup.Data(
            "1.2.3", 1700000000000,
            mapOf("watchdog" to true, "idle_stop" to 30, "tcp_port" to "5555", "trusted_networks" to setOf("Home", "Office")),
            listOf(grant, grant.copy(packageName = "com.example.other", userId = 10, scopes = Scopes.ALL, services = emptyList())),
        )
        assertEquals(data, Backup.decode(Backup.encode(data)))
    }

    @Test
    fun `templates are written and read back, and an old backup has none`() {
        val templates = listOf(ScopeTemplate("Launcher", 9, listOf("android.content.pm.IPackageManager")), ScopeTemplate("Shell", 2))
        val data = Backup.Data("1.2.3", 1700000000000, mapOf("new_app_template" to "user:Launcher"), listOf(grant), templates)
        assertEquals(data, Backup.decode(Backup.encode(data)))
        assertEquals(emptyList<ScopeTemplate>(), Backup.decode(Backup.encode(data.copy(templates = emptyList())))!!.templates)
        // Null keeps the templates of the device when such a backup is restored.
        assertNull(Backup.decode(file())!!.templates)
        assertNull(Backup.decode(file().dropLast(1) + ""","templates":"x"}""")!!.templates)
        assertEquals(listOf(templates[1]), Backup.decode(file().dropLast(1) + ""","templates":[{"name":"Shell","scopes":2},{"name":"bad"}]}""")!!.templates)
    }

    @Test
    fun `every scope of an old backup is every scope now, but what the user took away stays away`() {
        val old = file(grantJson(scopes = "511"))
        assertEquals(Scopes.ALL, Backup.decode(old)!!.grants[0].scopes)
        // A backup with templates is from after the newest scopes, so 511 lacks two of them on purpose.
        val data = Backup.decode(old.dropLast(1) + ""","templates":[{"name":"Most","scopes":511}]}""")!!
        assertEquals(511, data.grants[0].scopes)
        assertEquals(listOf(ScopeTemplate("Most", 511)), data.templates)
        assertEquals(511, Backup.decode(old.dropLast(1) + ""","templates":[]}""")!!.grants[0].scopes)
    }

    @Test
    fun `a restore that changes the template for new apps or the saved templates is named`() {
        assertTrue("new_app_template" in Backup.SECURITY)
        assertEquals(mapOf("new_app_template" to ""), Backup.securityChanges(mapOf("new_app_template" to ""), mapOf("new_app_template" to "builtin:no_shell")))
        assertEquals(mapOf("new_app_template" to "user:x"), Backup.securityChanges(mapOf("new_app_template" to "user:x"), emptyMap<String, Any>()))
        assertEquals(emptyMap<String, Any>(), Backup.securityChanges(mapOf("new_app_template" to ""), emptyMap<String, Any>()))
        val saved = listOf(ScopeTemplate("a", 1))
        assertFalse(Backup.replacesTemplates(null, saved))
        assertFalse(Backup.replacesTemplates(saved, saved))
        assertTrue(Backup.replacesTemplates(emptyList(), saved))
        assertTrue(Backup.replacesTemplates(listOf(ScopeTemplate("a", 3)), saved))
    }

    @Test
    fun `new apps never get a template that is gone after the restore`() {
        val lab = ScopeTemplate("Lab", 4)
        fun after(template: String?, templates: List<ScopeTemplate>?, current: String?) = Backup.newAppTemplate(
            Backup.Data("1.0", 0, listOfNotNull(template?.let { "new_app_template" to it }).toMap(), emptyList(), templates), current, listOf(lab))
        // The templates are replaced, and the backup says nothing about new apps.
        assertEquals("", after(null, emptyList(), "user:Lab"))
        assertEquals("user:Lab", after(null, listOf(lab), "user:Lab"))
        assertEquals("builtin:no_shell", after(null, emptyList(), "builtin:no_shell"))
        assertEquals("", after(null, emptyList(), null))
        // A backup from before the templates leaves them alone.
        assertEquals("user:Lab", after(null, null, "user:Lab"))
        // What the backup names counts only if it is there afterwards.
        assertEquals("user:Lab", after("user:Lab", listOf(lab), "builtin:no_shell"))
        assertEquals("builtin:no_shell", after("user:Ghost", listOf(lab), "builtin:no_shell"))
        assertEquals("", after("user:Ghost", emptyList(), "user:Lab"))
        // No template, chosen by the user back then.
        assertEquals("", after("", listOf(lab), "user:Lab"))
    }

    @Test
    fun `values out of their range are left out`() {
        fun settings(json: String) = Backup.decode(file(settings = json))!!.settings
        for (port in listOf("1", "5555", "65535")) assertEquals(mapOf("tcp_port" to port), settings("""{"tcp_port":"$port"}"""))
        for (port in listOf("0", "65536", "-1", "99999", "", "adb")) assertEquals(port, emptyMap<String, Any>(), settings("""{"tcp_port":"$port"}"""))
        assertEquals(mapOf("revoke_unused" to 0), settings("""{"revoke_unused":0}"""))
        assertEquals(emptyMap<String, Any>(), settings("""{"revoke_unused":-1}"""))
    }

    @Test
    fun onlySettingsOfTheRightTypeAreKept() {
        val all = mapOf(
            "watchdog" to true, "idle_stop" to 30, "language" to "de", "trusted_networks" to setOf("Home"),
            "auth_token" to "secret", "apps_cache" to "state", "night_mode" to "2", "tcp_mode" to 1,
        )
        assertEquals(setOf("watchdog", "idle_stop", "language", "trusted_networks"), Backup.settings(all).keys)

        val read = Backup.decode(file(settings = """{"watchdog":"true","idle_stop":"30","tcp_mode":false,"night_mode":2,
            "language":7,"tcp_port":"5555","trusted_networks":["Home",3],"start_on_app_packages":["a.b"],
            "auth_token":"secret","unknown":{"a":1},"update_mode":1.5,"boot_mode":99999999999}"""))!!.settings
        assertEquals(mapOf("tcp_mode" to false, "night_mode" to 2, "tcp_port" to "5555", "start_on_app_packages" to setOf("a.b")), read)
    }

    @Test
    fun noKeyTokenOrLogGetsIntoABackup() {
        val secrets = mapOf(
            "adbkey" to "c2VjcmV0LWtleQ==", "auth_token" to "secret-token", "automation_pin_com.example.app" to "ab".repeat(32),
            "activity_log_entries" to "1\tPAIRED\tsecret-log", "boot_log" to "secret-boot", "mode" to 0,
        )
        secrets.keys.forEach { assertFalse(it, Backup.isSetting(it)) }
        assertEquals(emptyMap<String, Any>(), Backup.settings(secrets))
        val text = Backup.encode(Backup.Data("1.0", 0, Backup.settings(secrets + ("watchdog" to true)), listOf(grant)))
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("c2VjcmV0"))
        // What a backup file offers for these keys is not restored either.
        assertEquals(emptyMap<String, Any>(), Backup.decode(file(settings = """{"adbkey":"x","auth_token":"y","mode":0}"""))!!.settings)
    }

    @Test
    fun theBackupOfAndroidCarriesNoFileWithAToken() {
        for (name in listOf("backup_descriptor.xml", "data_extraction_rules.xml")) {
            val paths = Regex("""path="([^"]+)"""").findAll(File("src/main/res/xml/$name").readText()).map { it.groupValues[1] }.toSet()
            assertEquals(name, setOf("settings.xml", "backup_pointer.xml"), paths)
        }
    }

    @Test
    fun everySettingOfTheSettingsScreenIsBackedUp() {
        val notStored = setOf(
            "empty", "translation_contributors", "help", "diagnostics", "report_bug", "keep_adb_authorization",
            "backup_folder", "backup_now", "backup_restore", "wireless_mode",
        )
        val keys = Regex("""android:key="([^"]+)"""").findAll(File("src/main/res/xml/settings.xml").readText())
            .map { it.groupValues[1] }.filter { !it.startsWith("category_") && it !in notStored }.toList()
        assertTrue(keys.size > 20)
        assertEquals(emptyList<String>(), keys.filterNot(Backup::isSetting))
        // What the choice "wireless_mode" is stored as.
        for (key in listOf("keep_wireless_debugging", "trusted_wifi_only")) assertTrue(Backup.isSetting(key))
        assertFalse(Backup.isSetting("auth_token"))
    }

    @Test
    fun whatIsNoBackupIsRefused() {
        assertNull(Backup.decode(""))
        assertNull(Backup.decode("[]"))
        assertNull(Backup.decode("{\"format\":1"))
        assertNull(Backup.decode(file(format = "2")))
        assertNull(Backup.decode(file(format = "\"1\"")))
        assertNull(Backup.decode(file() + " ".repeat(1 shl 22)))
        // Missing or wrong parts leave an empty backup, unknown keys are ignored.
        assertEquals(Backup.Data("", 0, emptyMap(), emptyList()), Backup.decode("""{"format":1,"grants":{},"settings":[],"more":true}"""))
    }

    @Test
    fun grantsThatDoNotFitAreLeftOut() {
        fun grants(json: String) = Backup.decode(file(json))!!.grants
        assertEquals(listOf(grant.copy(services = emptyList())), grants(grantJson()))
        assertEquals(listOf(grant.copy(scopes = Scopes.ALL, services = emptyList())), grants(grantJson(scopes = "${Scopes.ALL}")))
        assertEquals(512, grants(grantJson(services = (1..512).joinToString(",", "[", "]") { "\"s$it\"" }))[0].services.size)

        for (bad in listOf(
            grantJson(name = "\"app\""), grantJson(name = "\"../etc\""), grantJson(name = "5"), grantJson(name = "\"a.b; rm\""),
            grantJson(user = "-1"), grantJson(user = "\"0\""), grantJson(user = "1.5"),
            grantJson(scopes = "-1"), grantJson(scopes = "${Scopes.ALL + 1}"), grantJson(scopes = "\"5\""), grantJson(scopes = "null"),
            grantJson(services = (1..513).joinToString(",", "[", "]") { "\"s$it\"" }), grantJson(services = "[\"\"]"),
            grantJson(services = "[5]"), grantJson(services = "\"a\""), grantJson(services = "[\"${"x".repeat(201)}\"]"),
            grantJson(signers = "[]"), grantJson(signers = "[\"abc\"]"), grantJson(signers = "[\"${"AB".repeat(32)}\"]"),
            grantJson(signers = "null"), "[5]", "[[]]", """[{"package":"com.example.app"}]""",
        )) assertEquals(bad, emptyList<Backup.Grant>(), grants(bad))

        // One entry per app and user.
        val twice = grantJson().dropLast(1) + "," + grantJson(scopes = "1").drop(1)
        assertEquals(listOf(grant.copy(services = emptyList())), grants(twice))
    }

    @Test
    fun aGrantNeedsEverySignerOfTheAppInTheBackup() {
        val other = "cd".repeat(32)
        assertTrue(Backup.signersMatch(listOf(signer), listOf(signer)))
        assertTrue(Backup.signersMatch(listOf(signer, other), listOf(other)))
        assertFalse(Backup.signersMatch(listOf(signer), listOf(other)))
        assertFalse(Backup.signersMatch(listOf(signer), listOf(signer, other)))
        assertFalse(Backup.signersMatch(listOf(signer), emptyList()))
        assertFalse(Backup.signersMatch(emptyList(), emptyList()))
    }

    @Test
    fun onlyTheOldestOwnFilesAreDeleted() {
        fun name(day: Int) = "moe.shizuku.privileged.api.backup-202601%02d-120000.json".format(day)
        val names = listOf(name(3), "notes.txt", name(1), "moe.shizuku.privileged.api.backup-20260101-120000 (1).json",
            name(5), "other.backup-20260101-120000.json", name(2), name(4))
        assertEquals(listOf(name(2), name(1)), Backup.toDelete(names, 3))
        assertEquals(emptyList<String>(), Backup.toDelete(names, 5))
        assertEquals(listOf(name(4), name(3), name(2), name(1)), Backup.toDelete(names, 0))
        assertEquals(emptyList<String>(), Backup.toDelete(listOf(Backup.fileName(0)), 1))
    }

    @Test
    fun oldAndNewNamesArePrunedByTheirTime() {
        val old = "moe.shizuku.privileged.api.backup-20261218-074312.json"
        val new = "Tsuyu-Backup-2026.12.18-07.45.10.json"
        val newest = Backup.fileName(java.util.GregorianCalendar(2026, 11, 19, 8, 0, 0).timeInMillis)
        assertEquals("Tsuyu-Backup-2026.12.19-08.00.00.json", newest)
        assertEquals(listOf(new, old), Backup.toDelete(listOf(old, newest, new), 1))
        assertEquals(listOf(old), Backup.toDelete(listOf(new, old, "Tsuyu-Backup-2026.12.18.json"), 1))
        // After the clock went back the backup just written looks oldest, and still stays.
        assertEquals(listOf(new), Backup.toDelete(listOf(newest, new, old), 1, old))
        // So does the one of the last restore, which may hold apps that were not installed then.
        assertEquals(listOf(new), Backup.toDelete(listOf(newest, new, old), 1, newest, old))
    }

    @Test
    fun `a restore leaves out the switches that the device does not have`() {
        assertEquals(setOf("tcp_mode", "adb_root", "confirm_grants", "app_lock"), Backup.missingHere(wirelessDebugging = false, sdk = 29, adbRoot = false))
        // A TV got wireless debugging later than the screen lock question.
        assertEquals(setOf("tcp_mode"), Backup.missingHere(wirelessDebugging = false, sdk = 30, adbRoot = true))
        assertEquals(emptySet<String>(), Backup.missingHere(wirelessDebugging = true, sdk = 30, adbRoot = true))
    }

    @Test
    fun `a restore names the templates it deletes`() {
        val own = listOf(ScopeTemplate("Lab", 9), ScopeTemplate("Shell", 2))
        assertEquals(setOf("Lab", "Shell"), Backup.deletedTemplates(emptyList(), own))
        // One of the same name is replaced and not gone.
        assertEquals(setOf("Lab"), Backup.deletedTemplates(listOf(ScopeTemplate("Shell", 3), ScopeTemplate("New", 1)), own))
        // A backup from before the templates leaves them alone.
        assertEquals(emptySet<String>(), Backup.deletedTemplates(null, own))
    }

    @Test
    fun theDateIsShownInsteadOfTheName() {
        val label = Backup.label("Tsuyu-Backup-2026.12.18-07.45.10.json", java.util.Locale.US)
        assertEquals(label, Backup.label("moe.shizuku.privileged.api.backup-20261218-074510.json", java.util.Locale.US))
        assertTrue(label, "2026" in label && "7:45:10" in label)
        assertEquals("notes.txt", Backup.label("notes.txt"))
    }

    @Test
    fun `a restore names the security settings it changes and no others`() {
        val backup = mapOf<String, Any>(
            "confirm_grants" to false, "app_lock" to false, "block_requests" to false, "trusted_wifi_only" to true, "tcp_mode" to true,
            "keep_wireless_debugging" to true, "revoke_unused" to 0, "trusted_networks" to setOf("home", "cafe"),
            "black_night_theme" to true, "idle_stop" to 5,
        )
        val current = mapOf<String, Any>(
            "confirm_grants" to true, "app_lock" to true, "block_requests" to true, "trusted_wifi_only" to true, "tcp_mode" to false,
            "revoke_unused" to 0, "trusted_networks" to setOf("home"), "black_night_theme" to false,
        )
        assertEquals(
            mapOf("confirm_grants" to false, "app_lock" to false, "block_requests" to false, "tcp_mode" to true,
                "keep_wireless_debugging" to true, "trusted_networks" to setOf("home", "cafe"),
                "idle_stop" to 5),
            Backup.securityChanges(backup, current)
        )
    }

    @Test
    fun `the name of a template in a backup is cleaned`() {
        assertEquals(mapOf("new_app_template" to "user:Reading only"),
            Backup.settings(mapOf("new_app_template" to "user:Reading\n\u202E only")))
        assertEquals(mapOf("new_app_template" to ""), Backup.settings(mapOf("new_app_template" to "")))
    }

    @Test
    fun `a setting that was never changed counts with its default`() {
        // TCP mode starts turned on, everything else off or empty.
        assertEquals(emptyMap<String, Any>(), Backup.securityChanges(
            mapOf("tcp_mode" to true, "confirm_grants" to false, "app_lock" to false, "revoke_unused" to 0, "trusted_networks" to emptySet<String>()),
            emptyMap<String, Any>()))
        assertEquals(mapOf("tcp_mode" to false, "confirm_grants" to true, "app_lock" to true, "revoke_unused" to 30), Backup.securityChanges(
            mapOf("tcp_mode" to false, "confirm_grants" to true, "app_lock" to true, "revoke_unused" to 30), emptyMap<String, Any>()))
    }

    @Test
    fun `a restore names what hides the apps or changes the updates`() {
        val quiet = mapOf("usage_indicator" to false, "activity_log" to false, "update_mode" to 0, "update_auto_install" to true)
        // The log and the search for updates start turned on, the other two off.
        assertEquals(quiet - "usage_indicator", Backup.securityChanges(quiet, emptyMap<String, Any>()))
        assertEquals(quiet, Backup.securityChanges(quiet, mapOf("usage_indicator" to true, "activity_log" to true, "update_mode" to 1)))
        assertEquals(emptyMap<String, Any>(), Backup.securityChanges(
            mapOf("usage_indicator" to false, "activity_log" to true, "update_mode" to 1, "update_auto_install" to false), emptyMap<String, Any>()))
    }

    @Test
    fun `every security setting is one a backup carries`() {
        assertTrue(Backup.SECURITY.all(Backup::isSetting))
    }
}
