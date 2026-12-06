package app.absentmotion.ui.home

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import app.absentmotion.library.AppSettings
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Scene
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import app.absentmotion.ui.theme.UiFontTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real app screens off-device (Robolectric + native graphics)
 * and writes PNGs for the README/docs. Run with:
 *   SCHNITT_SCREENSHOT_DIR=<output dir> ./gradlew :app:testFossDebugUnitTest --tests "*ScreenshotRenderTest*"
 * The editor screen is not covered: it needs the native ARM engine, which
 * cannot run on a desktop JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ScreenshotRenderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Am.palette = Palette.Schnitt
    }

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun settings() = AppSettings(appContext())

    private fun seedProjects(store: ProjectStore) {
        store.create(Scene.create("Neon Intro", 1080, 1920, 30, 0))
        store.create(Scene.create("Beat Edit", 1920, 1080, 30, 0))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun save(name: String) {
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(System.getenv("SCHNITT_SCREENSHOT_DIR") ?: "docs/screenshots")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved $name ${bitmap.width}x${bitmap.height}")
    }

    @Test
    fun homePhone() {
        val store = ProjectStore(appContext())
        seedProjects(store)
        composeRule.setContent {
            UiFontTheme(null) {
                HomeScreen(store = store, settings = settings(), onOpen = {})
            }
        }
        Thread.sleep(600)
        save("home")
    }

    @Test
    fun communityFeed() {
        composeRule.setContent {
            UiFontTheme(null) {
                SchnittSocialScreen(onImportFile = {})
            }
        }
        // Wait (best effort) for the first real posts to arrive.
        runCatching {
            composeRule.waitUntil(20_000) {
                composeRule.onAllNodesWithText("@", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        Thread.sleep(2_000)
        save("community")
    }

    @Test
    fun settingsPage() {
        composeRule.setContent {
            UiFontTheme(null) {
                SettingsPage(settings = settings(), onRestored = {}, onClose = {})
            }
        }
        Thread.sleep(400)
        save("settings")
    }

    @Config(qualifiers = "w1280dp-h800dp")
    @Test
    fun homeWide() {
        val store = ProjectStore(appContext())
        seedProjects(store)
        composeRule.setContent {
            UiFontTheme(null) {
                DeskHome(
                    store = store,
                    settings = settings(),
                    onOpen = {},
                    onExport = {},
                    imported = emptyList(),
                    onImportShown = {},
                    onImportFiles = {},
                    onHomeImport = { _, _ -> emptyList() },
                    onTemplate = {},
                    onTemplateProject = {},
                    onHistory = {},
                    onSettings = {},
                    changes = 0,
                    newTick = 0,
                )
            }
        }
        Thread.sleep(600)
        save("home-wide")
    }
}
