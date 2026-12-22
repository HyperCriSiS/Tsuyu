package moe.shizuku.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenAppsTest {

    private fun user(id: Int = 0, hidden: Boolean = false, suspended: Boolean = false, enabled: Int = 0, installed: Boolean = true) =
        "    User $id: ceDataInode=1 deDataInode=2 installed=$installed hidden=$hidden suspended=$suspended " +
            "distractionFlags=0 stopped=true notLaunched=true enabled=$enabled instant=false virtual=false quarantined=false\n"

    private fun app(name: String, state: String, system: Boolean = false) =
        "  Package [$name] (ba46134):\n    flags=[ ${if (system) "SYSTEM " else ""}HAS_CODE ALLOW_BACKUP ]\n$state"

    private fun suspender(name: String) = "    Suspend params:\n      suspendingPackage=$name dialogInfo=null quarantined=false\n"
    private fun disabler(name: String) = "      lastDisabledCaller: $name\n"

    private fun parse(vararg apps: String) = FrozenApps.parse("Packages:\n" + apps.joinToString(""))

    @Test
    fun findsWhatToolsDidAndWho() {
        val found = parse(
            app("com.example.plain", user()),
            app("com.example.suspended", user(suspended = true) + suspender("<0>com.android.shell")),
            app("com.example.byroot", user(suspended = true) + suspender("<0>root")),
            app("com.example.disabled", user(enabled = 3) + disabler("shell:1000")),
            app("com.example.bytool", user(enabled = 2) + disabler("org.sample.freezer")),
            app("com.example.byname", user(suspended = true) + suspender("<0>org.sample.freezer")),
            app("com.example.hidden", user(hidden = true)),
        )
        assertEquals(listOf(
            FrozenApp("com.example.suspended", 0, suspendedBy = setOf("adb")),
            FrozenApp("com.example.byroot", 0, suspendedBy = setOf("root")),
            FrozenApp("com.example.disabled", 0, disabledBy = "adb"),
            FrozenApp("com.example.bytool", 0, disabledBy = "org.sample.freezer", disabledByRoot = true),
            FrozenApp("com.example.byname", 0, suspendedBy = setOf("org.sample.freezer")),
            FrozenApp("com.example.hidden", 0, hidden = true),
        ), found)
        assertEquals(listOf(false, true, false, true, true, true), found.map { it.needsRoot })
    }

    @Test
    fun readsTheSuspenderOfAndroid9And10() {
        val old = user(suspended = true).replace("distractionFlags", "suspendingPackage=com.android.shell dialogMessage=null distractionFlags")
        assertEquals(listOf(FrozenApp("com.example.app", 0, suspendedBy = setOf("adb"))), parse(app("com.example.app", old)))
    }

    @Test
    fun findsWhatAndroid7And8SayNoNameFor() {
        val app = parse(app("com.example.app", user(suspended = true))).single()
        assertEquals(setOf(""), app.suspendedBy)
        assertFalse(app.needsRoot)
    }

    @Test
    fun leavesOutWhatTheSystemTurnedOff() {
        assertTrue(parse(
            app("com.google.android.apps.wellbeing", user(), system = true),
            app("com.android.settings", user(), system = true),
            app("com.example.settings", user(enabled = 3) + disabler("com.android.settings")),
            app("com.example.android", user(enabled = 2) + disabler("android")),
            app("com.example.itself", user(enabled = 2) + disabler("com.example.itself")),
            app("com.example.limit", user(suspended = true) + suspender("<0>com.google.android.apps.wellbeing")),
            // On again, or not installed for the user: the old name says nothing.
            app("com.example.again", user(enabled = 1) + disabler("shell:2000")),
            app("com.example.removed", user(enabled = 3, installed = false) + disabler("shell:2000")),
        ).isEmpty())
    }

    @Test
    fun keepsTheUsersApart() {
        val found = parse(app("com.example.app",
            user(0) + user(10, suspended = true, enabled = 3) + suspender("<0>com.android.shell") + disabler("shell:2000")))
        assertEquals(listOf(FrozenApp("com.example.app", 10, setOf("adb"), "adb")), found)
        assertFalse(found[0].needsRoot)
    }

    @Test
    fun stopsAtTheReplacedSystemApps() {
        val frozen = app("com.example.app", user(enabled = 3) + disabler("shell:2000"))
        assertEquals(1, FrozenApps.parse("Packages:\n$frozen\nHidden system packages:\n$frozen").size)
        assertTrue(FrozenApps.parse("").isEmpty())
    }
}
