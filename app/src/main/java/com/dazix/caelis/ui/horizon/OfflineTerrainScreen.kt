package com.dazix.caelis.ui.horizon

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R
import com.dazix.caelis.data.horizon.DownloadEstimate
import com.dazix.caelis.data.horizon.OfflineDownloadState
import com.dazix.caelis.data.horizon.StorageMetrics
import com.dazix.caelis.data.map.AddMapFailure
import com.dazix.caelis.data.map.UserMapStatus
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.OfflineRegion
import com.dazix.caelis.domain.location.IncomingPlaceChoice
import com.dazix.caelis.domain.map.DownloadConfirmPolicy
import com.dazix.caelis.domain.map.OfflineDraft
import com.dazix.caelis.domain.map.SelectionStyle
import com.dazix.caelis.domain.map.SelectionSummary
import com.dazix.caelis.domain.solar.CoordinateParseResult
import com.dazix.caelis.domain.solar.GeoCoordinateParser
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.ui.AppIcons
import com.dazix.caelis.ui.CoordinateInputField
import com.dazix.caelis.ui.ScreenScaffold
import com.dazix.caelis.ui.SectionCard

/** A new region handed over from elsewhere (a place shared from a map app) to fill the form with. */
data class OfflineTerrainPrefill(
    val name: String,
    val location: GeoLocation,
    /** Circle radius to start from; a shared place is a trip, 50 km is the quick download. */
    val radiusKm: Int = IncomingPlaceChoice.PREFETCH_RADIUS_KM,
)

@Composable
fun OfflineTerrainScreen(
    draft: OfflineDraft,
    onDraftChange: ((OfflineDraft) -> OfflineDraft) -> Unit,
    savedRegions: List<OfflineRegion>,
    downloadState: OfflineDownloadState,
    currentLocation: GeoLocation?,
    onEstimate: (Collection<DemTileKey>) -> DownloadEstimate,
    onExactLength: suspend (Collection<DemTileKey>) -> Result<Long?>,
    freeDiskBytes: () -> Long,
    onDownloadRegion: (name: String, shape: OfflineRegion.Shape, tiles: List<DemTileKey>) -> Unit,
    onChooseOnMap: () -> Unit,
    onCancelDownload: () -> Unit,
    onResetDownloadState: () -> Unit,
    onDeleteRegion: (String) -> Unit,
    mapFiles: List<UserMapStatus>,
    mapFailure: AddMapFailure?,
    onAddMapFile: (Uri?) -> Unit,
    onRemoveMapFile: (String) -> Unit,
    onRefreshMapFiles: () -> Unit,
    onBack: () -> Unit,
) {
    var deleteCandidate by remember { mutableStateOf<OfflineRegion?>(null) }
    var confirmEstimate by remember { mutableStateOf<DownloadEstimate?>(null) }

    // Offered once per draft: the form has always opened on where the phone is.
    LaunchedEffect(currentLocation, draft.locationOffered) {
        if (currentLocation != null && !draft.locationOffered) {
            onDraftChange { it.offerLocation(currentLocation.latitude, currentLocation.longitude) }
        }
    }

    val parseResult = remember(draft.coordsText) { GeoCoordinateParser.parse(draft.coordsText) }
    val tiles = remember(draft.style, draft.circleCenter, draft.radiusKm, draft.tiles) { draft.selectedTiles() }
    // Keyed on what changes the answer besides the tiles: a finished download or a deleted region
    // moves tiles between "to download" and "on the device" with the selection untouched.
    val estimate = remember(tiles, savedRegions, downloadState) { if (tiles.isEmpty()) null else onEstimate(tiles) }

    // The map's Tiles style hides the coordinate field; coming back with no tile picked would leave
    // neither a selection nor a way to type one, so the form goes back to the circle.
    LaunchedEffect(draft.style, draft.tiles) {
        if (draft.style == SelectionStyle.TILES && draft.tiles?.keys.isNullOrEmpty()) {
            onDraftChange { it.withStyle(SelectionStyle.CIRCLE) }
        }
    }
    val isDownloading = downloadState is OfflineDownloadState.Downloading

    ScreenScaffold(
        title = stringResource(R.string.offline_terrain_title),
        subtitle = stringResource(R.string.offline_terrain_subtitle),
        onBack = onBack,
    ) {
        // Section 1: New Region Input Form
        SectionCard(title = stringResource(R.string.offline_terrain_new_region)) {
            OutlinedTextField(
                value = draft.name,
                onValueChange = { value -> onDraftChange { it.withName(value) } },
                label = { Text(stringResource(R.string.offline_terrain_name_label)) },
                placeholder = { Text(stringResource(R.string.offline_terrain_name_hint)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !isDownloading,
            )

            // A hand-picked set of tiles has no centre to type; the field comes back with the circle.
            if (draft.style == SelectionStyle.CIRCLE) {
                CoordinateInputField(
                    text = draft.coordsText,
                    onTextChange = { value -> onDraftChange { it.withCoordsText(value) } },
                    parseResult = parseResult,
                    currentLocation = currentLocation,
                    enabled = !isDownloading,
                )
            }

            Text(
                text = stringResource(R.string.offline_terrain_selection_label),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = selectionText(draft.summary()),
                style = MaterialTheme.typography.bodyLarge,
            )
            OutlinedButton(
                onClick = onChooseOnMap,
                enabled = !isDownloading,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Icon(AppIcons.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.offline_terrain_choose_on_map))
            }

            // Size estimator preview
            if (estimate != null) {
                val countText = pluralStringResource(R.plurals.offline_tile_count, tiles.size, tiles.size)
                val estimateText = if (estimate.needNetworkDownload.isEmpty()) {
                    stringResource(
                        R.string.offline_terrain_estimate_all_cached,
                        countText,
                        StorageMetrics.formatBytes(estimate.estimatedTotalBytes),
                    )
                } else {
                    stringResource(
                        R.string.offline_terrain_estimate_summary,
                        countText,
                        StorageMetrics.formatBytes(estimate.estimatedTotalBytes),
                        StorageMetrics.formatBytes(estimate.estimatedNetworkBytes),
                    )
                }

                Text(
                    text = estimateText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            // Download progress or download trigger button
            if (downloadState is OfflineDownloadState.Downloading) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.offline_terrain_downloading,
                            downloadState.regionName,
                            downloadState.tileIndex,
                            downloadState.totalTiles,
                            (downloadState.overallProgress * 100).toInt(),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    LinearProgressIndicator(
                        progress = { downloadState.overallProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text(stringResource(R.string.offline_terrain_cancel_download))
                    }
                }
            } else {
                Button(
                    onClick = { confirmEstimate = estimate },
                    enabled = draft.canDownload() && estimate != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(AppIcons.TerrainHorizon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.offline_terrain_download_btn))
                }
                // The reason the button is grey, said in words.
                if (!draft.canDownload()) {
                    Text(
                        text = stringResource(R.string.offline_terrain_download_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Feedback messages
            when (downloadState) {
                is OfflineDownloadState.Success -> {
                    Text(
                        text = stringResource(R.string.offline_terrain_download_complete, downloadState.region.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                is OfflineDownloadState.Failed -> {
                    Text(
                        text = stringResource(R.string.offline_terrain_download_failed, downloadState.error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                else -> Unit
            }
        }

        // Section 2: Saved Offline Regions List
        SectionCard(title = stringResource(R.string.offline_terrain_saved_regions_title)) {
            if (savedRegions.isEmpty()) {
                Text(
                    text = stringResource(R.string.offline_terrain_saved_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current.copy(alpha = 0.75f),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                savedRegions.forEachIndexed { index, region ->
                    if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = region.name,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            // A tile set has no centre; the tile count line below is all it shows.
                            (region.shape as? OfflineRegion.Shape.Circle)?.let { circle ->
                                Text(
                                    text = stringResource(
                                        R.string.offline_terrain_region_details,
                                        circle.lat,
                                        circle.lon,
                                        circle.radiusKm,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = LocalContentColor.current.copy(alpha = 0.75f),
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.offline_terrain_region_tiles_info,
                                    pluralStringResource(
                                        R.plurals.offline_tile_count,
                                        region.requiredTiles.size,
                                        region.requiredTiles.size,
                                    ),
                                    StorageMetrics.formatBytes(region.totalSizeBytes),
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        IconButton(
                            onClick = { deleteCandidate = region },
                            enabled = !isDownloading,
                        ) {
                            Icon(
                                imageVector = AppIcons.Delete,
                                contentDescription = stringResource(R.string.offline_terrain_delete_confirm),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        // Section 3: map files of the user, drawn under the area picker
        UserMapsSection(
            files = mapFiles,
            failure = mapFailure,
            enabled = !isDownloading,
            onAdd = onAddMapFile,
            onRemove = onRemoveMapFile,
            onRefresh = onRefreshMapFiles,
        )
    }

    // The size is always shown before anything is fetched: the dialog is the user's explicit go.
    confirmEstimate?.let { pending ->
        DownloadConfirmDialog(
            estimate = pending,
            onExactLength = onExactLength,
            freeDiskBytes = freeDiskBytes,
            onConfirm = {
                confirmEstimate = null
                onDownloadRegion(draft.name.trim(), draft.shape(), pending.requiredTiles)
            },
            onDismiss = { confirmEstimate = null },
        )
    }

    // Confirmation dialog for region deletion
    deleteCandidate?.let { region ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.offline_terrain_delete_title)) },
            text = {
                Text(stringResource(R.string.offline_terrain_delete_message, region.name))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteRegion(region.id)
                        deleteCandidate = null
                    },
                ) {
                    Text(stringResource(R.string.offline_terrain_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(R.string.offline_terrain_delete_cancel))
                }
            },
        )
    }
}

@Composable
private fun selectionText(summary: SelectionSummary): String = when (summary) {
    SelectionSummary.None -> stringResource(R.string.offline_terrain_selection_none)
    is SelectionSummary.Circle ->
        stringResource(R.string.offline_terrain_selection_circle, summary.radiusKm, summary.lat, summary.lon)
    is SelectionSummary.Tiles -> pluralStringResource(R.plurals.offline_tile_count, summary.count, summary.count)
}

/**
 * Asks for the exact download size (one HEAD request per tile that needs the network) before
 * anything is downloaded, and refuses a download that would not fit on the disk. A missing length is
 * shown as an estimate marked "≈"; it is not a second confirmation.
 */
@Composable
private fun DownloadConfirmDialog(
    estimate: DownloadEstimate,
    onExactLength: suspend (Collection<DemTileKey>) -> Result<Long?>,
    freeDiskBytes: () -> Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val networkTiles = estimate.needNetworkDownload
    // Null while the lengths are being asked for.
    var exact by remember(estimate) { mutableStateOf<Result<Long?>?>(null) }
    LaunchedEffect(estimate) {
        exact = when {
            networkTiles.isEmpty() -> Result.success(0L)
            DownloadConfirmPolicy.wantsExactLength(networkTiles.size) -> onExactLength(networkTiles)
            else -> Result.success(null)
        }
    }
    val free = remember { freeDiskBytes() }
    val checking = exact == null
    val confirm = DownloadConfirmPolicy.build(
        tileCount = estimate.requiredTiles.size,
        networkTileCount = networkTiles.size,
        estimatedNetworkBytes = estimate.estimatedNetworkBytes,
        exactBytes = exact?.getOrNull(),
        missingOfflineCount = estimate.missingFromOffline.size,
        freeBytes = free,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_terrain_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = pluralStringResource(R.plurals.offline_tile_count, confirm.tileCount, confirm.tileCount),
                    style = MaterialTheme.typography.titleSmall,
                )
                when {
                    checking -> {
                        Text(stringResource(R.string.offline_terrain_confirm_checking))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    confirm.networkTileCount == 0 ->
                        Text(stringResource(R.string.offline_terrain_confirm_nothing))
                    else -> Text(
                        text = stringResource(
                            if (confirm.approximate) {
                                R.string.offline_terrain_confirm_download_approx
                            } else {
                                R.string.offline_terrain_confirm_download_exact
                            },
                            StorageMetrics.formatBytes(confirm.networkBytes),
                        ),
                    )
                }
                if (!checking && exact?.isFailure == true) {
                    Text(
                        text = stringResource(R.string.offline_terrain_confirm_check_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (confirm.diskBytes > 0) {
                    Text(
                        text = stringResource(
                            R.string.offline_terrain_confirm_disk,
                            StorageMetrics.formatBytes(confirm.diskBytes),
                            StorageMetrics.formatBytes(confirm.freeBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!checking && confirm.strongWarning) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            AppIcons.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(R.string.offline_terrain_confirm_strong),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!confirm.fits) {
                    Text(
                        text = stringResource(
                            R.string.offline_terrain_confirm_no_space,
                            StorageMetrics.formatBytes(confirm.diskBytes + DownloadConfirmPolicy.DISK_RESERVE_BYTES),
                            StorageMetrics.formatBytes(confirm.freeBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !checking && confirm.fits) {
                Text(stringResource(R.string.offline_terrain_confirm_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.offline_terrain_cancel_download))
            }
        },
    )
}
