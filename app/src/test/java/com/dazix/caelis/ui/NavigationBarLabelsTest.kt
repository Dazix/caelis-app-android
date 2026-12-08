package com.dazix.caelis.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * With the forecast the bottom bar has five places, and every label has to stay whole on a narrow
 * phone in every language: an ellipsized "Intervalo…" names nothing. Laid out at 360 dp (the
 * narrowest common phone width) with real text layout; [AppNavigationShell] makes the bar scroll
 * sideways rather than squeeze a label, and this proves the result.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavigationBarLabelsTest(private val language: String) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages() = listOf("en", "cs", "sk", "pl", "de").map { arrayOf<Any>(it) }
    }

    @get:Rule
    val composeTestRule = createComposeRule()

    /**
     * With the forecast added, Settings was the last item of the scrolling row and lay past the right
     * edge on a narrow phone, with nothing to say it was there. It is pinned outside the scrolling part
     * now: whole, inside the window and at least a touch target wide, whatever the labels need.
     */
    @Test
    fun `settings is fully on screen without scrolling on a 360 dp phone`() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h780dp")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        showBar()
        val settings = context.getString(NavigationDestination.SETTINGS.labelRes)
        // The item merges its icon's description, so this is the clickable item itself.
        val item = composeTestRule.onNode(hasClickAction() and hasContentDescription(settings))
            .fetchSemanticsNode().boundsInRoot
        val windowPx = with(composeTestRule.density) { 360.dp.toPx() }
        val minTargetPx = with(composeTestRule.density) { 48.dp.toPx() }
        assertTrue(
            "[$language] Settings item at $item is cut off (window 0..$windowPx) or under 48 dp",
            item.left >= 0f && item.right <= windowPx + 0.5f && item.width >= minTargetPx,
        )
    }

    /**
     * Settings has no label, and a label-less item centres its icon in the bar: the gear stood between
     * the other icons and their labels. It reserves the label's line, so the icons form one row.
     */
    @Test
    fun `the settings icon is level with the other icons`() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h780dp")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        showBar()
        fun iconCentre(destination: NavigationDestination) = composeTestRule
            .onNode(hasContentDescription(context.getString(destination.labelRes)), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center.y
        val reference = iconCentre(NavigationDestination.SESSION)
        val settings = iconCentre(NavigationDestination.SETTINGS)
        assertTrue(
            "[$language] Settings icon centre at y=$settings, the other icons at y=$reference",
            kotlin.math.abs(settings - reference) <= 1f,
        )
    }

    private fun showBar() {
        composeTestRule.setContent {
            CaelisTheme(darkTheme = true) {
                Box(Modifier.width(360.dp)) {
                    AppNavigationShell(current = Screen.HOME, onNavigate = {}, enabled = true) {
                        LocalNavigationBar.current?.invoke() ?: Text("no bar")
                    }
                }
            }
        }
    }

    @Test
    fun `no navigation label is ellipsized on a 360 dp phone`() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h780dp")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        composeTestRule.setContent {
            CaelisTheme(darkTheme = true) {
                Box(Modifier.width(360.dp)) {
                    AppNavigationShell(current = Screen.HOME, onNavigate = {}, enabled = true) {
                        LocalNavigationBar.current?.invoke() ?: Text("no bar")
                    }
                }
            }
        }
        val labelled = NavigationDestination.entries.filter { it != NavigationDestination.SETTINGS }
        for (destination in labelled) {
            val label = context.getString(destination.labelRes)
            val node = composeTestRule.onAllNodesWithText(label).fetchSemanticsNodes().first()
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val layout = results.single()
            assertTrue(
                "[$language] '$label' is cut off: layout ${layout.size}, constraints ${layout.layoutInput.constraints}, " +
                    "needs ${layout.multiParagraph.intrinsics.maxIntrinsicWidth}, ellipsized ${layout.isLineEllipsized(0)}, lines ${layout.lineCount}",
                // The width the text needs against the room it was given. Not hasVisualOverflow (it also
                // reports the label style's trimmed line height) nor didOverflowWidth (it compares the
                // rounded pixel size with the fractional paragraph width and trips on 86 < 86.3), nor the
                // paragraph width, which is the box width whatever the text needs.
                layout.multiParagraph.intrinsics.maxIntrinsicWidth <= layout.layoutInput.constraints.maxWidth &&
                    !layout.isLineEllipsized(0) && layout.lineCount == 1,
            )
        }
    }
}
