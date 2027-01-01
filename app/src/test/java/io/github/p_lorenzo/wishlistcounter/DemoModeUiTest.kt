package io.github.p_lorenzo.wishlistcounter

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.work.Configuration
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Robolectric creates the application before the provider that normally initializes WorkManager. */
class DemoTestApplication : WishlistApplication(), Configuration.Provider {
    override val workManagerConfiguration = Configuration.Builder().build()
}

/** Walks the path a store reviewer takes: no key, no games, no network. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = DemoTestApplication::class, qualifiers = "w411dp-h891dp-xhdpi")
class DemoModeUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun waitFor(text: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Saved under build/ for visual inspection; not compared against a baseline. */
    private fun capture(name: String) {
        val file = File("build/reports/demo-ui/$name.png").apply { parentFile!!.mkdirs() }
        compose.waitForIdle()
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun `every report is reachable without a key and the demo can be removed`() {
        waitFor("Explore with demo data")
        capture("start")
        compose.onNodeWithText("Explore with demo data").performClick()
        waitFor("Demo data · fictional games")
        waitFor("Derived wishlist balance")
        capture("wishlists")
        compose.onNodeWithText("Sales & $").performClick()
        waitFor("Sales & revenue trend")
        capture("sales")
        compose.onNodeWithText("Community").performClick()
        waitFor("Recent player reviews")
        capture("community")
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Privacy policy").performScrollTo().assertIsDisplayed()
        capture("settings")
        compose.onNodeWithText("Exit demo").performClick()
        waitFor("Explore with demo data")
    }
}
