package com.yogev.nightlock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class ChangesTest {
    private val active = Settings(allowedApps = setOf(Settings.DIALER, "com.whatsapp"))

    @Test fun removingAnApp_isImmediate_andNeedsNoCooldown() {
        val draft = active.copy(allowedApps = setOf(Settings.DIALER))
        assertEquals(draft, Changes.immediatePart(active, draft))
        assertFalse(Changes.needsCooldown(active, draft))
    }

    @Test fun addingAnApp_waitsForCooldown() {
        val draft = active.copy(allowedApps = active.allowedApps + "com.spotify.music")
        assertEquals(active, Changes.immediatePart(active, draft))
        assertTrue(Changes.needsCooldown(active, draft))
    }

    @Test fun mixed_removalNow_additionLater() {
        val draft = active.copy(allowedApps = setOf(Settings.DIALER, "com.spotify.music"))
        assertEquals(setOf(Settings.DIALER), Changes.immediatePart(active, draft).allowedApps)
        assertTrue(Changes.needsCooldown(active, draft))
    }

    @Test fun otherSettings_stillWaitForCooldown() {
        val draft = active.copy(startMin = 60)
        assertEquals(active, Changes.immediatePart(active, draft))
        assertTrue(Changes.needsCooldown(active, draft))
    }

    @Test fun blockList_addingIsImmediate_removingWaits() {
        val b = Settings(blockMode = true, blockedApps = setOf("com.game"))
        val added = b.copy(blockedApps = b.blockedApps + "com.video")
        assertFalse(Changes.needsCooldown(b, added))
        assertEquals(added, Changes.immediatePart(b, added))
        val removed = b.copy(blockedApps = emptySet())
        assertTrue(Changes.needsCooldown(b, removed))
        assertEquals(b, Changes.immediatePart(b, removed))
    }

    @Test fun switchingMode_waitsForCooldown_inBothDirections() {
        assertTrue(Changes.needsCooldown(active, active.copy(blockMode = true)))
        val b = Settings(blockMode = true)
        assertTrue(Changes.needsCooldown(b, b.copy(blockMode = false)))
    }

    @Test fun oldSavedSettings_defaultToPhoneAppExcluded() {
        val old = """{"startMin":1380,"endMin":390,"homeLat":1.0,"homeLon":2.0,"radiusM":150,"cooldownHours":24}"""
        assertEquals(setOf(Settings.DIALER), Settings.fromJson(old).allowedApps)
        assertEquals(active, Settings.fromJson(active.toJson()))
        assertEquals(false, Settings.fromJson(old).blockMode)
        val b = Settings(blockMode = true, blockedApps = setOf("com.game", Settings.DIALER))
        assertEquals(b, Settings.fromJson(b.toJson()))
    }
}
