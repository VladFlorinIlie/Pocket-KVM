package dev.pocketkvm.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Decides when the app has to be unlocked: always after a fresh start, and again once it has been out
 * of sight for longer than the user allows. Knows nothing about fingerprints, so it can be tested.
 */
class AppLock(private val enabled: () -> Boolean, private val graceMs: () -> Long, private val now: () -> Long) {
    private val _locked = MutableStateFlow(enabled())
    val locked: StateFlow<Boolean> = _locked
    private var hiddenAt: Long? = null

    fun hidden() {
        if (hiddenAt == null) hiddenAt = now()
        if (enabled() && graceMs() == 0L) _locked.value = true
    }

    fun shown() {
        val since = hiddenAt ?: return
        hiddenAt = null
        if (enabled() && now() - since >= graceMs()) _locked.value = true
    }

    fun unlocked() { _locked.value = false }
}
