package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay

private val ledgerClock: Clock = Clock.system(ZoneId.of("Asia/Taipei"))

/** Refresh on resume and midnight; clock changes are noticed within one minute while visible. */
@Composable
internal fun rememberLedgerToday(clock: Clock = ledgerClock): LocalDate {
    val owner = LocalLifecycleOwner.current
    return produceState(LocalDate.now(clock), owner, clock) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = clock.instant()
                value = now.atZone(clock.zone).toLocalDate()
                val midnight = value.plusDays(1).atStartOfDay(clock.zone).toInstant()
                delay(Duration.between(now, midnight).toMillis().coerceIn(1, 60_000))
            }
        }
    }.value
}
