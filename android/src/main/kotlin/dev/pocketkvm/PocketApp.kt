package dev.pocketkvm

import android.app.Application
import android.os.SystemClock
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.session.AppLock
import dev.pocketkvm.session.SessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

class PocketApp : Application() {
    val devices by lazy { DeviceStore(this) }
    val settings by lazy { SettingsStore(this) }
    val macros by lazy { MacroStore(this) }
    val lock by lazy { AppLock({ settings.flow.value.lock }, { settings.flow.value.lockAfter * 1000L }, SystemClock::elapsedRealtime) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _session = MutableStateFlow<ActiveSession?>(null)
    val session: StateFlow<ActiveSession?> = _session
    private val visible = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        scope.launch {
            // The service must already run when the app leaves the screen: Android won't start one from behind
            _session.flatMapLatest { it?.busyInBackground ?: flowOf(false) }.distinctUntilChanged().collect { busy ->
                if (busy) SessionService.start(this@PocketApp) else SessionService.stop(this@PocketApp)
            }
        }
        scope.launch {
            combine(_session, visible, _session.flatMapLatest { it?.busyInBackground ?: flowOf(false) }) { s, v, busy -> Triple(s, v, busy) }
                .distinctUntilChanged().collect { (s, v, busy) -> s?.setVisible(v, busy) }
        }
    }

    fun openSession(deviceId: String) {
        val d = devices[deviceId] ?: return
        val old = _session.value
        if (old != null && old.device.copy(token = null) == d.copy(token = null)) return
        old?.close()
        _session.value = ActiveSession(this, d, devices, settings, macros, after = old?.videoJob)
    }

    /** Opens the same device again after its certificate or login changed. */
    fun reopenSession() {
        val old = _session.value ?: return
        old.close()
        _session.value = devices[old.device.id]?.let { ActiveSession(this, it, devices, settings, macros, after = old?.videoJob) }
    }

    fun closeSession() {
        _session.value?.close()
        _session.value = null
    }

    fun setVisible(v: Boolean) { visible.value = v }
}
