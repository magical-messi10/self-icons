package app.quietrelay.android

import android.app.Application

class QuietRelayApp : Application() {
    val relay by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { RelayManager(this) }
}
