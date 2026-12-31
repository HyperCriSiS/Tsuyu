package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Test

class LabelWithUserTest {

    @Test
    fun ownUserIsNotNamed() = assertEquals("App", labelWithUser("App", 0, 0) { "Owner" })

    @Test
    fun otherUserIsNamed() = assertEquals("App - Work (10)", labelWithUser("App", 10, 0) { "Work" })

    @Test
    fun userWithoutANameHasItsNumber() = assertEquals("App (10)", labelWithUser("App", 10, 0) { null })
}
