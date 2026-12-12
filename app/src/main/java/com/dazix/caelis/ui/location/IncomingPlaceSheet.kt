package com.dazix.caelis.ui.location

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R
import com.dazix.caelis.domain.location.IncomingPlace
import com.dazix.caelis.domain.location.IncomingPlaceChoice
import com.dazix.caelis.domain.location.SavedPlace
import com.dazix.caelis.domain.solar.CoordinateParseResult
import com.dazix.caelis.domain.solar.GeoCoordinateParser
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.ui.CoordinateInputField
import com.dazix.caelis.ui.horizon.OfflineTerrainPrefill
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * A place another app handed over (share sheet, `geo:` link), and what it can become: a saved virtual
 * place, an offline terrain download ahead of a trip, or both (the default; saving is done first).
 * Every field stays editable, so a short link or a text with no position still ends in a usable form.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncomingPlaceSheet(
    incoming: IncomingPlace,
    gpsLocation: GeoLocation?,
    onContinue: (save: SavedPlace?, download: OfflineTerrainPrefill?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Keyed on the hand-over, so a second share while the sheet is open replaces the form.
        var name by remember(incoming) { mutableStateOf(incoming.suggestedName.orEmpty()) }
        var coordsText by remember(incoming) {
            mutableStateOf(
                (incoming as? IncomingPlace.Found)?.location
                    ?.let { "%.5f, %.5f".format(Locale.US, it.latitude, it.longitude) }
                    .orEmpty(),
            )
        }
        var zoneId by remember(incoming) { mutableStateOf(ZoneId.systemDefault().id) }
        var save by remember(incoming) { mutableStateOf(true) }
        var download by remember(incoming) { mutableStateOf(true) }

        val parseResult = remember(coordsText) { GeoCoordinateParser.parse(coordsText) }
        val parsed = (parseResult as? CoordinateParseResult.Success)?.location

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.incoming_place_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            val problem = when (incoming) {
                is IncomingPlace.Found -> null
                is IncomingPlace.ShortLink -> R.string.incoming_place_short_link
                is IncomingPlace.NotFound -> R.string.incoming_place_not_found
            }
            Text(
                text = stringResource(problem ?: R.string.incoming_place_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.places_name_label)) },
                placeholder = { Text(stringResource(R.string.places_name_hint)) },
                // Supporting text, not an error: the field is blank on first open and nothing is wrong yet.
                supportingText = if (IncomingPlaceChoice.nameMissing(save, name)) {
                    { Text(stringResource(R.string.incoming_place_name_needed)) }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            CoordinateInputField(
                text = coordsText,
                onTextChange = { coordsText = it },
                parseResult = parseResult,
                currentLocation = gpsLocation,
            )
            ZoneField(zoneId = zoneId, onZoneChange = { zoneId = it })

            ChoiceRow(
                checked = save,
                onCheckedChange = { save = it },
                label = stringResource(R.string.incoming_place_save),
            )
            ChoiceRow(
                checked = download,
                onCheckedChange = { download = it },
                label = stringResource(R.string.incoming_place_prefetch),
            )

            Button(
                enabled = IncomingPlaceChoice.canContinue(save, download, name, hasPosition = parsed != null),
                onClick = {
                    val location = parsed ?: return@Button
                    val place = if (save) {
                        SavedPlace(
                            id = UUID.randomUUID().toString(),
                            name = name.trim(),
                            latitude = location.latitude,
                            longitude = location.longitude,
                            zoneId = zoneId,
                            createdAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        null
                    }
                    onContinue(place, if (download) OfflineTerrainPrefill(name.trim(), location) else null)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.incoming_place_continue)) }

            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.places_cancel))
            }
        }
    }
}

/** The whole row is the control, so the touch target is the row's 48 dp and not the box's own. */
@Composable
private fun ChoiceRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, onValueChange = onCheckedChange, role = Role.Checkbox),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}
