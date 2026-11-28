package com.phms.app.vitals

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.phms.app.RequiredFieldsNote
import com.phms.app.data.VitalLimitEntity
import com.phms.app.data.VitalSignEntity
import com.phms.app.phmsContentPanel
import com.phms.app.phmsHoverLift
import com.phms.app.requiredField
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private enum class VitalsTab(val label: String) { Readings("Readings"), Record("Record"), Limits("Limits") }

/** Shown after a save whose reading is outside the limits in force (VIT-004, MON-004 user notice). */
private data class OutOfLimitNotice(val text: String)

internal const val SAVE_FAILED = "Could not save the reading. Please try again."
internal const val SESSION_ENDED = "Your session ended. Please sign in again."
internal const val NOT_AVAILABLE = "This reading is no longer available."
internal const val LOAD_FAILED = "Could not load the reading. Please try again."
internal const val CHANGED_ELSEWHERE = "This reading was changed after you opened it. Go back and open it again."

/** Time zone used to show and enter reading times; the service's zone. */
internal val LocalVitalZone = staticCompositionLocalOf<ZoneId> { ZoneId.systemDefault() }
internal const val DEMO_NOTE =
    "Default limits are demonstration values from the project documentation, not medical advice."

/**
 * Vital Signs (VIT-001 to VIT-004) for the signed-in session behind [service].
 *
 * Health records are rendered only from [com.phms.app.session.SessionDisplay.displayed]; the
 * displays' `state` flows are read only to recompose. No list of readings or limits is kept in
 * remembered state.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun VitalSignsScreen(service: VitalSignsService, onExit: () -> Unit) {
    val repository = service.repository
    val readingsDisplay = remember(repository) { repository.newDisplay(emptyList<VitalSignEntity>()) }
    val limitsDisplay = remember(repository) { repository.newDisplay(emptyList<VitalLimitEntity>()) }
    LaunchedEffect(readingsDisplay) { readingsDisplay.collectFrom(repository.observeReadings()) }
    LaunchedEffect(limitsDisplay) { limitsDisplay.collectFrom(repository.observeLimits()) }
    // Read only so this screen recomposes on new records and on session changes.
    readingsDisplay.state.collectAsState(initial = null).value
    limitsDisplay.state.collectAsState(initial = null).value

    // Render-time gate: once this login has ended (logout, idle expiry, account switch or a new
    // login), nothing from it is shown, including open forms and dialogs.
    if (!repository.isSessionCurrent()) {
        SessionEndedPanel(onExit)
        return
    }

    var tab by rememberSaveable { mutableStateOf(VitalsTab.Readings) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editingLimits by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<OutOfLimitNotice?>(null) }
    var busy by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    fun showTab(next: VitalsTab) {
        if (busy) return
        focus.clearFocus()
        editingId = null
        editingLimits = null
        if (next != VitalsTab.Readings) status = null
        tab = next
    }

    fun saved(result: VitalSaveResult.Saved, message: String) {
        status = message
        val reading = result.reading
        if (result.outOfLimit) {
            notice = OutOfLimitNotice(outOfLimitText(reading.type, reading.value1, reading.value2, reading.unit, result.limits))
        }
        editingId = null
        tab = VitalsTab.Readings
    }

    BackHandler(enabled = !busy) {
        when {
            editingId != null -> editingId = null
            editingLimits != null -> editingLimits = null
            tab != VitalsTab.Readings -> showTab(VitalsTab.Readings)
            else -> onExit()
        }
    }

    notice?.let {
        AlertDialog(
            onDismissRequest = { notice = null },
            title = { Text("Reading outside your limits") },
            text = { Text(it.text) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } }
        )
    }

    CompositionLocalProvider(LocalVitalZone provides service.zoneId()) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // Narrow screens or large text: whole-word scrollable tabs and a smaller header.
    val compact = maxWidth < 440.dp || LocalDensity.current.fontScale > 1.15f
    val keyboardOpen = WindowInsets.isImeVisible
    Column(Modifier.fillMaxSize()) {
        if (!keyboardOpen) { // Give the form the room while typing.
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, top = if (compact) 8.dp else 16.dp, end = 16.dp, bottom = if (compact) 8.dp else 12.dp)
                    .phmsContentPanel().padding(if (compact) 14.dp else 20.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)
            ) {
                if (!compact) {
                    Text("Health tracking", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                com.phms.app.PhmsPageHeading("Vital Signs", compact = compact)
            }
        }
        val tabs: @Composable () -> Unit = {
            VitalsTab.entries.forEach { entry ->
                Tab(
                    selected = tab == entry,
                    colors = TabDefaults.tabColors(
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    onClick = { showTab(entry) },
                    enabled = !busy,
                    text = { Text(entry.label, textAlign = TextAlign.Center, softWrap = !compact) }
                )
            }
        }
        if (compact) {
            PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) { tabs() }
        } else {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) { tabs() }
        }
        val formModifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 18.dp).phmsContentPanel().padding(20.dp)
        val editId = editingId
        val limitsType = editingLimits?.let(VitalType::fromCode)
        when {
            editId != null -> Column(formModifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                EditReadingForm(
                    service = service, readingId = editId, busy = busy, onBusy = { busy = it },
                    onSaved = { saved(it, "Reading updated") },
                    onCancel = { editingId = null },
                    onExit = onExit
                )
            }
            tab == VitalsTab.Record -> Column(formModifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ReadingForm(
                    title = "Record a reading",
                    initial = remember { blankInput(VitalType.BLOOD_PRESSURE, service) },
                    draftKey = "new",
                    baseline = null,
                    typeLocked = false,
                    busy = busy,
                    onBusy = { busy = it },
                    submit = service::record,
                    onSaved = { saved(it, "Reading saved") },
                    onCancel = { showTab(VitalsTab.Readings) },
                    onExit = onExit
                )
            }
            tab == VitalsTab.Limits && limitsType != null -> Column(formModifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                LimitsForm(
                    service = service,
                    current = effectiveLimits(limitsDisplay.displayed()).first { it.type == limitsType },
                    busy = busy,
                    onBusy = { busy = it },
                    onDone = { message -> status = message; editingLimits = null },
                    onCancel = { editingLimits = null }
                )
            }
            tab == VitalsTab.Limits -> LimitsList(
                limits = effectiveLimits(limitsDisplay.displayed()),
                status = status,
                modifier = Modifier.weight(1f),
                onChange = { status = null; editingLimits = it.code },
                onExit = onExit
            )
            else -> ReadingsList(
                readings = readingsDisplay.displayed(),
                zone = service.zoneId(),
                status = status,
                modifier = Modifier.weight(1f),
                onRecord = { showTab(VitalsTab.Record) },
                onEdit = { status = null; editingId = it },
                onExit = onExit
            )
        }
    }
    }
    }
}

@Composable
private fun SessionEndedPanel(onExit: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp).phmsContentPanel().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        com.phms.app.PhmsPageHeading("Vital Signs")
        Text(SESSION_ENDED, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onExit) { Text("Exit screen") }
    }
}

private fun blankInput(type: VitalType, service: VitalSignsService): VitalReadingInput {
    val now = Instant.ofEpochMilli(service.now()).atZone(service.zoneId())
    return VitalReadingInput(
        typeCode = type.code, value1 = "", value2 = "", unit = "",
        date = now.toLocalDate().format(VitalValidator.DATE), time = now.toLocalTime().format(VitalValidator.TIME)
    )
}

private fun outOfLimitText(type: VitalType, value1: Double, value2: Double?, unit: String, limits: VitalLimits): String {
    val reading = valueText(type, value1, value2, unit)
    val range = limitText(type, limits)
    return "${type.label} $reading is outside your limits ($range). This is a demonstration check, " +
        "not medical advice. Alerts to your contacts will be sent once Monitoring is available."
}

internal fun valueText(type: VitalType, value1: Double, value2: Double?, unit: String): String =
    if (type.hasSecondValue && value2 != null) "${VitalValidator.format(value1)}/${VitalValidator.format(value2)} $unit"
    else "${VitalValidator.format(value1)} $unit"

internal fun limitText(type: VitalType, limits: VitalLimits): String {
    fun range(r: VitalRange) = "${VitalValidator.format(r.min)} to ${VitalValidator.format(r.max)}"
    val second = limits.second
    return if (type.hasSecondValue && second != null) {
        "${type.firstLabel.lowercase()} ${range(limits.first)}, ${type.secondLabel!!.lowercase()} ${range(second)} ${type.unit}"
    } else "${range(limits.first)} ${type.unit}"
}

private val CARD_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")

@Composable
private fun ReadingsList(
    readings: List<VitalSignEntity>,
    zone: ZoneId,
    status: String?,
    modifier: Modifier,
    onRecord: () -> Unit,
    onEdit: (Long) -> Unit,
    onExit: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        status?.let {
            item {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (readings.isEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("No readings saved yet")
                    Button(onClick = onRecord) { Text("Record a reading") }
                }
            }
        } else {
            item { Text("Select a reading to edit it.", style = MaterialTheme.typography.bodySmall) }
            items(readings, key = { it.id }) { reading -> ReadingCard(reading, zone, onClick = { onEdit(reading.id) }) }
        }
        item { TextButton(onClick = onExit) { Text("Back to Dashboard") } }
    }
}

@Composable
private fun ReadingCard(reading: VitalSignEntity, zone: ZoneId, onClick: () -> Unit) {
    val type = VitalType.fromCode(reading.type)
    val label = type?.label ?: reading.type
    val value = if (type != null) valueText(type, reading.value1, reading.value2, reading.unit)
    else "${VitalValidator.format(reading.value1)} ${reading.unit}"
    val time = Instant.ofEpochMilli(reading.recordedAt).atZone(zone).format(CARD_TIME)
    val statusText = if (reading.outOfLimit) "Outside limits" else "Within limits"
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().phmsHoverLift()
            .semantics { contentDescription = "$label $value, $time, $statusText. Edit reading" },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (reading.outOfLimit) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(time, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (reading.outOfLimit) "⚠ Outside limits" else "Within limits",
                    color = if (reading.outOfLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge
                )
                if (reading.updatedAt > 0) Text("Edited", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun EditReadingForm(
    service: VitalSignsService,
    readingId: Long,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    onSaved: (VitalSaveResult.Saved) -> Unit,
    onCancel: () -> Unit,
    onExit: () -> Unit
) {
    // The one reading being corrected, loaded through the session-checked owner-scoped read.
    var load by remember(readingId) { mutableStateOf<VitalEditLoad?>(null) }
    var attempt by remember(readingId) { mutableIntStateOf(0) }
    LaunchedEffect(readingId, attempt) {
        load = null
        load = service.loadForEdit(readingId)
    }
    when (val current = load) {
        null -> CircularProgressIndicator()
        is VitalEditLoad.Loaded -> ReadingForm(
            title = "Edit reading",
            initial = current.reading.input,
            // Reading, revision and the zone its date/time fields were shown in.
            draftKey = editDraftKey(current.reading),
            baseline = current.reading,
            typeLocked = true,
            busy = busy,
            onBusy = onBusy,
            submit = { service.edit(readingId, it, current.reading) },
            onSaved = onSaved,
            onCancel = onCancel,
            onExit = onExit
        )
        else -> {
            val text = when (current) {
                VitalEditLoad.NotFound -> NOT_AVAILABLE
                VitalEditLoad.SessionEnded -> SESSION_ENDED
                else -> LOAD_FAILED
            }
            Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            if (current == VitalEditLoad.Failed) {
                Button(onClick = { attempt++ }) { Text("Retry") }
            }
            TextButton(onClick = onCancel) { Text("Back to readings") }
        }
    }
}

/**
 * Saved form fields, stamped with the reading and revision ([key]) they were started from, so a
 * draft restored after recreation is never paired with a newer revision of the reading.
 */
private data class Draft(
    val key: String,
    val typeCode: String,
    val value1: String,
    val value2: String,
    val unit: String,
    val date: String,
    val time: String,
    val occurrence: LocalOccurrence?
)

private fun VitalReadingInput.toDraft(key: String) = Draft(key, typeCode, value1, value2, unit, date, time, occurrence)

private val DraftSaver = listSaver<Draft, String?>(
    save = { listOf(it.key, it.typeCode, it.value1, it.value2, it.unit, it.date, it.time, it.occurrence?.encode()) },
    restore = { Draft(it[0]!!, it[1]!!, it[2]!!, it[3]!!, it[4]!!, it[5]!!, it[6]!!, LocalOccurrence.decode(it[7])) }
)

internal const val DRAFT_DISCARDED =
    "This reading changed after your unsaved edits were made, so those edits were discarded. Its current values are shown."
internal const val DRAFT_ZONE_CHANGED =
    "Your device time zone changed after your unsaved edits were made, so those edits were discarded. " +
        "The reading's saved date and time are shown in the current time zone."

/** Identity of an edit draft: reading id, revision, and the zone its date/time text was produced in. */
private fun editDraftKey(reading: EditableReading) = "edit|${reading.id}|${reading.version}|${reading.zoneId}"

/** Why a restored draft with [savedKey] cannot be used for [currentKey]. */
private fun discardReason(savedKey: String, currentKey: String): String {
    val saved = savedKey.split('|')
    val current = currentKey.split('|')
    val onlyZoneDiffers = saved.size == 4 && current.size == 4 && saved.subList(0, 3) == current.subList(0, 3)
    return if (onlyZoneDiffers) DRAFT_ZONE_CHANGED else DRAFT_DISCARDED
}

@Composable
private fun ReadingForm(
    title: String,
    initial: VitalReadingInput,
    draftKey: String,
    baseline: EditableReading?,
    typeLocked: Boolean,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    submit: suspend (VitalReadingInput) -> VitalSaveResult,
    onSaved: (VitalSaveResult.Saved) -> Unit,
    onCancel: () -> Unit,
    onExit: () -> Unit
) {
    var saved by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(initial.toDraft(draftKey)) }
    // A restored draft from another reading or revision is never used.
    val draft = if (saved.key == draftKey) saved else initial.toDraft(draftKey)
    var discarded by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(draftKey) {
        if (saved.key != draftKey) {
            discarded = discardReason(saved.key, draftKey)
            saved = initial.toDraft(draftKey)
        }
    }
    fun update(change: Draft.() -> Draft) {
        saved = draft.change()
    }
    var errors by remember { mutableStateOf(VitalReadingErrors()) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val type = VitalType.fromCode(draft.typeCode) ?: VitalType.BLOOD_PRESSURE
    val zone = LocalVitalZone.current
    val entry = VitalReadingInput(draft.typeCode, draft.value1, draft.value2, draft.unit, draft.date, draft.time, draft.occurrence)
    val keepsSavedTime = baseline?.timestampUnchanged(entry) == true
    val repeated = remember(draft.date, draft.time, zone) { VitalValidator.ambiguousOffsets(draft.date, draft.time, zone) }

    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    discarded?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
    RequiredFieldsNote()
    if (typeLocked) {
        Text("Type: ${type.label}", style = MaterialTheme.typography.titleMedium)
    } else {
        Text("Type *", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VitalType.entries.forEach { option ->
                FilterChip(
                    selected = option == type,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    enabled = !busy,
                    onClick = {
                        update {
                            copy(
                                typeCode = option.code,
                                value2 = if (option.hasSecondValue) value2 else "",
                                unit = if (unit in option.allowedUnits) unit else ""
                            )
                        }
                        errors = VitalReadingErrors()
                    },
                    label = { Text(option.label) }
                )
            }
        }
    }
    NumberField(
        label = if (type.hasSecondValue) "${type.firstLabel} *" else "${type.label} *",
        value = draft.value1, onChange = { update { copy(value1 = it) } }, error = errors.value1, enabled = !busy
    )
    if (type.hasSecondValue) {
        NumberField(
            label = "${type.secondLabel} *",
            value = draft.value2, onChange = { update { copy(value2 = it) } }, error = errors.value2, enabled = !busy
        )
    }
    // SRA §4.2/001 and /003: the user enters (and may correct) the unit. Only units with a
    // defined meaning for the type are offered; a saved unit outside that list is shown so it can
    // be corrected, and validation rejects it.
    Text("Unit *", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val options = (type.allowedUnits + listOfNotNull(draft.unit.takeIf { it.isNotBlank() && it !in type.allowedUnits })).distinct()
        options.forEach { option ->
            FilterChip(
                selected = option == draft.unit,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                enabled = !busy,
                onClick = { update { copy(unit = option) }; errors = errors.copy(unit = null) },
                label = { Text(option) },
                modifier = Modifier.semantics { contentDescription = "Unit $option" }
            )
        }
    }
    errors.unit?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Stack the fields when narrow or with large text so neither label nor value is clipped.
        val stacked = maxWidth < 440.dp || LocalDensity.current.fontScale > 1.15f
        // Changing the date or time always clears a fall-back occurrence choice.
        val dateField: @Composable (Modifier) -> Unit = { modifier ->
            TextInput("Date (YYYY-MM-DD) *", draft.date, { update { copy(date = it, occurrence = null) } }, errors.date, !busy, modifier)
        }
        val timeField: @Composable (Modifier) -> Unit = { modifier ->
            TextInput("Time (HH:MM) *", draft.time, { update { copy(time = it, occurrence = null) } }, errors.time, !busy, modifier)
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                dateField(Modifier.fillMaxWidth())
                timeField(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                dateField(Modifier.weight(1f))
                timeField(Modifier.weight(1f))
            }
        }
    }
    if (repeated.isNotEmpty()) {
        Text(
            if (keepsSavedTime) "This time occurs twice on this date. The saved occurrence is kept unless you choose the other one."
            else "This time occurs twice on this date (daylight-saving change). Which one? *",
            style = MaterialTheme.typography.labelLarge
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeated.forEachIndexed { index, offset ->
                val choice = LocalOccurrence(draft.date.trim(), draft.time.trim(), zone.id, offset.totalSeconds)
                FilterChip(
                    selected = draft.occurrence == choice,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    enabled = !busy,
                    onClick = { update { copy(occurrence = choice) } },
                    label = { Text("${if (index == 0) "First" else "Second"} (UTC${offset.id.replace("Z", "+00:00")})") }
                )
            }
        }
    }
    errors.type?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    message?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
    Button(
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        onClick = {
            message = null
            val input = entry
            onBusy(true)
            scope.launch {
                try {
                    when (val result = submit(input)) {
                        is VitalSaveResult.Saved -> {
                            errors = VitalReadingErrors()
                            onSaved(result)
                        }
                        is VitalSaveResult.Invalid -> errors = result.errors
                        VitalSaveResult.NotFound -> message = NOT_AVAILABLE
                        VitalSaveResult.Conflict -> message = CHANGED_ELSEWHERE
                        VitalSaveResult.SessionEnded -> message = SESSION_ENDED
                        VitalSaveResult.Failed -> message = SAVE_FAILED
                    }
                } finally {
                    onBusy(false)
                }
            }
        }
    ) { Text(if (busy) "Saving…" else "Submit") }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
        TextButton(onClick = onExit, enabled = !busy) { Text("Exit screen") }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, error: String?, enabled: Boolean) {
    TextInput(label, value, onChange, error, enabled, Modifier.fillMaxWidth(), KeyboardType.Decimal)
}

@Composable
private fun TextInput(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    error: String?,
    enabled: Boolean,
    modifier: Modifier,
    keyboard: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = modifier.requiredField(),
        enabled = enabled,
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        shape = MaterialTheme.shapes.medium
    )
}

@Composable
private fun LimitsList(
    limits: List<EffectiveLimits>,
    status: String?,
    modifier: Modifier,
    onChange: (VitalType) -> Unit,
    onExit: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        status?.let {
            item { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary) }
        }
        item {
            Text(
                "$DEMO_NOTE A reading equal to a limit is within limits. Changing limits does not change " +
                    "the status of readings already saved; editing a reading checks it again.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        items(limits, key = { it.type.code }) { entry ->
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(entry.type.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text(limitText(entry.type, entry.limits), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (entry.customized) "Your limits" else "Default limits",
                        Modifier.semantics { stateDescription = if (entry.customized) "Customized" else "Default" },
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedButton(
                        onClick = { onChange(entry.type) },
                        modifier = Modifier.semantics { contentDescription = "Change ${entry.type.label} limits" }
                    ) { Text("Change limits") }
                }
            }
        }
        item { TextButton(onClick = onExit) { Text("Back to Dashboard") } }
    }
}

@Composable
private fun LimitsForm(
    service: VitalSignsService,
    current: EffectiveLimits,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit
) {
    val type = current.type
    var min1 by rememberSaveable { mutableStateOf(VitalValidator.format(current.limits.first.min)) }
    var max1 by rememberSaveable { mutableStateOf(VitalValidator.format(current.limits.first.max)) }
    var min2 by rememberSaveable { mutableStateOf(current.limits.second?.min?.let(VitalValidator::format).orEmpty()) }
    var max2 by rememberSaveable { mutableStateOf(current.limits.second?.max?.let(VitalValidator::format).orEmpty()) }
    var errors by remember { mutableStateOf(VitalLimitErrors()) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun run(action: suspend () -> VitalLimitsSaveResult, success: String) {
        message = null
        onBusy(true)
        scope.launch {
            try {
                when (val result = action()) {
                    VitalLimitsSaveResult.Saved -> onDone(success)
                    is VitalLimitsSaveResult.Invalid -> errors = result.errors
                    VitalLimitsSaveResult.SessionEnded -> message = SESSION_ENDED
                    VitalLimitsSaveResult.Failed -> message = "Could not save the limits. Please try again."
                }
            } finally {
                onBusy(false)
            }
        }
    }

    Text("${type.label} limits", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    RequiredFieldsNote()
    Text(DEMO_NOTE, style = MaterialTheme.typography.bodySmall)
    Text("Default: ${limitText(type, type.defaultLimits)}", style = MaterialTheme.typography.bodyMedium)
    val minLabel = if (type.hasSecondValue) "${type.firstLabel} minimum" else "Minimum"
    val maxLabel = if (type.hasSecondValue) "${type.firstLabel} maximum" else "Maximum"
    NumberField("$minLabel (${type.unit}) *", min1, { min1 = it }, errors.min1, !busy)
    NumberField("$maxLabel (${type.unit}) *", max1, { max1 = it }, errors.max1, !busy)
    if (type.hasSecondValue) {
        NumberField("${type.secondLabel} minimum (${type.unit}) *", min2, { min2 = it }, errors.min2, !busy)
        NumberField("${type.secondLabel} maximum (${type.unit}) *", max2, { max2 = it }, errors.max2, !busy)
    }
    message?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
    Button(
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        onClick = {
            run({ service.saveLimits(VitalLimitsInput(type.code, min1, max1, min2, max2)) }, "${type.label} limits saved")
        }
    ) { Text(if (busy) "Saving…" else "Submit") }
    if (current.customized) {
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            onClick = { run({ service.resetLimits(type) }, "${type.label} limits reset to default") }
        ) { Text("Reset to default") }
    }
    TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") }
}
