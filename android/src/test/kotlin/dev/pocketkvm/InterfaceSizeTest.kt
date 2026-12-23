package dev.pocketkvm

import android.content.res.Configuration
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = PocketApp::class, qualifiers = "w411dp-h891dp-420dpi")
class InterfaceSizeTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun `picking a size changes the app at once, menus included, and it stays when the phone turns`() {
        val app = ApplicationProvider.getApplicationContext<PocketApp>()
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            fun dpi(): Int { var d = 0; s.onActivity { d = it.resources.configuration.densityDpi }; return d }
            fun height(text: String): Float { rule.waitForIdle(); return rule.onNodeWithText(text).fetchSemanticsNode().size.height.toFloat() }
            fun pick(from: String, to: String): Float {
                rule.onNodeWithText("Size of buttons and text").performScrollTo()
                rule.onNodeWithText(from).performClick()
                return height("125%").also { rule.onNodeWithText(to).performClick(); rule.waitForIdle() }
            }
            rule.onNodeWithContentDescription("App settings").performClick()
            val label = height("App settings")
            val menu = pick("100%", "150%")

            assertEquals(150, app.settings.flow.value.interfaceSize)
            assertEquals(630, dpi())
            assertEquals("still on the same page", 1.5f, height("App settings") / label, .06f)
            s.onActivity { a -> a.onConfigurationChanged(Configuration(a.resources.configuration).apply { orientation = Configuration.ORIENTATION_LANDSCAPE }) }
            assertEquals(630, dpi())

            assertEquals("the menu too", 1.5f, pick("150%", "100%") / menu, .06f)
            assertEquals(420, dpi())
            assertEquals(label, height("App settings"), 1f)
        }
    }
}
