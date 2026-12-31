package moe.shizuku.manager.authorization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rikka.shizuku.TsuyuConstants
import rikka.shizuku.server.Scopes

class ScopeTemplatesTest {

    private val limited = ScopeTemplate("Launcher", TsuyuConstants.SCOPE_PACKAGES, listOf("android.content.pm.IPackageManager"))

    private fun builtIn(id: String) = ScopeTemplates.BUILT_IN.first { it.id == id }

    @Test
    fun `the built-in templates hold what their names say`() {
        assertEquals(listOf("everything", "no_shell", "app_management"), ScopeTemplates.BUILT_IN.map { it.id })
        assertEquals(Scopes.ALL, builtIn("everything").scopes)
        assertTrue(builtIn("everything").services.isEmpty())
        assertEquals(Scopes.ALL - TsuyuConstants.SCOPE_SHELL - TsuyuConstants.SCOPE_USER_SERVICE, builtIn("no_shell").scopes)
        assertTrue(builtIn("no_shell").services.isEmpty())
        val apps = builtIn("app_management")
        assertEquals(
            TsuyuConstants.SCOPE_BINDER or TsuyuConstants.SCOPE_PACKAGES or TsuyuConstants.SCOPE_INSTALL or
                TsuyuConstants.SCOPE_APP_OPS or TsuyuConstants.SCOPE_PERMISSIONS or TsuyuConstants.SCOPE_EVENT_PACKAGES,
            apps.scopes
        )
        // With the system services scope, the services must be named, or the app could call all of them.
        assertTrue(apps.services.isNotEmpty() && apps.services.size <= 32)
        assertTrue("android.content.pm.IPackageManager" in apps.services)
    }

    @Test
    fun `what is stored is read back`() {
        val templates = listOf(limited, ScopeTemplate("All \"of\" it", Scopes.ALL))
        assertEquals(templates, ScopeTemplates.decode(ScopeTemplates.encode(templates)))
        assertEquals(emptyList<ScopeTemplate>(), ScopeTemplates.decode(ScopeTemplates.encode(emptyList())))
    }

    @Test
    fun `what does not fit is left out`() {
        assertEquals(emptyList<ScopeTemplate>(), ScopeTemplates.decode(null))
        assertEquals(emptyList<ScopeTemplate>(), ScopeTemplates.decode("{"))
        assertEquals(emptyList<ScopeTemplate>(), ScopeTemplates.decode("{}"))
        for (bad in listOf(
            """{"scopes":1}""", """{"name":"","scopes":1}""", """{"name":5,"scopes":1}""", """{"name":"${"x".repeat(51)}","scopes":1}""",
            """{"name":"a"}""", """{"name":"a","scopes":"1"}""", """{"name":"a","scopes":-1}""", """{"name":"a","scopes":${Scopes.ALL + 1}}""",
            """{"name":"a","scopes":1,"services":"x"}""", """{"name":"a","scopes":1,"services":[1]}""", """{"name":"a","scopes":1,"services":[" "]}""",
            """{"name":"a","scopes":1,"services":[${(1..513).joinToString { "\"s$it\"" }}]}""", "5",
        )) assertEquals(bad, listOf(ScopeTemplate("ok", 1)), ScopeTemplates.decode("""[$bad,{"name":" ok ","scopes":1}]"""))
        // The first of a name counts, and there is a limit.
        assertEquals(listOf(ScopeTemplate("a", 1)), ScopeTemplates.decode("""[{"name":"a","scopes":1},{"name":"a","scopes":2}]"""))
        assertEquals(50, ScopeTemplates.decode((1..60).joinToString(",", "[", "]") { """{"name":"t$it","scopes":1}""" }).size)
    }

    @Test
    fun `saving replaces a template of the same name`() {
        val other = ScopeTemplate("Other", 1)
        assertEquals(listOf(other, limited.copy(scopes = 3)), ScopeTemplates.withSaved(listOf(limited, other), limited.copy(scopes = 3)))
        assertEquals(listOf(limited, other), ScopeTemplates.withSaved(listOf(limited), other))
        val full = (1..50).map { ScopeTemplate("t$it", 1) }
        // Nothing is dropped: the dialog offers no new one when it is full.
        assertTrue(ScopeTemplates.isFull(full))
        assertFalse(ScopeTemplates.isFull(full.drop(1)))
    }

    @Test
    fun `a name is taken only by another template`() {
        val all = listOf(limited, ScopeTemplate("Other", 3))
        fun taken(old: String?, name: String) = ScopeTemplates.nameTaken(all, old, name, listOf("No shell"))
        assertTrue(taken(null, "Other"))
        assertTrue(taken("Launcher", "Other"))
        // Names that only differ by case look the same in the list, and so do the built-in ones.
        assertTrue(taken(null, "other"))
        assertTrue(taken(null, "no shell"))
        // Its own name, also with another case, and a free one.
        assertFalse(taken("Other", "Other"))
        assertFalse(taken("Other", "OTHER"))
        assertFalse(taken(null, "New"))
        // From before the built-in names counted.
        assertFalse(ScopeTemplates.nameTaken(listOf(ScopeTemplate("No shell", 1)), "No shell", "No shell", listOf("No shell")))
    }

    @Test
    fun `a pasted name fits on one line`() {
        assertEquals("My own template", ScopeTemplates.cleanName(" My\nown \t template\n"))
        assertEquals("", ScopeTemplates.cleanName(" \n "))
    }

    @Test
    fun `an edited template keeps its place and a new name replaces another of that name`() {
        val other = ScopeTemplate("Other", 3)
        val third = ScopeTemplate("Third", 5)
        val all = listOf(limited, other, third)
        assertEquals(listOf(limited, other.copy(scopes = 1), third), ScopeTemplates.withEdited(all, "Other", other.copy(scopes = 1)))
        assertEquals(listOf(limited, ScopeTemplate("Renamed", 3), third), ScopeTemplates.withEdited(all, "Other", ScopeTemplate("Renamed", 3)))
        assertEquals(listOf(limited, ScopeTemplate("Third", 3)), ScopeTemplates.withEdited(all, "Other", ScopeTemplate("Third", 3)))
        // A new one, or one that is gone meanwhile, is added like a saved one.
        assertEquals(all + ScopeTemplate("New", 1), ScopeTemplates.withEdited(all, null, ScopeTemplate("New", 1)))
        assertEquals(listOf(limited, third, other.copy(scopes = 1)), ScopeTemplates.withEdited(all, "Gone", other.copy(scopes = 1)))
    }

    @Test
    fun `the setting for new apps names a template`() {
        val noShell = builtIn("no_shell")
        assertEquals(noShell.scopes to noShell.services, ScopeTemplates.resolve(ScopeTemplates.value(noShell), emptyList()))
        assertEquals(limited.scopes to limited.services, ScopeTemplates.resolve(ScopeTemplates.value(limited), listOf(limited)))
        // A template of the user never stands for a built-in one of the same name.
        assertNull(ScopeTemplates.resolve("builtin:Launcher", listOf(limited)))
        assertNull(ScopeTemplates.resolve(ScopeTemplates.value(limited), emptyList()))
        assertNull(ScopeTemplates.resolve(null, listOf(limited)))
        assertNull(ScopeTemplates.resolve("", listOf(limited)))
    }

    @Test
    fun `only an app that never had access or scopes of its own gets the template for new apps`() {
        val template = limited.scopes to limited.services
        val unlimited = Scopes.ALL to emptyList<String>()
        assertEquals(template, ScopeTemplates.forNewApp(false, unlimited, template))
        // An app the user chose everything for is stored like a new one: only the marker tells them apart.
        assertNull(ScopeTemplates.forNewApp(true, unlimited, template))
        assertNull(ScopeTemplates.forNewApp(true, TsuyuConstants.SCOPE_SHELL to emptyList(), template))
        assertNull(ScopeTemplates.forNewApp(false, unlimited, null))
        // Nothing to write.
        assertNull(ScopeTemplates.forNewApp(false, template, template))
        assertEquals("com.example.app:10123", ScopeTemplates.knownKey("com.example.app", 10123))
    }

    @Test
    fun `a stored name with invisible characters still finds its template`() {
        val stored = "My\u00a0own\u200f template"
        val template = ScopeTemplate(ScopeTemplates.cleanName(stored), 3)
        assertEquals(3, ScopeTemplates.resolve("user:$stored", listOf(template))?.first)
    }
}
