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

    /** Material icon glyphs (24-unit path data, Apache 2.0) for the fake apps' launcher icons. */
    private val glyphs = mapOf(
        "call" to "M20.01,15.38c-1.23,0 -2.42,-0.2 -3.53,-0.56 -0.35,-0.12 -0.74,-0.03 -1.01,0.24l-1.57,1.97c-2.83,-1.35 -5.48,-3.9 -6.89,-6.83l1.95,-1.66c0.27,-0.28 0.35,-0.67 0.24,-1.02 -0.37,-1.11 -0.56,-2.3 -0.56,-3.53 0,-0.54 -0.45,-0.99 -0.99,-0.99H4.19C3.65,3 3,3.24 3,3.99 3,13.28 10.73,21 20.01,21c0.71,0 0.99,-0.63 0.99,-1.18v-3.45c0,-0.54 -0.45,-0.99 -0.99,-0.99z",
        "music" to "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z",
        "place" to "M12,2C8.13,2 5,5.13 5,9c0,5.25 7,13 7,13s7,-7.75 7,-13c0,-3.87 -3.13,-7 -7,-7zM12,11.5c-1.38,0 -2.5,-1.12 -2.5,-2.5s1.12,-2.5 2.5,-2.5 2.5,1.12 2.5,2.5 -1.12,2.5 -2.5,2.5z",
        "chat" to "M20,2H4c-1.1,0 -1.99,0.9 -1.99,2L2,22l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,9h12v2H6V9zM14,14H6v-2h8v2zM18,8H6V6h12v2z",
    )

    /** A launcher-style icon: a colored circle (lighter at the top) with a white Material glyph. */
    private fun icon(color: Int, glyph: String): android.graphics.drawable.Drawable {
        val size = 192f
        val bmp = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val light = androidx.core.graphics.ColorUtils.blendARGB(color, android.graphics.Color.WHITE, 0.25f)
        val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(0f, 0f, 0f, size, light, color, android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawCircle(size / 2, size / 2, size / 2, bg)
        val path = androidx.core.graphics.PathParser.createPathFromPathData(glyphs.getValue(glyph))
        c.save(); c.translate(size * 0.25f, size * 0.25f); c.scale(size * 0.5f / 24f, size * 0.5f / 24f)
        c.drawPath(path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = android.graphics.Color.WHITE })
        c.restore()
        return android.graphics.drawable.BitmapDrawable(ctx.resources, bmp)
    }

    private fun installApp(pkg: String, label: String, color: Int, glyph: String) {
        val ai = android.content.pm.ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = label; flags = 0 }
        val pi = android.content.pm.PackageInfo().apply { packageName = pkg; applicationInfo = ai }
        val spm = org.robolectric.Shadows.shadowOf(ctx.packageManager)
        spm.installPackage(pi)
        spm.setApplicationIcon(pkg, icon(color, glyph))
    }

    private fun withApps() {
        installApp("com.android.dialer", "Phone", 0xFF1E8E3E.toInt(), "call")
        installApp("com.example.music", "Music", 0xFFE8710A.toInt(), "music")
        installApp("com.example.maps", "Maps", 0xFF1A73E8.toInt(), "place")
        installApp("com.example.social", "Social", 0xFFD93025.toInt(), "chat")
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
