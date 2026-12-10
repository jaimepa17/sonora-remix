package io.github.jaimepa17.sonoraremix.core

import android.content.Context

/**
 * Loads the Rust `sonora_android_core` shared library and performs one-time JNI initialization
 * (Android logger, `ndk-context` for AAudio/cpal, and `rustls-platform-verifier`).
 */
object NativeBridge {
    init {
        System.loadLibrary("sonora_android_core")
    }

    @JvmStatic
    external fun nativeInit(context: Context)
}
