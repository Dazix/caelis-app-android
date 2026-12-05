package com.dazix.caelis.ui.forecast

import android.Manifest
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dazix.caelis.R
import com.dazix.caelis.data.forecast.ForecastState
import com.dazix.caelis.domain.forecast.AuroraOutlook
import com.dazix.caelis.domain.forecast.AuroraVisibility
import com.dazix.caelis.domain.forecast.FogOutlook
import com.dazix.caelis.domain.forecast.ForecastDay
import com.dazix.caelis.domain.forecast.GoldenReason
import com.dazix.caelis.domain.forecast.GoldenScore
import com.dazix.caelis.domain.forecast.MoonPhaseShape
import com.dazix.caelis.domain.forecast.NightSkyScore
import com.dazix.caelis.domain.forecast.ScoreBand
import com.dazix.caelis.domain.forecast.SeaOfFog
import com.dazix.caelis.domain.forecast.SeaOfFogUnknown
import com.dazix.caelis.domain.solar.TwilightDepth
import com.dazix.caelis.ui.AppIcons
import com.dazix.caelis.ui.CardTone
import com.dazix.caelis.ui.ScreenScaffold
import com.dazix.caelis.ui.SectionCard
import com.dazix.caelis.ui.location.PlacesButton
import com.dazix.caelis.ui.location.PlacesSheet
import com.dazix.caelis.ui.location.PlacesSheetColors
import com.dazix.caelis.ui.location.placeChipLabel
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The photographer's forecast for one place, seven days. Built to be read at a glance: for the chosen
 * day one card lists sunrise, sunset, fog, the night sky and the aurora, each as a verdict word and one
 * plain sentence saying why; the numbers behind it open on a tap. The verdict is a word in a pill, never
 * a colour alone. The hourly chart below carries its own legend.
 */
@Composable
fun ForecastScreen(viewModel: ForecastViewModel = viewModel()) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showPlaces by rememberSaveable { mutableStateOf(false) }
    var info by rememberSaveable { mutableStateOf<IntArray?>(null) }

    val zone = ui.observer?.zone ?: ZoneId.systemDefault()
    val timeFormatter = remember(zone) { timeFormatter(context, zone) }
    val place = ui.observer?.place
    val subtitle = place?.let { placeChipLabel(it) } ?: stringResource(R.string.forecast_my_location)
    val loadingLabel = stringResource(R.string.forecast_loading)

    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { viewModel.onPause() }
    }
    // Approximate only: the position is sent rounded to ~10 km, a finer one would add nothing.
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.onLocationPermissionResult()
    }
    val consented = ui.state !is ForecastState.NeedsConsent && ui.state !is ForecastState.Declined
    // Asked once per visit when "My location" needs it, after the consent: like the AR screens, which
    // ask on entry. Refused, the card below offers it again and a saved place instead.
    var askedLocation by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.location, consented) {
        if (ui.location == ForecastLocation.NEEDS_PERMISSION && consented && !askedLocation) {
            askedLocation = true
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    ScreenScaffold(
        title = stringResource(R.string.forecast_title),
        subtitle = subtitle,
        titleNote = (ui.state as? ForecastState.Ready)?.data?.weatherFetchedAt?.let {
            stringResource(R.string.forecast_updated, timeFormatter.format(it))
        },
        trailing = {
            PlacesButton(
                place = place,
                onClick = { showPlaces = true },
                accent = MaterialTheme.colorScheme.primary,
                activeContent = MaterialTheme.colorScheme.onPrimary,
                idleTint = MaterialTheme.colorScheme.onSurface,
                size = 48.dp,
                idleDescription = stringResource(R.string.forecast_choose_place),
            )
            if ((ui.state as? ForecastState.Ready)?.refreshing == true) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp).semantics { contentDescription = loadingLabel },
                        strokeWidth = 2.5.dp,
                    )
                }
            } else if (ui.state is ForecastState.Ready || ui.state is ForecastState.Failed) {
                IconButton(onClick = viewModel::refresh) {
                    Icon(AppIcons.Refresh, contentDescription = stringResource(R.string.forecast_refresh))
                }
            }
        },
    ) {
        when (val state = ui.state) {
            ForecastState.NoInternetPermission -> SectionCard(
                title = stringResource(R.string.forecast_unavailable_title),
                tone = CardTone.WARNING,
            ) { Text(stringResource(R.string.forecast_no_internet_permission)) }

            ForecastState.NeedsConsent, ForecastState.Declined -> ConsentCard(
                declined = state == ForecastState.Declined,
                onAnswer = viewModel::answerConsent,
            )

            else -> {
                when (ui.location) {
                    ForecastLocation.NEEDS_PERMISSION -> LocationPermissionCard(
                        onAllow = { locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) },
                        onChoosePlace = { showPlaces = true },
                    )
                    ForecastLocation.LOCATING -> LocatingCard(onChoosePlace = { showPlaces = true })
                    ForecastLocation.PLACE, ForecastLocation.FOUND -> Unit
                }
                when (state) {
                    ForecastState.Idle, ForecastState.Loading -> if (ui.observer != null) LoadingCard()
                    is ForecastState.Failed -> SectionCard(
                        title = stringResource(R.string.forecast_failed_title),
                        tone = CardTone.WARNING,
                    ) {
                        Text(stringResource(failureText(state.failure)))
                        OutlinedButton(onClick = viewModel::refresh) { Text(stringResource(R.string.forecast_retry)) }
                    }
                    is ForecastState.Ready -> {
                        ReadyContent(
                            ui = ui,
                            state = state,
                            zone = zone,
                            time = timeFormatter,
                            onSelectDay = viewModel::selectDay,
                            onInfo = { info = it.toIntArray() },
                        )
                    }
                    else -> Unit
                }
            }
        }
        AttributionText()
    }

    info?.let { paragraphs ->
        AlertDialog(
            onDismissRequest = { info = null },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    paragraphs.forEach { Text(stringResource(it)) }
                }
            },
            confirmButton = { TextButton(onClick = { info = null }) { Text(stringResource(R.string.forecast_info_close)) } },
        )
    }

    if (showPlaces) {
        PlacesSheet(
            places = ui.places,
            selectedId = place?.id,
            syncEnabled = ui.placeSyncEnabled,
            gpsLocation = ui.gpsLocation,
            colors = PlacesSheetColors(
                container = MaterialTheme.colorScheme.surfaceContainerLow,
                content = MaterialTheme.colorScheme.onSurface,
                accent = MaterialTheme.colorScheme.primary,
                activeContent = MaterialTheme.colorScheme.onPrimary,
            ),
            onSelect = viewModel::selectPlace,
            onSave = viewModel::savePlace,
            onDelete = viewModel::deletePlace,
            onSyncChange = viewModel::setPlaceSync,
            onDismiss = { showPlaces = false },
            subtitle = stringResource(R.string.places_subtitle_forecast),
        )
    }
}

private fun timeFormatter(context: android.content.Context, zone: ZoneId): DateTimeFormatter =
    DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm a", Locale.getDefault())
        .withZone(zone)

@StringRes
private fun failureText(failure: ForecastState.Failure): Int = when (failure) {
    ForecastState.Failure.OFFLINE -> R.string.forecast_failed_offline
    ForecastState.Failure.SERVER -> R.string.forecast_failed_server
    ForecastState.Failure.MALFORMED -> R.string.forecast_failed_malformed
}

@Composable
private fun ConsentCard(declined: Boolean, onAnswer: (Boolean) -> Unit) {
    SectionCard(
        title = stringResource(R.string.forecast_consent_title),
        tone = CardTone.ACCENT,
    ) {
        Text(stringResource(R.string.forecast_consent_body), style = MaterialTheme.typography.bodyMedium)
        if (declined) {
            Text(
                stringResource(R.string.forecast_consent_declined),
                style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current.copy(alpha = 0.8f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onAnswer(true) }) { Text(stringResource(R.string.forecast_consent_allow)) }
            if (!declined) {
                TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.forecast_consent_decline)) }
            }
        }
    }
}

@Composable
private fun LocationPermissionCard(onAllow: () -> Unit, onChoosePlace: () -> Unit) {
    SectionCard(title = stringResource(R.string.forecast_location_permission_title)) {
        Text(stringResource(R.string.forecast_location_permission_body))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAllow) { Text(stringResource(R.string.forecast_location_allow)) }
            OutlinedButton(onClick = onChoosePlace) { Text(stringResource(R.string.forecast_choose_place)) }
        }
    }
}

@Composable
private fun LocatingCard(onChoosePlace: () -> Unit) {
    SectionCard(title = stringResource(R.string.forecast_locating_title)) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.forecast_locating_body))
        OutlinedButton(onClick = onChoosePlace) { Text(stringResource(R.string.forecast_choose_place)) }
    }
}

@Composable
private fun LoadingCard() {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp))
            Text(stringResource(R.string.forecast_loading))
        }
    }
}

@Composable
private fun ReadyContent(
    ui: ForecastUiState,
    state: ForecastState.Ready,
    zone: ZoneId,
    time: DateTimeFormatter,
    onSelectDay: (Int) -> Unit,
    onInfo: (List<Int>) -> Unit,
) {
    // "Refresh failed" only once it has: during a download the old forecast is simply what is shown.
    if (state.stale && !state.refreshing) {
        val hours = Duration.between(state.data.weatherFetchedAt, Instant.now()).toHours().toInt().coerceAtLeast(1)
        SectionCard(tone = CardTone.WARNING) {
            Text(pluralStringResource(R.plurals.forecast_stale, hours, hours))
            state.error?.let { Text(stringResource(failureText(it)), style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (ui.days.isEmpty()) {
        LoadingCard()
        return
    }
    DaySelector(ui.days, ui.selectedDay, zone, onSelectDay)
    val day = ui.days[ui.selectedDay]

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        GoldenRow("sunrise", AppIcons.Sunrise, R.string.forecast_sunrise, day.sun.sunriseUtc, day.sunrise, time, onInfo, first = true, motif = ForecastMotif.Sunrise)
        GoldenRow("sunset", AppIcons.Sunset, R.string.forecast_sunset, day.sun.sunsetUtc, day.sunset, time, onInfo, motif = ForecastMotif.Sunset)
        FogRow(day.fog, time, onInfo)
        day.fog?.seaOfFog?.let { SeaOfFogRow(it, ui.elevationMeters, onInfo) }
        NightRow(day, ui.observer?.location?.latitude ?: 0.0, time, onInfo)
        AuroraRow(day, ui.aurora, time, onInfo)
    }

    SectionCard(title = stringResource(R.string.forecast_timeline_title)) {
        HourlyTimeline(day = day, time = time, zone = zone)
    }
}

@Composable
private fun DaySelector(days: List<ForecastDay>, selected: Int, zone: ZoneId, onSelect: (Int) -> Unit) {
    val today = LocalDate.now(zone)
    val locale = LocalConfiguration.current.locales[0]
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        days.forEachIndexed { i, d ->
            val label = when (d.date) {
                today -> stringResource(R.string.forecast_today)
                today.plusDays(1) -> stringResource(R.string.forecast_tomorrow)
                else -> d.date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale) + " " + d.date.dayOfMonth + "."
            }
            FilterChip(
                selected = i == selected,
                onClick = { onSelect(i) },
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun bandLabel(band: ScoreBand): String = stringResource(
    when (band) {
        ScoreBand.WEAK -> R.string.forecast_band_weak
        ScoreBand.DECENT -> R.string.forecast_band_decent
        ScoreBand.EXCELLENT -> R.string.forecast_band_excellent
    },
)

/** The verdict as a word on a pill; the pill's colour only repeats what the word says. */
@Composable
private fun BandPill(band: ScoreBand) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (band) {
        ScoreBand.EXCELLENT -> scheme.primary to scheme.onPrimary
        ScoreBand.DECENT -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        ScoreBand.WEAK -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = CircleShape) {
        Text(
            bandLabel(band),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * One line of the day's card: icon, what, when, the verdict and one sentence why. A tap opens the
 * numbers behind it and the explanation of the terms, so the first look shows only the answer.
 */
@Composable
private fun OutlookRow(
    key: String,
    icon: ImageVector,
    @StringRes title: Int,
    time: String?,
    band: ScoreBand?,
    /** The 0-100 number behind [band]; null where there is none (the aurora is a verdict, not a score). */
    score: Int?,
    summary: String,
    info: List<Int>,
    onInfo: (List<Int>) -> Unit,
    first: Boolean = false,
    motif: ForecastMotif? = null,
    details: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(key = "forecast_row_$key") { mutableStateOf(false) }
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "expand")
    var headerHeight by remember { mutableIntStateOf(0) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // The closed row's height, from its parts rather than measured: a measurement would follow the
    // open-and-close animation, and a row restored open has never been measured closed. Padding above
    // and below, the header and the closed score bar (10 dp gap + 3 dp line), at least the 72 dp minimum.
    val hasBar = score != null && band != null
    val density = LocalDensity.current
    val closedHeight = with(density) {
        maxOf(72.dp.toPx(), headerHeight + 24.dp.toPx() + if (hasBar) 13.dp.toPx() else 0f)
    }
    val motifUnit = with(density) { 100.dp.toPx() }
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .forecastMotif(motif, dark, closedHeight, motifUnit)
            .clickable(onClickLabel = stringResource(R.string.forecast_show_details)) { expanded = !expanded }
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.onSizeChanged { headerHeight = it.height }) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (time != null) {
                        Text(
                            time,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalContentColor.current.copy(alpha = 0.7f),
                        )
                    }
                }
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current.copy(alpha = 0.8f),
                )
            }
            Spacer(Modifier.width(8.dp))
            band?.let {
                BandPill(it)
                Spacer(Modifier.width(8.dp))
            }
            Icon(
                AppIcons.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(24.dp).rotate(turn),
                tint = LocalContentColor.current.copy(alpha = 0.6f),
            )
        }
        if (score != null && band != null) ScoreBar(score, band, expanded)
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(start = 42.dp, top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                details()
                TextButton(onClick = { onInfo(info) }) {
                    Icon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.forecast_what_means))
                }
            }
        }
    }
}

/**
 * The score as a bar under the row: a thin line while closed, so the rows can be compared at a glance
 * without reading a number, and a thicker bar with the number once opened. Its colour follows the
 * pill's; the word on the pill and the number say the same, so nothing is told by colour alone.
 */
@Composable
private fun ScoreBar(score: Int, band: ScoreBand, expanded: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val fill = when (band) {
        ScoreBand.EXCELLENT -> scheme.primary
        ScoreBand.DECENT -> scheme.tertiary
        ScoreBand.WEAK -> scheme.outline
    }
    val height by animateDpAsState(if (expanded) 10.dp else 3.dp, label = "score_bar")
    val label = stringResource(R.string.forecast_score_value, score)
    Column(Modifier.padding(start = 42.dp, top = 10.dp)) {
        AnimatedVisibility(visible = expanded) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest)
                .semantics { contentDescription = label },
        ) {
            Box(
                Modifier
                    .fillMaxWidth(score.coerceIn(0, 100) / 100f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(fill),
            )
        }
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun GoldenRow(
    key: String,
    icon: ImageVector,
    @StringRes title: Int,
    at: Instant?,
    score: GoldenScore?,
    time: DateTimeFormatter,
    onInfo: (List<Int>) -> Unit,
    first: Boolean = false,
    motif: ForecastMotif? = null,
) {
    val summary = when {
        at == null -> stringResource(R.string.forecast_no_event)
        score == null -> stringResource(R.string.forecast_no_data)
        else -> stringResource(goldenSummary(score))
    }
    OutlookRow(
        key = key,
        motif = motif,
        icon = icon,
        title = title,
        time = at?.let { time.format(it) },
        band = score?.band,
        score = score?.score,
        summary = summary,
        info = listOf(R.string.forecast_info_canvas, R.string.forecast_info_window, R.string.forecast_info_score),
        onInfo = onInfo,
        first = first,
    ) {
        if (score == null) return@OutlookRow
        score.reasons.drop(1).forEach { Detail("• " + stringResource(reasonText(it))) }
        Detail(stringResource(R.string.forecast_canvas_value, (score.canvas * 100).roundToInt()))
        Detail(
            score.horizonLow?.let { stringResource(R.string.forecast_window_value, (it * 100).roundToInt()) }
                ?: stringResource(R.string.forecast_window_unknown),
        )
    }
}

/** The most decisive reason (the scorer lists them worst first), or what the canvas alone says. */
@StringRes
private fun goldenSummary(score: GoldenScore): Int =
    score.reasons.firstOrNull()?.let { reasonText(it) }
        ?: if (score.canvas < 0.25) R.string.forecast_reason_few_clouds else R.string.forecast_reason_dense_clouds

@StringRes
private fun reasonText(reason: GoldenReason): Int = when (reason) {
    GoldenReason.GOOD_CANVAS -> R.string.forecast_reason_good_canvas
    GoldenReason.NO_CANVAS -> R.string.forecast_reason_no_canvas
    GoldenReason.OVERCAST -> R.string.forecast_reason_overcast
    GoldenReason.HORIZON_BLOCKED -> R.string.forecast_reason_horizon_blocked
    GoldenReason.LOW_CLOUD_HERE -> R.string.forecast_reason_low_cloud
    GoldenReason.RAIN -> R.string.forecast_reason_rain
}

@Composable
private fun FogRow(fog: FogOutlook?, time: DateTimeFormatter, onInfo: (List<Int>) -> Unit) {
    val radiation = fog?.radiation
    val peak = radiation?.peak?.let { time.format(it) }
    val summary = when {
        radiation == null -> stringResource(R.string.forecast_no_data)
        radiation.band == ScoreBand.EXCELLENT && peak != null -> stringResource(R.string.forecast_fog_likely, peak)
        radiation.band == ScoreBand.DECENT && peak != null -> stringResource(R.string.forecast_fog_possible, peak)
        else -> stringResource(R.string.forecast_fog_unlikely)
    }
    OutlookRow(
        key = "fog",
        motif = ForecastMotif.Fog,
        icon = AppIcons.Atmosphere,
        title = R.string.forecast_fog_radiation,
        time = null,
        band = radiation?.band,
        score = radiation?.chance,
        summary = summary,
        info = listOf(R.string.forecast_info_fog),
        onInfo = onInfo,
    ) {
        if (radiation != null) {
            radiation.minSpreadC?.let { Detail(stringResource(R.string.forecast_fog_spread, it)) }
            radiation.maxWindMs?.let { Detail(stringResource(R.string.forecast_fog_wind, it)) }
            radiation.minVisibilityMeters?.let { Detail(stringResource(R.string.forecast_fog_visibility, it / 1000.0)) }
        }
        // A sea of fog that cannot be judged has no row of its own; why is said here.
        fog?.seaOfFogUnknown?.let { unknown ->
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.forecast_fog_sea), style = MaterialTheme.typography.labelLarge)
            Detail(
                stringResource(
                    when (unknown) {
                        SeaOfFogUnknown.NO_ELEVATION -> R.string.forecast_fog_sea_no_elevation
                        SeaOfFogUnknown.TOO_LOW -> R.string.forecast_fog_sea_too_low
                        SeaOfFogUnknown.NO_PROFILE -> R.string.forecast_fog_sea_no_profile
                    },
                ),
            )
        }
    }
}

@Composable
private fun SeaOfFogRow(sea: SeaOfFog, elevation: Double?, onInfo: (List<Int>) -> Unit) {
    val top = sea.layerTopMeters?.takeIf { sea.band != ScoreBand.WEAK }
    OutlookRow(
        key = "sea_of_fog",
        motif = ForecastMotif.SeaOfFog,
        icon = AppIcons.Landscape,
        title = R.string.forecast_fog_sea,
        time = null,
        band = sea.band,
        score = sea.chance,
        summary = top?.let { stringResource(R.string.forecast_sea_layer, it.roundToInt()) }
            ?: stringResource(R.string.forecast_sea_none),
        info = listOf(R.string.forecast_info_fog),
        onInfo = onInfo,
    ) {
        sea.layerTopMeters?.takeIf { sea.chance > 0 }?.let {
            Detail(stringResource(R.string.forecast_fog_layer_top, it.roundToInt()))
        }
        Detail(stringResource(if (sea.inversion) R.string.forecast_fog_inversion_yes else R.string.forecast_fog_inversion_no))
        elevation?.let { Detail(stringResource(R.string.forecast_fog_viewpoint, it.roundToInt())) }
        sea.groundMeters?.let { Detail(stringResource(R.string.forecast_fog_valley, it.roundToInt())) }
    }
}

@Composable
private fun NightRow(day: ForecastDay, latitude: Double, time: DateTimeFormatter, onInfo: (List<Int>) -> Unit) {
    val night: NightSkyScore? = day.night
    val start = night?.window?.start
    val end = night?.window?.end
    val summary = if (night == null) {
        stringResource(R.string.forecast_night_white)
    } else {
        val factor = stringResource(nightFactor(night))
        if (start != null && end != null) {
            val window = stringResource(
                if (night.depth == TwilightDepth.ASTRONOMICAL) R.string.forecast_night_window_dark
                else R.string.forecast_night_window_nautical,
                time.format(start),
                time.format(end),
            )
            "$window · $factor"
        } else {
            factor
        }
    }
    OutlookRow(
        key = "night",
        motif = ForecastMotif.Night(MoonPhaseShape.of(day.moonElongationDegrees, latitude)),
        icon = AppIcons.NightSky,
        title = R.string.forecast_night_title,
        time = null,
        band = night?.band,
        score = night?.score,
        summary = summary,
        info = listOf(R.string.forecast_info_night),
        onInfo = onInfo,
    ) {
        if (night == null) return@OutlookRow
        night.meanCloud?.let { Detail(stringResource(R.string.forecast_night_cloud, (it * 100).roundToInt())) }
        Detail(
            stringResource(
                R.string.forecast_night_moon,
                (night.moonIllumination * 100).roundToInt(),
                (night.moonUpFraction * 100).roundToInt(),
            ),
        )
        night.clearest?.takeIf { (night.meanCloud ?: 1.0) < 0.9 }?.let {
            Detail(stringResource(R.string.forecast_night_clearest, time.format(it)))
        }
    }
}

/** What decides the night, in two words: cloud first, then a bright Moon that is up. */
@StringRes
private fun nightFactor(night: NightSkyScore): Int {
    val cloud = night.meanCloud ?: 0.0
    return when {
        cloud >= 0.7 -> R.string.forecast_night_factor_cloudy
        night.moonIllumination > 0.5 && night.moonUpFraction > 0.3 -> R.string.forecast_night_factor_moon
        cloud >= 0.3 -> R.string.forecast_night_factor_partly
        else -> R.string.forecast_night_factor_clear
    }
}

@Composable
private fun AuroraRow(day: ForecastDay, outlook: AuroraOutlook?, time: DateTimeFormatter, onInfo: (List<Int>) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val best = day.aurora
    val band = best?.let {
        when (it.visibility) {
            AuroraVisibility.UNLIKELY -> ScoreBand.WEAK
            AuroraVisibility.LOW_ON_HORIZON -> if (it.worthGoingOut) ScoreBand.DECENT else ScoreBand.WEAK
            AuroraVisibility.OVERHEAD -> if (it.worthGoingOut) ScoreBand.EXCELLENT else ScoreBand.DECENT
        }
    }
    val summary = when {
        outlook == null -> stringResource(R.string.forecast_aurora_no_data)
        best == null -> stringResource(R.string.forecast_aurora_no_kp)
        else -> {
            val where = stringResource(
                when (best.visibility) {
                    AuroraVisibility.OVERHEAD -> R.string.forecast_aurora_short_overhead
                    AuroraVisibility.LOW_ON_HORIZON ->
                        if (outlook.northern) R.string.forecast_aurora_short_north else R.string.forecast_aurora_short_south
                    AuroraVisibility.UNLIKELY -> R.string.forecast_aurora_short_unlikely
                },
            )
            val kp = stringResource(
                R.string.forecast_aurora_kp,
                String.format(locale, "%.1f", best.slot.kp),
                String.format(locale, "%.1f", outlook.kpForHorizon.coerceAtMost(9.0)),
            )
            "$where · $kp"
        }
    }
    OutlookRow(
        key = "aurora",
        motif = ForecastMotif.Aurora,
        icon = AppIcons.AutoAwesome,
        title = R.string.forecast_aurora_title,
        time = null,
        band = band,
        score = null,
        summary = summary,
        info = listOf(R.string.forecast_info_aurora),
        onInfo = onInfo,
    ) {
        if (outlook == null) return@OutlookRow
        if (best == null) {
            Detail(stringResource(R.string.forecast_aurora_beyond))
        } else {
            Detail(
                stringResource(
                    when (best.visibility) {
                        AuroraVisibility.OVERHEAD -> R.string.forecast_aurora_overhead
                        AuroraVisibility.LOW_ON_HORIZON ->
                            if (outlook.northern) R.string.forecast_aurora_horizon_north else R.string.forecast_aurora_horizon_south
                        AuroraVisibility.UNLIKELY -> R.string.forecast_aurora_unlikely
                    },
                ),
            )
            Detail(stringResource(R.string.forecast_aurora_best, String.format(locale, "%.1f", best.slot.kp), time.format(best.slot.start)))
            if (best.visibility != AuroraVisibility.UNLIKELY && !best.worthGoingOut) {
                Detail(stringResource(R.string.forecast_aurora_clouds))
            }
        }
        Detail(
            stringResource(
                R.string.forecast_aurora_needed,
                String.format(locale, "%.1f", outlook.kpForHorizon.coerceAtMost(9.0)),
                String.format(locale, "%.1f", outlook.kpForOverhead.coerceAtMost(9.0)),
            ),
        )
        KpStrip(outlook, time)
    }
}

/** Three days of Kp as bars with the number over each, the observer's horizon threshold drawn across. */
@Composable
private fun KpStrip(outlook: AuroraOutlook, time: DateTimeFormatter) {
    val now = Instant.now()
    val slots = outlook.slots.filter { it.slot.end.isAfter(now) }.take(24)
    if (slots.isEmpty()) return
    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        KpBars(slots = slots, threshold = outlook.kpForHorizon, time = time)
    }
    if (outlook.kpForHorizon <= 9.0) {
        Text(
            stringResource(R.string.forecast_kp_legend),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun AttributionText() {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
        Text(
            stringResource(R.string.forecast_disclaimer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.forecast_attribution),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
