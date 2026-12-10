//! CLI binary generating Kotlin bindings from the compiled `sonora_android_core` library.

fn main() {
    uniffi::uniffi_bindgen_main();
}
