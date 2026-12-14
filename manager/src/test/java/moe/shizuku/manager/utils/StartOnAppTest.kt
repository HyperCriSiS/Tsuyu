package moe.shizuku.manager.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartOnAppTest {

    private val chosen = setOf("com.example.one", "com.example.two")

    private fun shouldStart(
        enabled: Boolean = true,
        serverDown: Boolean = true,
        canStartInBackground: Boolean = true,
        opened: Collection<String> = listOf("com.example.one"),
        chosen: Set<String> = this.chosen
    ) = StartOnApp.shouldStart(enabled, serverDown, canStartInBackground, opened, chosen)

    @Test
    fun chosenAppStartsTheServer() {
        assertTrue(shouldStart())
        assertTrue(shouldStart(opened = listOf("com.example.other", "com.example.two")))
    }

    @Test
    fun otherAppsDoNot() {
        assertFalse(shouldStart(opened = listOf("com.example.other")))
        assertFalse(shouldStart(opened = emptyList()))
        assertFalse(shouldStart(chosen = emptySet()))
    }

    @Test
    fun nothingStartsWhileTheSettingIsOff() {
        assertFalse(shouldStart(enabled = false))
    }

    @Test
    fun runningOrStartingServerIsLeftAlone() {
        assertFalse(shouldStart(serverDown = false))
    }

    @Test
    fun startNeedsABackgroundPath() {
        assertFalse(shouldStart(canStartInBackground = false))
    }
}
