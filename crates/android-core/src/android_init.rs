//! Android-only JNI bootstrap initializing logging, `ndk-context` (for AAudio/cpal), and
//! `rustls-platform-verifier`.

#[cfg(target_os = "android")]
mod imp {
    use std::sync::{Once, OnceLock};

    use jni::EnvUnowned;
    use jni::errors::ThrowRuntimeExAndDefault;
    use jni::objects::{Global, JClass, JObject};

    static INIT: Once = Once::new();
    static APP_CONTEXT: OnceLock<Global<JObject<'static>>> = OnceLock::new();

    /// Initializes Android logging, `ndk-context`, and `rustls-platform-verifier` once per process.
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_io_github_jaimepa17_sonoraremix_core_NativeBridge_nativeInit<
        'local,
    >(
        mut unowned_env: EnvUnowned<'local>,
        _class: JClass<'local>,
        context: JObject<'local>,
    ) {
        unowned_env
            .with_env(|env| -> jni::errors::Result<()> {
                let mut result = Ok(());
                INIT.call_once(|| {
                    android_logger::init_once(
                        android_logger::Config::default()
                            .with_max_level(log::LevelFilter::Info)
                            .with_tag("SonoraCore"),
                    );
                    result = (|| -> jni::errors::Result<()> {
                        let vm = env.get_java_vm()?;
                        let global_ctx = env.new_global_ref(&context)?;
                        let raw_ctx = global_ctx.as_raw();
                        let _ = APP_CONTEXT.set(global_ctx);
                        // SAFETY: `APP_CONTEXT` keeps the JNI global reference alive for process
                        // lifetime and `INIT` guarantees `initialize_android_context` runs once.
                        unsafe {
                            ndk_context::initialize_android_context(
                                vm.get_raw().cast(),
                                raw_ctx.cast(),
                            );
                        }
                        rustls_platform_verifier::android::init_with_env(env, context)?;
                        Ok(())
                    })();
                });
                result
            })
            .resolve::<ThrowRuntimeExAndDefault>();
    }
}
