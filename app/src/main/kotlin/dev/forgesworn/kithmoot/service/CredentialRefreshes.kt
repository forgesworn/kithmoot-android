package dev.forgesworn.kithmoot.service

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

private const val REACHABILITY_CHECK_MS = 60_000L

/** The account and saved rooms come from a StateFlow, which supplies the initial check. */
internal fun <T> credentialRefreshes(accountAndRooms: Flow<T>): Flow<Unit> = merge(
    accountAndRooms.distinctUntilChanged().map { },
    flow { while (true) { delay(REACHABILITY_CHECK_MS); emit(Unit) } },
)
