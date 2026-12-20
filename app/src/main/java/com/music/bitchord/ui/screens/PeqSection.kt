package com.music.bitchord.ui.screens

import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.FilterKind
import com.music.bitchord.playback.PeqBand
import com.music.bitchord.playback.PeqLimits
import com.music.bitchord.playback.PeqProfileCodec
import com.music.bitchord.playback.autoEqCode
import com.music.bitchord.playback.peqCurve
import com.music.bitchord.playback.responseCurveDbAt
import com.music.bitchord.playback.shapesAtZeroGain
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PeqField { FREQUENCY, GAIN, Q }

private sealed interface PeqDialog {
    data object PasteImport : PeqDialog
    data object SaveProfile : PeqDialog
    data class RenameProfile(val name: String) : PeqDialog
    data class DeleteProfile(val name: String) : PeqDialog
    data class EditValue(val bandIndex: Int, val field: PeqField) : PeqDialog
    data class TypePicker(val bandIndex: Int) : PeqDialog
    data class ConfirmOverwrite(val name: String) : PeqDialog
    data class ConfirmRenameOverwrite(val oldName: String, val newName: String) : PeqDialog
}

/**
 * The PEQ tab: live response graph with draggable band points, per-band
 * editors, named profiles, and AutoEQ/JSON import-export. Styled with the
 * same glass settings cards as the Dynamic/Manual tabs.
 */
@Composable
internal fun PeqSection(enabled: Boolean) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val bands by AppSettings.peqBands.collectAsStateWithLifecycle()
    val profileName by AppSettings.peqProfileName.collectAsStateWithLifecycle()
    val savedPresets by AppSettings.savedPeqPresets.collectAsStateWithLifecycle()
    val autoMakeup by AppSettings.peqAutoMakeup.collectAsStateWithLifecycle()
    val preampDb by AppSettings.equalizerPreampDb.collectAsStateWithLifecycle()
    val profileDirty by AppSettings.peqProfileDirty.collectAsStateWithLifecycle()

    var selectedBand by remember { mutableIntStateOf(0) }
    var dialog by remember { mutableStateOf<PeqDialog?>(null) }

    // Band edits persist debounced; leaving the tab/screen inside the
    // window must land the last edit, not drop it.
    DisposableEffect(Unit) {
        onDispose { AppSettings.flushPeqPersist() }
    }
    // A profile/import/delete can shrink the list under the selection.
    LaunchedEffect(bands.size) {
        selectedBand = selectedBand.coerceIn(0, (bands.size - 1).coerceAtLeast(0))
    }
    // Saveable so rotation while the SAF picker is open keeps the content.
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }

    fun toast(message: String, long: Boolean = false) {
        Toast.makeText(
            context,
            message,
            if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
        ).show()
    }

    /** `.txt` folds user preamp + make-up; warn if that fold would clamp. */
    fun warnIfTxtPreampClamps() {
        if (PeqProfileCodec.txtPreampWouldClamp(AppSettings.currentPeqProfile())) {
            toast(context.getString(R.string.peq_txt_preamp_clamped), long = true)
        }
    }

    fun applyImport(text: String, fallbackName: String) {
        val result = PeqProfileCodec.parse(text, fallbackName)
        val profile = result.profile
        if (profile == null) {
            toast(
                context.getString(
                    R.string.peq_import_failed,
                    result.error ?: context.getString(R.string.unknown_error),
                ),
            )
            return
        }
        AppSettings.applyPeqProfile(profile, result.hasExplicitPreamp)
        selectedBand = 0
        if (result.warnings.isEmpty()) {
            toast(context.getString(R.string.peq_imported, profile.name))
        } else {
            toast(result.warnings.joinToString("\n"), long = true)
        }
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (text, name) = withContext(Dispatchers.IO) {
                val displayName = runCatching {
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                }.getOrNull()
                val content = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                content to displayName?.substringBeforeLast('.')?.ifBlank { null }
            }
            if (text.isNullOrBlank()) {
                toast(
                    context.getString(
                        R.string.peq_import_failed,
                        context.getString(R.string.peq_import_blank_file),
                    ),
                )
            } else {
                applyImport(text, name ?: "Imported PEQ")
            }
        }
    }

    val exportTxtPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingExport
        pendingExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (content == null) {
            toast(context.getString(R.string.peq_export_failed))
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(content)
                    }
                }.isSuccess
            }
            toast(
                context.getString(
                    if (ok) R.string.peq_exported else R.string.peq_export_failed,
                ),
            )
        }
    }
    val exportJsonPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val content = pendingExport
        pendingExport = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (content == null) {
            toast(context.getString(R.string.peq_export_failed))
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                        it.write(content)
                    }
                }.isSuccess
            }
            toast(
                context.getString(
                    if (ok) R.string.peq_exported else R.string.peq_export_failed,
                ),
            )
        }
    }

    fun updateBand(index: Int, band: PeqBand) {
        if (index !in bands.indices) return
        AppSettings.setPeqBands(bands.toMutableList().also { it[index] = band.clamped() })
    }

    val curve = remember(bands, autoMakeup) { peqCurve(bands, autoMakeup) }
    // Total headroom the DSP applies on top of the bands: auto make-up
    // (inside the curve) + the PEQ user preamp, each exactly once. The
    // graph dots sit on this offset curve, not on raw band gain.
    val offsetDb = curve.preampDb + preampDb
    // Log grid plus every enabled band's exact centre and Q-scaled
    // neighbours, so narrow high-Q peaks render at their true height.
    val response = remember(bands, curve, preampDb) {
        val frequencies = ArrayList<Float>(97 + bands.size * 9)
        for (point in 0 until 97) {
            frequencies += 20f * exp(ln(1_000f) * point / 96f)
        }
        for (band in bands) {
            if (!band.enabled) continue
            for (fraction in floatArrayOf(0f, -0.125f, 0.125f, -0.25f, 0.25f, -0.5f, 0.5f, -1f, 1f)) {
                frequencies += (band.frequencyHz * exp(fraction / band.q))
                    .coerceIn(PeqLimits.MIN_HZ, PeqLimits.MAX_HZ)
            }
        }
        frequencies.sort()
        val values = responseCurveDbAt(curve, preampDb, frequencies)
        frequencies.zip(values)
    }

    // Editing groups dim with the master switch; profile management and
    // import/export below stay fully usable while EQ is off.
    Column(Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.38f }) {
    SettingsGroup(
        header = stringResource(R.string.equalizer_peq),
        footer = stringResource(R.string.equalizer_peq_footer),
    ) {
        PeqGraph(
            response = response,
            bands = bands,
            offsetDb = offsetDb,
            selectedBand = selectedBand.coerceIn(0, (bands.size - 1).coerceAtLeast(0)),
            enabled = enabled,
            onSelectBand = { selectedBand = it },
            onBandDrag = { index, frequencyHz, gainDb ->
                val band = bands.getOrNull(index) ?: return@PeqGraph
                updateBand(
                    index,
                    band.copy(
                        frequencyHz = frequencyHz,
                        gainDb = if (band.type.shapesAtZeroGain) band.gainDb else gainDb,
                    ),
                )
            },
        )
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.Tune,
            title = stringResource(R.string.peq_auto_makeup),
            subtitle = stringResource(R.string.peq_auto_makeup_footer),
            trailing = {
                Switch(
                    checked = autoMakeup,
                    onCheckedChange = { AppSettings.setPeqAutoMakeup(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                        checkedBorderColor = MaterialTheme.colorScheme.primary,
                    ),
                    enabled = enabled,
                )
            },
            onClick = { if (enabled) AppSettings.setPeqAutoMakeup(!autoMakeup) },
            enabled = enabled,
        )
    }

    SettingsGroup(header = stringResource(R.string.peq_bands)) {
        bands.forEachIndexed { index, band ->
            if (index > 0) RowDivider()
            PeqBandEditor(
                index = index,
                band = band,
                selected = index == selectedBand,
                enabled = enabled,
                canDelete = bands.size > PeqLimits.MIN_BANDS,
                onSelect = { selectedBand = index },
                onChange = { updateBand(index, it) },
                onDelete = {
                    AppSettings.setPeqBands(bands.filterIndexed { i, _ -> i != index })
                    selectedBand = when {
                        index < selectedBand -> selectedBand - 1
                        index == selectedBand ->
                            selectedBand.coerceAtMost((bands.size - 2).coerceAtLeast(0))
                        else -> selectedBand
                    }
                },
                onEditValue = { field -> dialog = PeqDialog.EditValue(index, field) },
                onPickType = { dialog = PeqDialog.TypePicker(index) },
            )
        }
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.Add,
            title = stringResource(R.string.peq_add_band),
            subtitle = stringResource(R.string.peq_band_count, bands.size, PeqLimits.MAX_BANDS),
            onClick = {
                if (bands.size < PeqLimits.MAX_BANDS) {
                    // Offset from the selected band so the new point is
                    // visible/grabbable instead of stacked under it.
                    val anchor = (bands.getOrNull(selectedBand)?.frequencyHz ?: 1_000f) * 1.5f
                    AppSettings.setPeqBands(bands + PeqBand(frequencyHz = anchor))
                    selectedBand = bands.size
                }
            },
            enabled = enabled && bands.size < PeqLimits.MAX_BANDS,
        )
        RowDivider()
        DestructiveRow(label = stringResource(R.string.peq_reset_flat), enabled = enabled) {
            AppSettings.resetPeqFlat()
            selectedBand = 0
        }
    }
    }

    SettingsGroup(header = stringResource(R.string.peq_profiles)) {
        SettingsRow(
            icon = Icons.Rounded.Tune,
            title = if (profileDirty && profileName != "PEQ") {
                stringResource(R.string.peq_profile_modified_name, profileName)
            } else {
                profileName
            },
            subtitle = stringResource(R.string.peq_current_profile, bands.count { it.enabled }),
            enabled = true,
        )
        savedPresets.forEach { preset ->
            RowDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        AppSettings.applySavedPeqPreset(preset.name)
                        selectedBand = 0
                    }
                    .padding(start = ROW_INSET, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        preset.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Text(
                        stringResource(
                            R.string.peq_preset_subtitle,
                            preset.bands.count { it.enabled },
                            formatSignedDb(preset.userPreampDb ?: preset.preampDb),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { dialog = PeqDialog.RenameProfile(preset.name) },
                ) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.rename),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { dialog = PeqDialog.DeleteProfile(preset.name) },
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.Add,
            title = stringResource(R.string.peq_save_profile),
            subtitle = stringResource(R.string.peq_save_profile_subtitle),
            onClick = { dialog = PeqDialog.SaveProfile },
            enabled = true,
        )
    }

    SettingsGroup(header = stringResource(R.string.peq_import_export)) {
        SettingsRow(
            icon = Icons.Rounded.FileUpload,
            title = stringResource(R.string.peq_import_file),
            subtitle = stringResource(R.string.peq_import_file_subtitle),
            onClick = {
                importPicker.launch(
                    arrayOf("text/plain", "application/json", "application/octet-stream", "*/*"),
                )
            },
            enabled = true,
        )
        RowDivider()
        SettingsRow(
            icon = Icons.AutoMirrored.Rounded.Notes,
            title = stringResource(R.string.peq_import_paste),
            onClick = { dialog = PeqDialog.PasteImport },
            enabled = true,
        )
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.ContentCopy,
            title = stringResource(R.string.peq_export_copy_txt),
            onClick = {
                warnIfTxtPreampClamps()
                clipboard.setText(
                    AnnotatedString(PeqProfileCodec.toAutoEqTxt(AppSettings.currentPeqProfile())),
                )
                toast(context.getString(R.string.peq_copied))
            },
            enabled = true,
        )
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.ContentCopy,
            title = stringResource(R.string.peq_export_copy_json),
            onClick = {
                clipboard.setText(
                    AnnotatedString(PeqProfileCodec.toJson(AppSettings.currentPeqProfile())),
                )
                toast(context.getString(R.string.peq_copied))
            },
            enabled = true,
        )
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.FileDownload,
            title = stringResource(R.string.peq_export_file_txt),
            onClick = {
                warnIfTxtPreampClamps()
                pendingExport = PeqProfileCodec.toAutoEqTxt(AppSettings.currentPeqProfile())
                exportTxtPicker.launch("${profileName.ifBlank { "PEQ" }}.txt")
            },
            enabled = true,
        )
        RowDivider()
        SettingsRow(
            icon = Icons.Rounded.FileDownload,
            title = stringResource(R.string.peq_export_file_json),
            onClick = {
                pendingExport = PeqProfileCodec.toJson(AppSettings.currentPeqProfile())
                exportJsonPicker.launch("${profileName.ifBlank { "PEQ" }}.json")
            },
            enabled = true,
        )
    }

    when (val current = dialog) {
        null -> Unit
        PeqDialog.PasteImport -> PeqTextDialog(
            title = stringResource(R.string.peq_import_paste),
            initial = "",
            hint = stringResource(R.string.peq_paste_hint),
            confirmLabel = stringResource(R.string.peq_import),
            singleLine = false,
            onDismiss = { dialog = null },
            onConfirm = { text ->
                dialog = null
                applyImport(text, "Imported PEQ")
            },
        )
        PeqDialog.SaveProfile -> PeqTextDialog(
            title = stringResource(R.string.peq_save_profile),
            initial = profileName,
            hint = stringResource(R.string.peq_profile_name),
            confirmLabel = stringResource(R.string.save),
            singleLine = true,
            onDismiss = { dialog = null },
            onConfirm = { name ->
                when {
                    name.isBlank() ->
                        toast(context.getString(R.string.peq_profile_name_blank))
                    savedPresets.any { it.name.equals(name, ignoreCase = true) } ->
                        dialog = PeqDialog.ConfirmOverwrite(name)
                    else -> {
                        dialog = null
                        AppSettings.savePeqPreset(name)
                    }
                }
            },
        )
        is PeqDialog.RenameProfile -> PeqTextDialog(
            title = stringResource(R.string.rename),
            initial = current.name,
            hint = stringResource(R.string.peq_profile_name),
            confirmLabel = stringResource(R.string.save),
            singleLine = true,
            onDismiss = { dialog = null },
            onConfirm = { name ->
                when {
                    name.isBlank() ->
                        toast(context.getString(R.string.peq_profile_name_blank))
                    savedPresets.any {
                        it.name.equals(name, ignoreCase = true) &&
                            !it.name.equals(current.name, ignoreCase = true)
                    } -> dialog = PeqDialog.ConfirmRenameOverwrite(current.name, name)
                    else -> {
                        dialog = null
                        AppSettings.renamePeqPreset(current.name, name)
                    }
                }
            },
        )
        is PeqDialog.ConfirmOverwrite -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.peq_save_profile)) },
            text = {
                Text(stringResource(R.string.peq_overwrite_profile_confirm, current.name))
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    AppSettings.savePeqPreset(current.name)
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
        is PeqDialog.ConfirmRenameOverwrite -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                Text(stringResource(R.string.peq_overwrite_profile_confirm, current.newName))
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    AppSettings.renamePeqPreset(current.oldName, current.newName)
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
        is PeqDialog.DeleteProfile -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.peq_delete_profile_confirm, current.name)) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    AppSettings.deletePeqPreset(current.name)
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
        is PeqDialog.EditValue -> {
            val band = bands.getOrNull(current.bandIndex)
            if (band == null) {
                dialog = null
            } else {
                val (label, initial) = when (current.field) {
                    PeqField.FREQUENCY -> stringResource(R.string.peq_frequency) to
                        formatPlain(band.frequencyHz)
                    PeqField.GAIN -> stringResource(R.string.peq_gain) to formatPlain(band.gainDb)
                    PeqField.Q -> stringResource(R.string.peq_q) to formatPlain(band.q)
                }
                PeqTextDialog(
                    title = label,
                    initial = initial,
                    hint = label,
                    confirmLabel = stringResource(R.string.save),
                    singleLine = true,
                    numeric = true,
                    onDismiss = { dialog = null },
                    onConfirm = { text ->
                        val value = text.replace(',', '.').toFloatOrNull()
                        if (value == null || !value.isFinite()) {
                            toast(context.getString(R.string.peq_invalid_value))
                        } else {
                            dialog = null
                            updateBand(
                                current.bandIndex,
                                when (current.field) {
                                    PeqField.FREQUENCY -> band.copy(frequencyHz = value)
                                    PeqField.GAIN -> band.copy(gainDb = value)
                                    PeqField.Q -> band.copy(q = value)
                                },
                            )
                        }
                    },
                )
            }
        }
        is PeqDialog.TypePicker -> {
            val band = bands.getOrNull(current.bandIndex)
            if (band == null) {
                dialog = null
            } else {
                AlertDialog(
                    onDismissRequest = { dialog = null },
                    title = { Text(stringResource(R.string.peq_type)) },
                    text = {
                        Column {
                            FilterKind.entries.forEach { kind ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            dialog = null
                                            updateBand(current.bandIndex, band.copy(type = kind))
                                        }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        kind.autoEqCode,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.width(44.dp),
                                    )
                                    Text(
                                        stringResource(peqTypeNameRes(kind)),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        TextButton(onClick = { dialog = null }) {
                            Text(stringResource(R.string.cancel))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PeqGraph(
    response: List<Pair<Float, Float>>,
    bands: List<PeqBand>,
    offsetDb: Float,
    selectedBand: Int,
    enabled: Boolean,
    onSelectBand: (Int) -> Unit,
    onBandDrag: (Int, Float, Float) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val dotRing = MaterialTheme.colorScheme.background
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val latestBands by rememberUpdatedState(bands)
    val latestDrag by rememberUpdatedState(onBandDrag)
    val latestSelect by rememberUpdatedState(onSelectBand)
    // The gesture block outlives composition; the offset moves as
    // make-up recomputes during a drag, so read it live.
    val latestOffsetDb by rememberUpdatedState(offsetDb)

    fun bandOffset(band: PeqBand, width: Float, height: Float, offset: Float): Offset {
        val x = (ln(band.frequencyHz / 20f) / ln(1_000f)).coerceIn(0f, 1f) * width
        // Dots sit on the audible curve: band gain plus the total
        // headroom offset the response line already includes. Plotting
        // raw gain left 0 dB dots far above a make-up-shifted curve.
        val gain = (if (band.type.shapesAtZeroGain) 0f else band.gainDb) + offset
        val y = (0.5f - gain.coerceIn(-15f, 15f) / 30f) * height
        return Offset(x, y)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = ROW_INSET, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.peq_response),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (kotlin.math.abs(offsetDb) >= 0.05f) {
                Text(
                    "${if (offsetDb > 0f) "+" else ""}${"%.1f".format(Locale.ROOT, offsetDb)} dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                "+15 / 0 / −15 dB",
                style = MaterialTheme.typography.labelSmall,
                color = primary.copy(alpha = if (enabled) 1f else 0.55f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    // Claim the gesture on down like TonePad, but only when
                    // the touch actually lands on an enabled band point:
                    // empty-space touches stay unconsumed so the parent
                    // verticalScroll can take them, and disabled bands are
                    // never grabbable.
                    val grabRadiusPx = 44.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val current = latestBands
                        if (current.isEmpty() || size.width == 0) return@awaitEachGesture
                        var hit = -1
                        var hitDistanceSq = grabRadiusPx * grabRadiusPx
                        for (index in current.indices) {
                            if (!current[index].enabled) continue
                            val point = bandOffset(
                                current[index],
                                size.width.toFloat(),
                                size.height.toFloat(),
                                latestOffsetDb,
                            )
                            val dx = point.x - down.position.x
                            val dy = point.y - down.position.y
                            val distanceSq = dx * dx + dy * dy
                            if (distanceSq <= hitDistanceSq) {
                                hitDistanceSq = distanceSq
                                hit = index
                            }
                        }
                        if (hit < 0) return@awaitEachGesture
                        down.consume()
                        latestSelect(hit)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (change.positionChanged()) {
                                change.consume()
                                val fractionX = (change.position.x / size.width)
                                    .coerceIn(0f, 1f)
                                val frequency = 20f * exp(ln(1_000f) * fractionX)
                                // Inverse of bandOffset: the finger is on
                                // the offset curve, the band stores raw
                                // gain. Without subtracting the offset a
                                // drag jumped the band by the make-up.
                                val gain = (0.5f - change.position.y / size.height) * 30f -
                                    latestOffsetDb
                                latestDrag(hit, frequency, gain.coerceIn(-15f, 15f))
                            }
                        }
                    }
                }
        ) {
            Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                for (line in 0..4) {
                    val y = size.height * line / 4f
                    drawLine(
                        if (line == 2) grid.copy(alpha = 0.45f) else grid,
                        Offset(0f, y),
                        Offset(size.width, y),
                        if (line == 2) 1.5.dp.toPx() else 1.dp.toPx(),
                    )
                }
                // Log-frequency gridlines at 100 Hz, 1 kHz, 10 kHz.
                listOf(100f, 1_000f, 10_000f).forEach { hz ->
                    val x = (ln(hz / 20f) / ln(1_000f)) * size.width
                    drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                if (response.size >= 2) {
                    val points = response.map { (hz, value) ->
                        Offset(
                            x = (ln(hz / 20f) / ln(1_000f)).coerceIn(0f, 1f) * size.width,
                            y = (0.5f - value.coerceIn(-15f, 15f) / 30f) * size.height,
                        )
                    }
                    val curve = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        points.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    // Fill to the 0 dB line: deviation from flat.
                    val fill = Path().apply {
                        addPath(curve)
                        lineTo(points.last().x, size.height / 2f)
                        lineTo(points.first().x, size.height / 2f)
                        close()
                    }
                    drawPath(
                        fill,
                        Brush.verticalGradient(
                            listOf(primary.copy(alpha = 0.26f), primary.copy(alpha = 0.015f)),
                        ),
                    )
                    drawPath(
                        curve,
                        color = primary.copy(alpha = if (enabled) 1f else 0.45f),
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                }
                bands.forEachIndexed { index, band ->
                    val point = bandOffset(band, size.width, size.height, offsetDb)
                    val selected = index == selectedBand
                    if (!band.enabled) {
                        // Disabled bands stay visible (dim, hollow) so
                        // their position isn't a mystery; still not
                        // grabbable, matching the gesture hit test.
                        drawCircle(
                            color = primary.copy(alpha = 0.35f),
                            radius = 4.5.dp.toPx(),
                            center = point,
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                        return@forEachIndexed
                    }
                    drawCircle(
                        color = primary.copy(alpha = if (selected) 0.35f else 0.18f),
                        radius = if (selected) 13.dp.toPx() else 9.dp.toPx(),
                        center = point,
                    )
                    // Background ring so the dot stays readable where it
                    // sits on the curve line itself.
                    drawCircle(
                        color = dotRing,
                        radius = (if (selected) 6.dp.toPx() else 4.5.dp.toPx()) + 1.5.dp.toPx(),
                        center = point,
                    )
                    drawCircle(
                        color = primary,
                        radius = if (selected) 6.dp.toPx() else 4.5.dp.toPx(),
                        center = point,
                    )
                }
            }
        }
        // True log positions (20 Hz-20 kHz), not evenly spaced: the
        // old row put "10kHz" at the 2 kHz position.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val plotWidth = maxWidth
            listOf(
                20f to "20Hz", 100f to "100Hz", 1_000f to "1kHz",
                10_000f to "10kHz", 20_000f to "20kHz",
            ).forEach { (hz, label) ->
                val fraction = (ln(hz / 20f) / ln(1_000f)).coerceIn(0f, 1f)
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.offset(
                        x = (plotWidth * fraction - 16.dp).coerceIn(0.dp, plotWidth - 32.dp),
                    ),
                )
            }
        }
    }
}

@Composable
private fun PeqBandEditor(
    index: Int,
    band: PeqBand,
    selected: Boolean,
    enabled: Boolean,
    canDelete: Boolean,
    onSelect: () -> Unit,
    onChange: (PeqBand) -> Unit,
    onDelete: () -> Unit,
    onEditValue: (PeqField) -> Unit,
    onPickType: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0f)
                },
            )
            .padding(horizontal = ROW_INSET, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.peq_band, index + 1),
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = enabled) { onSelect() }
                    .padding(vertical = 6.dp),
            )
            Text(
                band.type.autoEqCode,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        RoundedCornerShape(50),
                    )
                    .clickable(enabled = enabled) {
                        onSelect()
                        onPickType()
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = band.enabled,
                onCheckedChange = { onChange(band.copy(enabled = it)) },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedBorderColor = MaterialTheme.colorScheme.primary,
                ),
                enabled = enabled,
            )
            IconButton(onClick = onDelete, enabled = enabled && canDelete) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.peq_delete_band),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
        val bandEnabled = enabled && band.enabled
        PeqSliderRow(
            label = stringResource(R.string.peq_frequency),
            valueText = formatFrequencyHz(band.frequencyHz),
            value = (ln(band.frequencyHz / 20f) / ln(1_000f)).coerceIn(0f, 1f),
            valueRange = 0f..1f,
            enabled = bandEnabled,
            onValueChange = { fraction ->
                onSelect()
                onChange(band.copy(frequencyHz = 20f * exp(ln(1_000f) * fraction)))
            },
            onTapValue = { onEditValue(PeqField.FREQUENCY) },
        )
        PeqSliderRow(
            label = stringResource(R.string.peq_gain),
            valueText = "${formatSignedDb(band.gainDb)} dB",
            value = band.gainDb,
            valueRange = -PeqLimits.MAX_GAIN_DB..PeqLimits.MAX_GAIN_DB,
            enabled = bandEnabled && !band.type.shapesAtZeroGain,
            onValueChange = { gain ->
                onSelect()
                onChange(band.copy(gainDb = (gain * 10f).roundToInt() / 10f))
            },
            onTapValue = { onEditValue(PeqField.GAIN) },
        )
        PeqSliderRow(
            label = stringResource(R.string.peq_q),
            valueText = "Q ${formatPlain(band.q)}",
            value = (ln(band.q / PeqLimits.MIN_Q) / ln(PeqLimits.MAX_Q / PeqLimits.MIN_Q))
                .coerceIn(0f, 1f),
            valueRange = 0f..1f,
            enabled = bandEnabled,
            onValueChange = { fraction ->
                onSelect()
                val q = PeqLimits.MIN_Q * exp(ln(PeqLimits.MAX_Q / PeqLimits.MIN_Q) * fraction)
                onChange(band.copy(q = (q * 100f).roundToInt() / 100f))
            },
            onTapValue = { onEditValue(PeqField.Q) },
        )
    }
}

@Composable
private fun PeqSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onTapValue: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(86.dp),
        )
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    RoundedCornerShape(8.dp),
                )
                .clickable(enabled = enabled) { onTapValue() }
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PeqTextDialog(
    title: String,
    initial: String,
    hint: String,
    confirmLabel: String,
    singleLine: Boolean,
    numeric: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(hint) },
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 6,
                maxLines = if (singleLine) 1 else 12,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

private fun peqTypeNameRes(kind: FilterKind): Int = when (kind) {
    FilterKind.BELL -> R.string.peq_type_pk
    FilterKind.LOW_SHELF -> R.string.peq_type_ls
    FilterKind.HIGH_SHELF -> R.string.peq_type_hs
    FilterKind.LOW_PASS -> R.string.peq_type_lp
    FilterKind.HIGH_PASS -> R.string.peq_type_hp
    FilterKind.NOTCH -> R.string.peq_type_no
}

private fun formatFrequencyHz(hz: Float): String = when {
    hz >= 10_000f -> "${(hz / 100f).roundToInt() / 10f} kHz"
    hz >= 1_000f -> "${(hz / 10f).roundToInt() / 100f} kHz"
    else -> "${hz.roundToInt()} Hz"
}

private fun formatSignedDb(value: Float): String =
    "${if (value > 0f) "+" else ""}${"%.1f".format(Locale.ROOT, value)}"

private fun formatPlain(value: Float): String =
    "%.2f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')
