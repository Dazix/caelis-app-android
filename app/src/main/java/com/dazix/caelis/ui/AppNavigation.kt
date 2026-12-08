package com.dazix.caelis.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBarDefaults
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R

/**
 * A top-level place in the app, as the navigation shows it.
 *
 * The labels are deliberately not the screen titles: a navigation label has one line to work with,
 * while a title has a whole app bar. Both exist as strings, and both are translated.
 */
enum class NavigationDestination(
    val screen: Screen,
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    SESSION(Screen.HOME, R.string.nav_short_home, AppIcons.Session),
    SUN_AR(Screen.SUN_AR, R.string.nav_short_sun_ar, AppIcons.SunAndMoon),
    NIGHT_SKY_AR(Screen.NIGHT_SKY_AR, R.string.nav_short_night_sky, AppIcons.NightSky),
    FORECAST(Screen.FORECAST, R.string.nav_short_forecast, AppIcons.Forecast),
    SETTINGS(Screen.SETTINGS, R.string.nav_short_settings, AppIcons.Settings),
    ;

    companion object {
        /**
         * The destination the given screen belongs to, or `null` for a screen that is pushed on top of
         * one rather than being a top-level place of its own — sub-screens reachable from home.
         */
        fun forScreen(screen: Screen): NavigationDestination? = entries.firstOrNull { it.screen == screen }
    }
}

/**
 * How the navigation reaches a screen's [ScreenScaffold].
 *
 * The shell decides *whether* there is a bottom bar (there is not, once the window is wide enough for
 * a rail) and the scaffold decides *where* it goes, so a screen never has to know which of the two it
 * is being shown inside.
 */
val LocalNavigationBar = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

/**
 * Below this the window gets a bottom navigation bar, at or above it a navigation rail down the side.
 *
 * 600dp is the Material breakpoint between compact and medium: a Pixel 7 Pro is ~412dp wide upright
 * and ~892dp on its side, so this is exactly the rotation the calibration flow depends on — and the
 * reason the app is no longer one long column on a landscape screen.
 */
internal val RailBreakpoint: Dp = 600.dp

internal fun wantsNavigationRail(width: Dp): Boolean = width >= RailBreakpoint

/** Space between rail items: the rail's own items sit flush and read as one cramped column. */
private val RailItemGap: Dp = 12.dp

@Composable
private fun RailItem(
    destination: NavigationDestination,
    current: Screen,
    onNavigate: (Screen) -> Unit,
) {
    val label = stringResource(destination.labelRes)
    val showLabel = destination != NavigationDestination.SETTINGS
    WideNavigationRailItem(
        selected = destination.screen == current,
        onClick = { onNavigate(destination.screen) },
        icon = { Icon(imageVector = destination.icon, contentDescription = label) },
        label = if (showLabel) {
            { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        } else null,
        railExpanded = false,
    )
}

/** Room a bar item needs around its label, so the label is not pressed against its neighbour's. */
private val BarItemLabelPadding: Dp = 20.dp

/** Narrowest a bar item may get: the icon's 48 dp touch target plus breathing space. */
private val BarItemMinWidth: Dp = 64.dp

/** How far the scrolling part of the bar fades out towards an edge that has more places behind it. */
private val BarEdgeFade: Dp = 24.dp

/**
 * Fades the content out towards each edge it can still be scrolled past, so a cut-off place reads as
 * "there is more this way" rather than as a broken layout. The fade grows with the distance left to
 * scroll, up to [width], so it does not pop in or out at the ends. Read in the draw phase only: a
 * scroll redraws this layer and recomposes nothing. The mask is not a theme colour on purpose:
 * [BlendMode.DstIn] keeps only its alpha.
 */
private fun Modifier.scrollEdgeFade(scroll: ScrollState, width: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = width.toPx().coerceAtMost(size.width / 2f)
        if (fade <= 0f) return@drawWithContent
        val towardsStart = (scroll.value / fade).coerceIn(0f, 1f)
        val towardsEnd = ((scroll.maxValue - scroll.value) / fade).coerceIn(0f, 1f)
        // horizontalScroll reverses in a right-to-left layout: its start is on the right there.
        val rtl = layoutDirection == LayoutDirection.Rtl
        val left = if (rtl) towardsEnd else towardsStart
        val right = if (rtl) towardsStart else towardsEnd
        if (left > 0f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 1f - left),
                    1f to Color.Black,
                    startX = 0f,
                    endX = fade,
                ),
                size = Size(fade, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
        if (right > 0f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black,
                    1f to Color.Black.copy(alpha = 1f - right),
                    startX = size.width - fade,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - fade, 0f),
                size = Size(fade, size.height),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/**
 * The bottom bar. With five places a 360 dp phone gives each 72 dp, and "Intervalometr" or
 * "Intervallometer" do not fit (`NavigationBarLabelsTest`): rather than ellipsize a label into
 * something that names nothing, an item is as wide as its label needs, and when the items together
 * are wider than the window the places scroll sideways, keeping the selected one in view and fading
 * out towards an edge with more behind it. When they fit, all five share the width equally, exactly
 * like Material's `ShortNavigationBar`.
 *
 * Settings is pinned to the end, outside the scrolling part, as on the rail: with the forecast added it
 * was the last item of the scrolling row, and on a narrow phone it lay past the edge, where nothing
 * said it existed.
 */
@Composable
private fun ScrollingNavigationBar(current: Screen, onNavigate: (Screen) -> Unit) {
    val places = NavigationDestination.entries.filter { it != NavigationDestination.SETTINGS }
    val settings = NavigationDestination.SETTINGS
    val labels = places.map { stringResource(it.labelRes) }
    val settingsLabel = stringResource(settings.labelRes)
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    val needed: List<Dp> = remember(labels, labelStyle, density) {
        labels.map { label ->
            val px = measurer.measure(label, labelStyle, maxLines = 1).size.width
            maxOf(BarItemMinWidth, with(density) { px.toDp() } + BarItemLabelPadding)
        }
    }
    Surface(color = ShortNavigationBarDefaults.containerColor, contentColor = ShortNavigationBarDefaults.contentColor) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().windowInsetsPadding(ShortNavigationBarDefaults.windowInsets)) {
            val equal = maxWidth / (places.size + 1)
            val allEqual = needed.all { it <= equal }
            val settingsWidth = if (allEqual) equal else BarItemMinWidth
            val room = maxWidth - settingsWidth
            val total = needed.fold(0.dp) { a, b -> a + b }
            val fits = allEqual || total <= room
            val widths = when {
                allEqual -> places.map { equal }
                // Every label fits beside the pinned Settings, just not in equal shares: hand out the
                // rest evenly instead of scrolling.
                fits -> needed.map { it + (room - total) / places.size }
                else -> needed
            }
            val scroll = rememberScrollState()
            val selectedIndex = places.indexOfFirst { it.screen == current }
            if (!fits && selectedIndex >= 0) {
                val offsetPx = with(density) {
                    widths.take(selectedIndex).fold(0.dp) { a, b -> a + b }.roundToPx()
                }
                LaunchedEffect(selectedIndex, maxWidth) {
                    scroll.animateScrollTo(offsetPx.coerceAtMost(scroll.maxValue))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .scrollEdgeFade(scroll, BarEdgeFade)
                        .horizontalScroll(scroll, enabled = !fits),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    places.forEachIndexed { i, destination ->
                        val label = labels[i]
                        ShortNavigationBarItem(
                            modifier = Modifier.width(widths[i]),
                            selected = destination.screen == current,
                            onClick = { onNavigate(destination.screen) },
                            icon = { Icon(imageVector = destination.icon, contentDescription = label) },
                            label = { Text(text = label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                ShortNavigationBarItem(
                    modifier = Modifier.width(settingsWidth),
                    selected = settings.screen == current,
                    onClick = { onNavigate(settings.screen) },
                    icon = { Icon(imageVector = settings.icon, contentDescription = settingsLabel) },
                    // An empty line in the label slot, not null: a label-less item centres its icon
                    // in the bar, and the gear stood between the other icons and their labels. The
                    // line is kept out of the semantics, so the item reads as its icon's description.
                    label = { Text(text = " ", maxLines = 1, modifier = Modifier.clearAndSetSemantics {}) },
                )
            }
        }
    }
}

/**
 * Wraps the current screen in the app's navigation, in whichever of its two forms the window can take.
 *
 * [enabled] is false for a screen that is not a destination of its own: the app picker fills the window
 * and leaves by its own Back, so a navigation bar under it would offer to leave it sideways.
 */
@Composable
fun AppNavigationShell(
    current: Screen,
    onNavigate: (Screen) -> Unit,
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val rail = wantsNavigationRail(maxWidth)
        val bar: (@Composable () -> Unit)? = if (!rail) {
            remember(current, onNavigate) {
                @Composable { ScrollingNavigationBar(current, onNavigate) }
            }
        } else {
            null
        }

        if (rail && enabled) {
            val windowHeight = maxHeight
            Row(modifier = Modifier.fillMaxSize()) {
                WideNavigationRail(modifier = Modifier.fillMaxHeight()) {
                    // Settings is pinned to the bottom of the rail; the places above it scroll
                    // when the window is too short for them, so Settings can never scroll away.
                    Column(modifier = Modifier.heightIn(max = windowHeight).fillMaxHeight()) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(RailItemGap),
                        ) {
                            NavigationDestination.entries
                                .filter { it != NavigationDestination.SETTINGS }
                                .forEach { RailItem(it, current, onNavigate) }
                        }
                        RailItem(NavigationDestination.SETTINGS, current, onNavigate)
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalNavigationBar provides null) { content() }
                }
            }
        } else {
            CompositionLocalProvider(LocalNavigationBar provides bar) { content() }
        }
    }
}
