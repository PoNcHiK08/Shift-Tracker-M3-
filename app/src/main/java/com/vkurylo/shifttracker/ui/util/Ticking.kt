package com.vkurylo.shifttracker.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * [make] at [clock]'s current moment, then again each time the result changes by itself: at the moment [nextChangeAt]
 * names (e.g. when a shift ends), not on a timer. Stops making new values when [nextChangeAt] is null, or when the
 * clock didn't move while waiting (a fixed clock in tests). A screen stopped in the background (the flow stops)
 * starts again from the current moment.
 */
internal fun <T> tickingAt(clock: Clock, nextChangeAt: (T) -> Instant?, make: (Instant) -> T): Flow<T> = flow {
    var now = clock.instant()
    while (true) {
        val value = make(now)
        emit(value)
        val next = nextChangeAt(value) ?: awaitCancellation()
        // A moment after it, so the value made then is past the change.
        delay(Duration.between(now, next).toMillis().coerceAtLeast(0) + 1)
        val later = clock.instant()
        if (!later.isAfter(now)) awaitCancellation()
        now = later
    }
}

/**
 * Today, kept right: looked up again whenever the screen comes back (the app can stay in memory overnight) and at
 * midnight while it is on screen.
 */
@Composable
internal fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = ZonedDateTime.now()
                today = now.toLocalDate()
                delay(Duration.between(now, today.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(0) + 1)
            }
        }
    }
    return today
}
