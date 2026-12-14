package moe.shizuku.manager

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutomationMigrationTest {

    @Test
    fun aTokenKeepsTheIntentsOn() {
        assertEquals(true, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, "token", false))
    }

    @Test
    fun withoutATokenTheIntentsAreOff() {
        assertEquals(false, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, null, false))
        assertEquals(false, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, "", false))
    }

    @Test
    fun aStoredChoiceIsNeverOverwritten() {
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DISABLED, "token", false))
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_ENABLED, null, false))
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_ENABLED, null, true))
    }

    @Test
    fun aRestoredTokenSwitchesTheIntentsOnAfterTheMigrationSwitchedThemOff() {
        assertEquals(true, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DISABLED, "token", true))
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DISABLED, null, true))
    }
}
