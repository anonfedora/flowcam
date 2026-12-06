// Generates the Kotlin bindings (called from android/app/build.gradle.kts):
//   cargo run --bin uniffi-bindgen -- generate --library <libflowcam_android.so> --language kotlin --out-dir <dir>
fn main() {
    uniffi::uniffi_bindgen_main()
}
