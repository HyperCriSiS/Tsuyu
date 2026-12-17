package moe.shizuku.manager.home

import org.junit.Assert.assertEquals
import org.junit.Test
import rikka.shizuku.TsuyuConstants

class ScopesDialogTest {

    @Test
    fun servicesAreReadOnePerLine() {
        assertEquals(
            listOf("android.content.pm.IPackageManager", "com.android.internal.app.IAppOpsService"),
            parseServices(" android.content.pm.IPackageManager \n\n\tcom.android.internal.app.IAppOpsService\nandroid.content.pm.IPackageManager\n")
        )
        assertEquals(emptyList<String>(), parseServices(" \n "))
    }

    @Test
    fun tooLongAndTooManyLinesAreLeftOut() {
        assertEquals(listOf("a"), parseServices("a\n" + "x".repeat(201)))
        assertEquals(32, parseServices((1..40).joinToString("\n") { "service$it" }).size)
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
        assertEquals(0 to 9, scopeCount(0))
        assertEquals(9 to 9, scopeCount(-1))
        assertEquals(2 to 9, scopeCount(TsuyuConstants.SCOPE_SHELL or TsuyuConstants.SCOPE_SETTINGS))
    }
}
