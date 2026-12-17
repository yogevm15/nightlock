package com.yogev.nightlock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Random edits: whatever you change, the part that applies right away can only make things stricter. */
class ChangesPropertyTest {
    private val apps = listOf(Settings.DIALER, "a", "b", "c", "d")
    private val places = listOf(Place("Home", 1.0, 1.0), Place("Home", 1.0, 1.0, 300), Place("Mom", 2.0, 2.0), Place("Gym", 3.0, 3.0))

    private fun Random.subset(l: List<String>) = l.filter { nextBoolean() }.toSet()
    private fun Random.settings() = Settings(
        startMin = nextInt(1440), endMin = nextInt(1440),
        places = places.filter { nextBoolean() },
        cooldownHours = listOf(0, 1, 24, 168)[nextInt(4)],
        unlockOnLeave = nextBoolean(),
        allowedApps = subset(apps), blockMode = nextBoolean(), blockedApps = subset(apps),
    )

    @Test fun immediatePartIsNeverLooser() {
        val r = Random(42)
        repeat(20_000) {
            val active = r.settings(); val draft = r.settings()
            val now = Changes.immediatePart(active, draft)
            val ctx = "active=$active draft=$draft now=$now"
            // Unchanged unless stricter:
            assertEquals(ctx, active.startMin, now.startMin)
            assertEquals(ctx, active.endMin, now.endMin)
            assertEquals(ctx, active.cooldownHours, now.cooldownHours)
            assertEquals(ctx, active.unlockOnLeave, now.unlockOnLeave)
            assertEquals(ctx, active.blockMode, now.blockMode)
            // Stricter only:
            assertTrue(ctx, active.allowedApps.containsAll(now.allowedApps))
            assertTrue(ctx, now.blockedApps.containsAll(active.blockedApps))
            assertTrue(ctx, now.places.containsAll(active.places))
            // And it only takes what the draft asked for.
            assertTrue(ctx, (now.allowedApps - draft.allowedApps).isEmpty())
            assertTrue(ctx, (now.blockedApps - active.blockedApps - draft.blockedApps).isEmpty())
            assertTrue(ctx, (now.places - active.places.toSet() - draft.places.toSet()).isEmpty())
            // Nothing is lost: applying the immediate part then the draft (after the cool-down) ends at the draft.
            if (!Changes.needsCooldown(active, draft)) assertEquals(ctx, draft, now)
        }
    }

    @Test fun strictOnlyEdits_needNoCooldown() {
        val r = Random(7)
        repeat(5_000) {
            val active = r.settings()
            val draft = active.copy(
                allowedApps = active.allowedApps.filter { r.nextBoolean() }.toSet(),
                blockedApps = active.blockedApps + r.subset(apps),
                places = active.places + places.filter { r.nextBoolean() && it !in active.places },
            )
            assertFalse("$active -> $draft", Changes.needsCooldown(active, draft))
        }
    }

    @Test fun anyLooserEdit_needsCooldown() {
        val base = Settings(startMin = 1380, endMin = 390, places = listOf(places[0]), cooldownHours = 24,
            allowedApps = setOf(Settings.DIALER), blockedApps = setOf("a"))
        for (looser in listOf(
            base.copy(startMin = 1381), base.copy(endMin = 300), base.copy(cooldownHours = 0),
            base.copy(unlockOnLeave = false), base.copy(unlockOnLeave = true).let { base.copy(unlockOnLeave = !base.unlockOnLeave) },
            base.copy(allowedApps = setOf(Settings.DIALER, "b")), base.copy(blockedApps = emptySet()),
            base.copy(blockMode = true), base.copy(places = emptyList()), base.copy(places = listOf(places[1])),
            base.copy(places = listOf(places[0].copy(name = "House"))),
        )) assertTrue("$looser", Changes.needsCooldown(base, looser))
    }
}
