package com.yogev.nightlock

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.yogev.nightlock.ui.NightLockTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the screens as PNGs under build/screenshots so the UI can be reviewed without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun save(name: String) {
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun configure() {
        val st = Store(ctx)
        st.settings = Settings(23 * 60, 6 * 60 + 30, 32.0853, 34.7818, 150, 24, true)
        st.configured = true
        st.lastFixLat = 32.0860; st.lastFixLon = 34.7820; st.lastFixAccuracy = 12f
        st.lastFixTime = System.currentTimeMillis()
    }

    @Test fun setup_light() { rule.setContent { NightLockTheme(dark = false) { MainScreen() } }; save("1_first_run_light") }

    @Test fun configured_dark() {
        configure()
        Store(ctx).pending = Store(ctx).settings.copy(startMin = 22 * 60 + 30)
        Store(ctx).pendingApplyAt = System.currentTimeMillis() + 20 * 3_600_000L
        rule.setContent { NightLockTheme(dark = true) { MainScreen() } }
        save("2_configured_dark")
    }

    @Test fun cooldown_sheet() {
        configure()
        rule.setContent { NightLockTheme(dark = false) { MainScreen() } }
        rule.onNodeWithText("Change cool-down").performScrollTo().performClick()
        rule.onNodeWithText("3 h").performClick()
        rule.waitForIdle()
        val bmp = rule.onAllNodes(isDialog()).onFirst().captureToImage().asAndroidBitmap()
        File("build/screenshots/4_cooldown_sheet.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        // The row now shows the picked value (it goes into the draft until Save).
        rule.onNodeWithText("3 h").assertExists()
    }

    @Test fun lock_screen() {
        configure()
        Store(ctx).lockedUntil = System.currentTimeMillis() + 5 * 3_600_000L
        rule.setContent { NightLockTheme(dark = true) { LockScreen(onEmergency = {}, onUnlocked = {}) } }
        save("3_lock_screen")
    }
}
