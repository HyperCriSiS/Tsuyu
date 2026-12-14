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
        assertEquals(true, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, "token"))
    }

    @Test
    fun withoutATokenTheIntentsAreOff() {
        assertEquals(false, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, null))
        assertEquals(false, ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DEFAULT, ""))
    }

    @Test
    fun aStoredChoiceIsNeverOverwritten() {
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_DISABLED, "token"))
        assertNull(ShizukuSettings.automationIntentsAfterUpdate(COMPONENT_ENABLED_STATE_ENABLED, null))
    }
}
