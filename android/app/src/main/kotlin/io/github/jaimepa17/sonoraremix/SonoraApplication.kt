package io.github.jaimepa17.sonoraremix

import android.app.Application
import io.github.jaimepa17.sonoraremix.core.SonoraCoreHolder

/** Application entry point initializing the native Rust Sonora core and session restore once per process. */
class SonoraApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SonoraCoreHolder.initialize(this)
    }
}
