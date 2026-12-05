package com.dazix.caelis.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
