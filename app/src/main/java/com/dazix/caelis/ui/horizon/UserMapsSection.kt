package com.dazix.caelis.ui.horizon

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R
import com.dazix.caelis.data.map.AddMapFailure
import com.dazix.caelis.data.map.UserMapStatus
import com.dazix.caelis.domain.map.UserMapAvailability
import com.dazix.caelis.ui.AppIcons
import com.dazix.caelis.ui.SectionCard

/**
 * The picker for one `.map` file. It is [ActivityResultContracts.OpenDocument] with the persistable
 * read grant asked for in the intent itself: the store keeps the file by that grant, and relying on
 * the picker to add the flag on its own left some providers with "no persistable grants found".
 */
private class OpenMapDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
}

/**
 * "Map backgrounds" of the Offline terrain screen: the mapsforge files the user added, each with its
 * coverage or the reason it cannot be used, and the way to add and remove them. The files stay where
 * they are; nothing here reads the network.
 */
@Composable
internal fun UserMapsSection(
    files: List<UserMapStatus>,
    failure: AddMapFailure?,
    enabled: Boolean,
    onAdd: (Uri?) -> Unit,
    onRemove: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    // The state of a file changes outside the app (c:geo moves its maps): look again whenever the screen is entered.
    LaunchedEffect(Unit) { onRefresh() }
    // Some providers hand out a file name only; "*/*" is there because .map has no registered type and
    // most providers report application/octet-stream or nothing at all.
    val picker = rememberLauncherForActivityResult(OpenMapDocument()) { onAdd(it) }

    SectionCard(title = stringResource(R.string.offline_maps_title)) {
        Text(
            text = stringResource(R.string.offline_maps_help),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current.copy(alpha = 0.75f),
        )
        if (files.isEmpty()) {
            Text(
                text = stringResource(R.string.offline_maps_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        files.forEachIndexed { index, status ->
            if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            UserMapRow(status = status, onRemove = { onRemove(status.file.uri) })
        }
        failure?.let {
            Text(
                text = stringResource(
                    when (it) {
                        AddMapFailure.NotAMapFile -> R.string.offline_maps_add_not_a_map
                        AddMapFailure.GrantRefused -> R.string.offline_maps_add_grant_refused
                        AddMapFailure.Unreadable -> R.string.offline_maps_add_unreadable
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedButton(
            onClick = { picker.launch(arrayOf("application/octet-stream", "*/*")) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.offline_maps_add))
        }
    }
}

@Composable
private fun UserMapRow(status: UserMapStatus, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = status.file.name, style = MaterialTheme.typography.titleMedium)
            val coverage = status.coverage
            if (status.availability == UserMapAvailability.Available && coverage != null) {
                Text(
                    text = stringResource(
                        R.string.offline_maps_coverage,
                        coverage.minLat, coverage.maxLat, coverage.minLon, coverage.maxLon,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (status.availability != UserMapAvailability.Available) {
                // A word and an icon, not only the colour: the reason is what the user can act on.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        AppIcons.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(
                            when (status.availability) {
                                UserMapAvailability.PermissionLost -> R.string.offline_maps_permission_lost
                                UserMapAvailability.Missing -> R.string.offline_maps_missing
                                else -> R.string.offline_maps_invalid
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = AppIcons.Delete,
                contentDescription = stringResource(R.string.offline_maps_remove, status.file.name),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}
