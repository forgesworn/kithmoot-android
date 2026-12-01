package dev.forgesworn.kithmoot.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Android delivers default-network callbacks serially. A validated replacement or
 * recovery wakes existing listeners. A newly opened listener already uses the default. */
internal class BackgroundNetwork {
    private data class Route(val handle: Long? = null, val validated: Boolean = false, val blocked: Boolean = false) {
        val usable get() = validated && !blocked
    }
    @Volatile private var route = Route()
    private val generation = MutableStateFlow(0L)
    val online get() = route.usable

    private fun update(next: Route) {
        val previous = route
        route = next
        if (next.usable && (!previous.usable || next.handle != previous.handle)) generation.value++
    }

    fun capabilities(handle: Long, validated: Boolean) =
        update(Route(handle, validated, blocked = route.handle == handle && route.blocked))

    fun blocked(handle: Long, blocked: Boolean) {
        if (route.handle == handle) update(route.copy(blocked = blocked))
    }

    fun lost(handle: Long) {
        if (route.handle == handle) update(Route())
    }

    fun onRecovery(scope: CoroutineScope, recover: suspend () -> Unit) =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            generation.drop(1).collect { if (online) recover() }
        }
}
