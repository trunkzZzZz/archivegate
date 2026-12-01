package de.archivegate.browser

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Blockierte Weiterleitung oder blockiertes Pop-up – die UI bietet "Trotzdem öffnen" an. */
data class BlockedNavigation(val url: String, val host: String, val kind: Kind) {
    enum class Kind { REDIRECT, POPUP }
}

@Singleton
class NavigationBlocks @Inject constructor() {
    private val _events = MutableSharedFlow<BlockedNavigation>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<BlockedNavigation> = _events.asSharedFlow()

    fun report(event: BlockedNavigation) {
        _events.tryEmit(event)
    }
}
