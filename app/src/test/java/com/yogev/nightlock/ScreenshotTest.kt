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
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import android.graphics.BitmapFactory
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the screens as phone-sized PNGs under build/screenshots so the UI can be reviewed without a device.
 * The README images in docs/ are copies of these.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun save(name: String, node: androidx.compose.ui.test.SemanticsNodeInteraction = rule.onRoot(), cropScrim: Boolean = false) {
        // App icons load on a background thread; give them a moment.
        repeat(3) { Thread.sleep(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.waitForIdle() }
        var bmp = node.captureToImage().asAndroidBitmap()
        if (cropScrim) {
            // A bottom sheet captured on its own has an empty (black) scrim above it.
            val top = (0 until bmp.height).first { android.graphics.Color.alpha(bmp.getPixel(bmp.width / 2, it)) > 0 &&
                bmp.getPixel(bmp.width / 2, it) and 0xFFFFFF != 0 }
            bmp = Bitmap.createBitmap(bmp, 0, top, bmp.width, bmp.height - top)
        }
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Before fun fakeMap() {
        com.yogev.nightlock.ui.fakeMapSnapshot =
            javaClass.classLoader!!.getResourceAsStream("home_map.png").use { BitmapFactory.decodeStream(it) }
    }
    @After fun clearFakeMap() { com.yogev.nightlock.ui.fakeMapSnapshot = null }

    /** Next 6:30 AM, so the lock screen shows a realistic wake-up time. */
    private fun nextWake() = Schedule.nextAt(System.currentTimeMillis(), 6 * 60 + 30)

    private fun configure() {
        val st = Store(ctx)
        st.settings = Settings(23 * 60, 6 * 60 + 30, 32.0790, 34.7760, 150, 24, true)
        st.configured = true
        st.lastFixLat = 32.0794; st.lastFixLon = 34.7765; st.lastFixAccuracy = 12f
        st.lastFixTime = System.currentTimeMillis()
    }

    /** Maximum mode: NightLock is the device owner. */
    private fun protect() {
        val dpm = ctx.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        org.robolectric.Shadows.shadowOf(dpm).setDeviceOwner(android.content.ComponentName(ctx, AdminReceiver::class.java))
    }

    /** A launcher-style icon: a colored circle with a white letter. */
    private fun icon(color: Int, letter: String): android.graphics.drawable.Drawable {
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawCircle(size / 2f, size / 2f, size / 2f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = android.graphics.Color.WHITE; textSize = size * 0.5f; textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        c.drawText(letter, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
        return android.graphics.drawable.BitmapDrawable(ctx.resources, bmp)
    }

    private fun installApp(pkg: String, label: String, color: Int) {
        val ai = android.content.pm.ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = label; flags = 0 }
        val pi = android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = ai }
        val spm = org.robolectric.Shadows.shadowOf(ctx.packageManager)
        spm.installPackage(pi)
        spm.setApplicationIcon(pkg, icon(color, label.take(1)))
    }

    private fun withApps() {
        installApp("com.android.dialer", "Phone", 0xFF1E8E3E.toInt())
        installApp("com.example.music", "Music", 0xFFE8710A.toInt())
        installApp("com.example.maps", "Maps", 0xFF1A73E8.toInt())
        installApp("com.example.social", "Social", 0xFFD93025.toInt())
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.telecom.TelecomManager::class.java))
            .setDefaultDialerPackage("com.android.dialer")
        Store(ctx).settings = Store(ctx).settings.copy(allowedApps = setOf(Settings.DIALER, "com.example.music"))
    }

    @Test fun setup_light() { rule.setContent { NightLockTheme(dark = false) { MainScreen() } }; save("1_setup") }

    @Test fun protected_dark() {
        configure(); protect()
        rule.setContent { NightLockTheme(dark = true) { MainScreen() } }
        save("2_main")
    }

    @Test fun lock_screen() {
        configure(); withApps()
        Store(ctx).lockedUntil = nextWake()
        rule.setContent { NightLockTheme(dark = true) { LockScreen(onEmergency = {}, onUnlocked = {}) } }
        save("3_lock_screen")
    }

    @Test fun apps_and_rules() {
        configure(); protect(); withApps()
        rule.setContent { NightLockTheme(dark = false) { MainScreen() } }
        rule.onNodeWithText("Rules").performScrollTo()
        save("4_apps")
    }

    @Test fun cooldown_sheet() {
        configure()
        rule.setContent { NightLockTheme(dark = false) { MainScreen() } }
        rule.onNodeWithText("Change cool-down").performScrollTo().performClick()
        rule.onNodeWithText("3 h").performClick()
        save("5_cooldown", rule.onAllNodes(isDialog()).onFirst(), cropScrim = true)
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        // The row now shows the picked value (it goes into the draft until Save).
        rule.onNodeWithText("3 h").assertExists()
    }

    @Test fun block_mode_lock_screen() {
        configure(); withApps()
        val st = Store(ctx)
        st.settings = st.settings.copy(blockMode = true, blockedApps = setOf("com.example.social"))
        st.lockedUntil = nextWake()
        rule.setContent { NightLockTheme(dark = true) { LockScreen(onEmergency = {}, onUnlocked = {}) } }
        save("6_blocked")
    }
}
