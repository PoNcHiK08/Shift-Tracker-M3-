package com.vkurylo.shifttracker.ui.shift

import com.vkurylo.shifttracker.ui.components.InfoButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WorkOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkurylo.shifttracker.R
import com.vkurylo.shifttracker.domain.model.ShiftWithJob
import com.vkurylo.shifttracker.ui.components.EmptyState
import com.vkurylo.shifttracker.ui.components.textLengthSupport
import com.vkurylo.shifttracker.ui.components.ExpressiveFilterPill
import com.vkurylo.shifttracker.ui.components.JobColorDot
import com.vkurylo.shifttracker.ui.components.LocalSnackbarController
import com.vkurylo.shifttracker.ui.components.rememberDiscardGuard
import com.vkurylo.shifttracker.ui.components.PickerField
import com.vkurylo.shifttracker.ui.components.ChoiceButtonGroup
import com.vkurylo.shifttracker.ui.components.RollingMoney
import com.vkurylo.shifttracker.ui.components.RollingText
import com.vkurylo.shifttracker.ui.components.TimeDialog
import com.vkurylo.shifttracker.ui.components.composeColor
import com.vkurylo.shifttracker.ui.jobs.jobRatesLabel
import com.vkurylo.shifttracker.ui.util.EarningsModeTag
import com.vkurylo.shifttracker.ui.util.Formatters
import com.vkurylo.shifttracker.ui.util.hoursLabel
import com.vkurylo.shifttracker.ui.util.LocalEarningsDisplay
import com.vkurylo.shifttracker.ui.util.currentLocale
import com.vkurylo.shifttracker.ui.util.rateLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val BreakPresets = listOf(0, 15, 30, 45, 60)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditShiftScreen(
    onClose: () -> Unit,
    onManageJobs: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: EditShiftViewModel = hiltViewModel(),
    applyRate: ApplyRateViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val applyRateDialog by applyRate.dialog.collectAsStateWithLifecycle()
    val locale = currentLocale()
    val snackbar = LocalSnackbarController.current
    val resources = LocalResources.current

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                EditShiftEvent.Saved -> snackbar.show(resources.getString(R.string.shift_saved))
                EditShiftEvent.Missing -> snackbar.show(resources.getString(R.string.shift_missing))
                is EditShiftEvent.Deleted -> snackbar.show(
                    message = resources.getString(R.string.shift_deleted),
                    actionLabel = resources.getString(R.string.undo),
                    onAction = { viewModel.undoDelete(event.shift) },
                )
            }
            onClose()
        }
    }

    // "Apply to all shifts of this job": the result, with Undo. The editor stays open (its own shift is saved by Save).
    LaunchedEffect(applyRate) {
        applyRate.events.collect { event ->
            when (event) {
                is ApplyRateEvent.Applied -> snackbar.show(
                    message = resources.getQuantityString(R.plurals.apply_rate_done, event.count, event.count),
                    actionLabel = resources.getString(R.string.undo),
                    onAction = { applyRate.undo(event) { snackbar.show(resources.getString(R.string.apply_rate_undo_failed)) } },
                )
                ApplyRateEvent.Failed -> snackbar.show(resources.getString(R.string.apply_rate_failed))
            }
        }
    }

    // Close and system back ask "Discard changes?" first when something is unsaved.
    val close = rememberDiscardGuard(state.hasChanges && !state.saving, onClose)
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var showStartPicker by rememberSaveable { mutableStateOf(false) }
    var showEndPicker by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (state.isNew) R.string.new_shift else R.string.edit_shift)) },
                navigationIcon = {
                    IconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
                },
                actions = {
                    if (!state.isNew) {
                        // Like Save: only once the entry is loaded. A tap during loading used to set the
                        // "confirm delete" flag on a state the loader then replaced, so it did nothing.
                        IconButton(onClick = viewModel::requestDelete, enabled = !state.loading) {
                            Icon(Icons.Filled.DeleteOutline, stringResource(R.string.delete_shift))
                        }
                    }
                    TextButton(onClick = viewModel::save, enabled = !state.loading && state.jobs.isNotEmpty() && !state.saving) {
                        Text(stringResource(R.string.save))
                    }
                },
            )
        },
    ) { padding ->
        if (state.loading) return@Scaffold
        if (state.jobs.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.WorkOutline,
                title = stringResource(R.string.no_jobs_title),
                message = stringResource(R.string.no_jobs_message),
                modifier = Modifier.padding(padding),
                action = { Button(onClick = onManageJobs) { Text(stringResource(R.string.add_job)) } },
            )
            return@Scaffold
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            if (state.fromCalendar) CalendarLinkedHint()
            FieldLabel(stringResource(R.string.job))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.jobs.forEach { job ->
                    ExpressiveFilterPill(
                        selected = job.id == state.jobId,
                        onClick = { viewModel.selectJob(job) },
                        label = job.name,
                        leadingIcon = { JobColorDot(job.composeColor(), size = 12.dp) },
                    )
                }
            }
            if (state.showErrors && state.jobMissing) {
                Text(stringResource(R.string.error_job_required), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(16.dp))
            PickerField(
                label = stringResource(R.string.date),
                value = Formatters.fullDate(state.date, locale),
                icon = { Icon(Icons.Filled.Event, contentDescription = null) },
                onClick = { showDatePicker = true },
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PickerField(
                    label = stringResource(R.string.start_time),
                    value = Formatters.time(state.start),
                    icon = { Icon(Icons.Filled.Schedule, contentDescription = null) },
                    onClick = { showStartPicker = true },
                    modifier = Modifier.weight(1f),
                )
                PickerField(
                    label = stringResource(R.string.end_time),
                    value = Formatters.time(state.end),
                    icon = { Icon(if (state.isOvernight) Icons.Filled.NightsStay else Icons.Filled.Schedule, contentDescription = null) },
                    onClick = { showEndPicker = true },
                    modifier = Modifier.weight(1f),
                    supporting = if (state.isOvernight) stringResource(R.string.ends_next_day) else null,
                )
            }
            OverlapWarning(state.overlaps, state.date)

            Spacer(Modifier.height(16.dp))
            FieldLabel(stringResource(R.string.unpaid_break))
            // One connected button group (like Week / Month / Year): the chosen break becomes a pill.
            // A break typed below that isn't a preset leaves none selected.
            ChoiceButtonGroup(
                options = BreakPresets,
                selected = state.breakValue?.takeIf { it in BreakPresets },
                onSelect = { minutes -> viewModel.setBreak(minutes.toString()) },
                label = { minutes ->
                    if (minutes == 0) stringResource(R.string.no_break) else stringResource(R.string.minutes_short, minutes)
                },
                weight = { minutes -> if (minutes == 0) 1.6f else 1f },
                contentPadding = PaddingValues(horizontal = 6.dp),
                modifier = Modifier.padding(top = 4.dp),
            )
            OutlinedTextField(
                value = state.breakMinutes,
                onValueChange = viewModel::setBreak,
                label = { Text(stringResource(R.string.break_minutes)) },
                suffix = { Text(stringResource(R.string.minutes_suffix)) },
                singleLine = true,
                isError = state.breakValue == null || state.breakTooLong,
                supportingText = if (state.breakTooLong) {
                    { Text(stringResource(R.string.error_break_too_long)) }
                } else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.note,
                onValueChange = viewModel::setNote,
                label = { Text(stringResource(R.string.note_optional)) },
                isError = state.noteTooLong,
                supportingText = textLengthSupport(state.note.length),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(16.dp))
            PreviewCard(
                state,
                onUseCurrentRate = viewModel::useCurrentRate,
                onApplyToAll = { state.selectedJob?.let { applyRate.open(it, state.shiftId, state.date) } },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let {
                        viewModel.setDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
                    }
                    showDatePicker = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            DatePicker(state = pickerState)
        }
    }
    if (showStartPicker) {
        TimeDialog(
            title = stringResource(R.string.start_time),
            initial = state.start,
            onConfirm = { viewModel.setStart(it); showStartPicker = false },
            onDismiss = { showStartPicker = false },
        )
    }
    if (showEndPicker) {
        TimeDialog(
            title = stringResource(R.string.end_time),
            initial = state.end,
            onConfirm = { viewModel.setEnd(it); showEndPicker = false },
            onDismiss = { showEndPicker = false },
        )
    }
    applyRateDialog?.let { dialog ->
        ApplyRateDialogView(
            dialog = dialog,
            onScope = applyRate::setScope,
            onConfirm = {
                // This shift gets the rates on screen (kept by Save); the others are written now.
                viewModel.useCurrentRate()
                applyRate.confirm()
            },
            onDismiss = applyRate::dismiss,
        )
    }
    if (state.confirmDelete) {
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            icon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null) },
            title = { Text(stringResource(R.string.delete_shift_title)) },
            text = { Text(stringResource(R.string.delete_shift_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::delete) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
/** Above the form of a shift imported from the phone's calendar: changing its day, times or job here detaches it. */
@Composable
private fun CalendarLinkedHint() {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(CALENDAR_LINKED_HINT),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.EventRepeat, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(R.string.calendar_import_linked_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Under the times: which stored shifts share time with this one. It doesn't stop Save, two jobs at once can be right. */
@Composable
private fun OverlapWarning(overlaps: List<ShiftWithJob>, date: LocalDate) {
    if (overlaps.isEmpty()) return
    val locale = currentLocale()
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag(OVERLAP_WARNING).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.WarningAmber, contentDescription = null)
            Column {
                Text(
                    stringResource(if (overlaps.size == 1) R.string.shift_overlap_one else R.string.shift_overlap_many),
                    style = MaterialTheme.typography.titleSmall,
                )
                overlaps.forEach { (shift, job) ->
                    val times = "${Formatters.time(shift.start)}–${Formatters.time(shift.end)}"
                    // The day only when it isn't this shift's: one that runs past midnight, before or after it.
                    val day = if (shift.date != date) Formatters.shortDate(shift.date, locale) else null
                    Text(listOfNotNull(job.name, day, times).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.shift_overlap_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

const val OVERLAP_WARNING = "overlapWarning"

const val CALENDAR_LINKED_HINT = "calendarLinkedHint"

@Composable
private fun PreviewCard(state: EditShiftUiState, onUseCurrentRate: () -> Unit, onApplyToAll: () -> Unit) {
    val locale = currentLocale()
    val onColor = MaterialTheme.colorScheme.onSecondaryContainer
    val pay = state.pay
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = onColor),
    ) {
        Column(Modifier.padding(20.dp)) {
            // Live "drum" counters: change a time or the break and the numbers roll.
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    if (state.fixedPay) {
                        // A salaried job: no per-shift earnings, rate or "use current rate".
                        Text(stringResource(R.string.pay_type), style = MaterialTheme.typography.labelMedium, color = onColor.copy(alpha = 0.75f))
                        Text(stringResource(R.string.fixed_salary), style = MaterialTheme.typography.headlineMediumEmphasized, color = onColor)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.earnings), style = MaterialTheme.typography.labelMedium, color = onColor.copy(alpha = 0.75f))
                            EarningsModeTag(Modifier.padding(start = 6.dp), color = onColor)
                        }
                        RollingMoney(
                            grosze = state.earningsIn(LocalEarningsDisplay.current.mode),
                            currency = state.currency,
                            style = MaterialTheme.typography.headlineMediumEmphasized,
                            color = onColor,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(stringResource(R.string.paid_hours), style = MaterialTheme.typography.labelMedium, color = onColor.copy(alpha = 0.75f))
                    RollingText(
                        text = hoursLabel(pay.paidMinutes),
                        value = pay.paidMinutes,
                        style = MaterialTheme.typography.titleLarge,
                        color = onColor,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            val second = state.secondRate
            if (state.fixedPay) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.fixed_salary_shift_short), style = MaterialTheme.typography.bodyMedium)
                    InfoButton(
                        title = stringResource(R.string.fixed_salary_shift_short),
                        text = stringResource(R.string.fixed_salary_shift_hint),
                        tint = onColor,
                    )
                }
            } else if (second == null) {
                Text(
                    stringResource(R.string.rate_used, rateLabel(state.rateGrosze, state.currency)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                // Per-rate split, e.g. "33,00 zł/h · 6 год" and "23:00–06:00: 37,00 zł/h · 2 год".
                Text(
                    stringResource(
                        R.string.rate_line_base,
                        rateLabel(state.rateGrosze, state.currency),
                        Formatters.decimalHours(pay.baseRateMinutes, locale),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            R.string.rate_line_second,
                            Formatters.time(second.from),
                            Formatters.time(second.to),
                            rateLabel(second.rateGrosze, state.currency),
                            Formatters.decimalHours(pay.secondRateMinutes, locale),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // With a break and both rates: how the break is split, behind the ⓘ.
                    if ((state.breakValue ?: 0) > 0 && pay.secondRateMinutes > 0 && pay.baseRateMinutes > 0) {
                        InfoButton(title = stringResource(R.string.unpaid_break), text = stringResource(R.string.break_split_hint), tint = onColor)
                    }
                }
            }
            AnimatedVisibility(state.rateOutdated) {
                Column {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.rate_changed_hint, state.selectedJob?.let { jobRatesLabel(it) } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    // This shift only, or (after a preview and a confirmation) the job's other shifts too.
                    FlowRow {
                        TextButton(onClick = onUseCurrentRate) { Text(stringResource(R.string.use_current_rate)) }
                        TextButton(onClick = onApplyToAll, modifier = Modifier.testTag(APPLY_RATE_ALL_BUTTON)) {
                            Text(stringResource(R.string.apply_rate_all))
                        }
                    }
                }
            }
        }
    }
}
