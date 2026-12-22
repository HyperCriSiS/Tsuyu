package moe.shizuku.manager.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.TsuyuConstants

class ScopesDialogTest {

    @Test
    fun servicesAreTrimmedAndDeduplicated() {
        assertEquals(
            listOf("android.content.pm.IPackageManager", "com.android.internal.app.IAppOpsService"),
            servicesToSave(" android.content.pm.IPackageManager \n\n\tcom.android.internal.app.IAppOpsService\nandroid.content.pm.IPackageManager\n".lines(), emptyList())
        )
        assertEquals(emptyList<String>(), servicesToSave(listOf(" ", ""), emptyList()))
        assertEquals(listOf("a"), servicesToSave(listOf("a", "x".repeat(201)), emptyList()))
    }

    @Test
    fun everyListedServiceMeansAll() {
        val listed = (1..40).map { "service$it" }
        assertEquals(emptyList<String>(), servicesToSave(listed.reversed(), listed))
        assertEquals(emptyList<String>(), servicesToSave(listOf("a", "b"), listOf("a", "b")))
    }

    @Test
    fun tooManyServicesAreNotTruncated() {
        val listed = (1..600).map { "service$it" }
        assertNull(servicesToSave(listed.take(513), listed))
        assertEquals(listed.take(512), servicesToSave(listed.take(512), listed))
        assertNull(servicesToSave(listed.take(513), emptyList()))
    }

    @Test
    fun oneServiceCanBeTakenFromAllOfADevice() {
        val listed = (1..240).map { "service$it" }
        assertEquals(listed.drop(1), servicesToSave(listed.drop(1), listed))
    }

    @Test
    fun serviceListGivesTheInterfaces() {
        assertEquals(
            listOf("android.app.IActivityManager", "android.content.pm.IPackageManager"),
            parseServiceList("Found 4 services:\n0\tpackage: [android.content.pm.IPackageManager]\n1\tactivity: [android.app.IActivityManager]\n2\tgpu: []\n3\tpackage_native: [android.content.pm.IPackageManager]\n")
        )
    }

    @Test
    fun scopeCountOnlyCountsKnownScopes() {
        assertEquals(0 to 11, scopeCount(0))
        assertEquals(11 to 11, scopeCount(-1))
        assertEquals(2 to 11, scopeCount(TsuyuConstants.SCOPE_SHELL or TsuyuConstants.SCOPE_SETTINGS))
    }

    @Test
    fun `only a change that gives more counts as widening`() {
        val binder = TsuyuConstants.SCOPE_BINDER
        val shell = TsuyuConstants.SCOPE_SHELL
        // A scope more, also when another one goes.
        assertTrue(widensAccess(binder, emptyList(), binder or shell, emptyList()))
        assertTrue(widensAccess(binder, emptyList(), shell, emptyList()))
        // The same or less.
        assertFalse(widensAccess(binder or shell, emptyList(), binder or shell, emptyList()))
        assertFalse(widensAccess(binder or shell, emptyList(), binder, emptyList()))
        assertFalse(widensAccess(binder, emptyList(), 0, emptyList()))
    }

    @Test
    fun `a system service more or no limit at all counts as widening`() {
        val binder = TsuyuConstants.SCOPE_BINDER
        // No named service means all of them.
        assertTrue(widensAccess(binder, listOf("a"), binder, emptyList()))
        assertTrue(widensAccess(binder, listOf("a"), binder, listOf("a", "b")))
        assertTrue(widensAccess(binder, listOf("a"), binder, listOf("b")))
        assertFalse(widensAccess(binder, listOf("a", "b"), binder, listOf("a")))
        assertFalse(widensAccess(binder, listOf("a", "b"), binder, listOf("b", "a")))
        assertFalse(widensAccess(binder, emptyList(), binder, listOf("a")))
    }

    @Test
    fun `only the apps that get more are named as widened`() {
        val binder = TsuyuConstants.SCOPE_BINDER
        val shell = TsuyuConstants.SCOPE_SHELL
        val apps = listOf(
            "same" to (binder to emptyList<String>()),
            "less" to (shell to emptyList()),
            "named" to (binder to listOf("a")),
            "more" to (binder or shell to emptyList()),
            // What it may do now could not be read.
            "unknown" to null,
        )
        assertEquals(listOf("less", "named", "unknown"), widened(apps, binder, emptyList()))
        assertEquals(listOf("less", "unknown"), widened(apps, binder, listOf("a")))
        assertEquals(listOf("unknown"), widened(apps, 0, listOf("a")))
        assertEquals(emptyList<String>(), widened(apps.dropLast(1), 0, listOf("a")))
    }

    @Test
    fun `the result names how many writes worked and which apps failed`() {
        assertEquals(3 to emptyList<String>(), applyResult(listOf("a", "b", "c"), listOf(true, true, true)))
        assertEquals(1 to listOf("a", "c"), applyResult(listOf("a", "b", "c"), listOf(false, true, false)))
        assertEquals(0 to listOf("a"), applyResult(listOf("a"), listOf(false)))
    }

    @Test
    fun noServiceCheckedOnlyForAnEmptyChoiceFromTheList() {
        assertTrue(noServiceChecked(emptyList(), listOf("a", "b")))
        assertFalse(noServiceChecked(listOf("a"), listOf("a", "b")))
        // Typed by hand, an empty list still means all services.
        assertFalse(noServiceChecked(listOf(""), emptyList()))
        assertFalse(noServiceChecked(emptyList(), emptyList()))
    }

    @Test
    fun anAppWithAllServicesStartsWithEveryListedServiceChecked() {
        val listed = listOf("a", "b", "c")
        val checked = initiallyChecked(emptyList(), listed)
        assertEquals(setOf("a", "b", "c"), checked)
        // Saving it unchanged keeps all services and the scope on.
        assertEquals(emptyList<String>(), servicesToSave(checked, listed))
        assertEquals(false, noServiceChecked(checked, listed))
        assertEquals(setOf("b"), initiallyChecked(listOf("b"), listed))
    }
}
