package forage.core.profile

import forage.core.PlatformId
import forage.core.db.ForageDatabase
import forage.core.metadata.memoryDatabase
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Profiles as tastes: Everything holds every like; a taste can be made from videos, renamed, given an emoji. */
class TastesTest {
    private fun id(s: String) = PlatformId.youtube(s)

    @Test
    fun `a like in a taste is a like in Everything too, but taking it back there leaves Everything's`() {
        val store = ProfileStore(memoryDatabase())
        val everything = store.profile()
        val learning = store.profile("Learning")
        store.like(learning, id("a"))
        assertEquals(listOf(id("a")), store.entries(everything, VideoState.LIKED).map { it.video })
        store.mark(learning, listOf(id("a")), null)
        assertEquals(emptyList(), store.entries(learning).map { it.video })
        assertEquals(listOf(id("a")), store.entries(everything, VideoState.LIKED).map { it.video })
        // "Not interested" stays the taste's own.
        store.notInterested(learning, id("b"))
        assertTrue(store.entries(everything).none { it.video == id("b") })
    }

    @Test
    fun `a taste made from videos holds them, with its emoji, renaming keeps its likes, and Everything keeps its name`() {
        val store = ProfileStore(memoryDatabase())
        val everything = store.profile()
        val cooking = store.createWith("Cooking", "🍳", listOf(id("c1"), id("c2")))
        assertEquals("🍳 Cooking", cooking.label)
        assertEquals(setOf(id("c1"), id("c2")), store.entries(cooking, VideoState.LIKED).map { it.video }.toSet())
        assertEquals(setOf(id("c1"), id("c2")), store.entries(everything, VideoState.LIKED).map { it.video }.toSet())
        val renamed = store.rename(cooking, "Baking")
        assertEquals(2, store.entries(renamed, VideoState.LIKED).size)
        assertEquals("🍳", store.find("Baking")!!.emoji)
        assertEquals("Everything", everything.label)
        assertFailsWith<IllegalArgumentException> { store.rename(everything, "Mine") }
    }

    @Test
    fun `upgrading copies likes of earlier tastes into Everything, keeping what it decided`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        ForageDatabase.Schema.create(driver)
        driver.execute(null, "ALTER TABLE profile DROP COLUMN emoji", 0)
        driver.execute(null, "INSERT INTO profile (id, name, created_at) VALUES (1, 'Default', 0), (2, 'Evening', 0)", 0)
        driver.execute(
            null,
            "INSERT INTO profile_video VALUES (2, 'youtube:aaaaaaaaaaa', 'liked', 1, 'manual', 5), " +
                "(2, 'youtube:bbbbbbbbbbb', 'liked', 1, 'manual', 6), (1, 'youtube:bbbbbbbbbbb', 'not_interested', 1, 'manual', 7)",
            0,
        )
        ForageDatabase.Schema.migrate(driver, 22, 23)
        val store = ProfileStore(ForageDatabase(driver))
        val everything = store.profile()
        assertEquals(listOf(id("aaaaaaaaaaa")), store.entries(everything, VideoState.LIKED).map { it.video })
        assertEquals(listOf(id("bbbbbbbbbbb")), store.entries(everything, VideoState.NOT_INTERESTED).map { it.video })
    }
}
