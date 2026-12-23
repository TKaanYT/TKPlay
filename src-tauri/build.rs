use std::path::PathBuf;

fn main() {
    let mut windows_attrs = tauri_build::WindowsAttributes::new();

    // GNU windres on Windows cannot open paths containing non-ASCII characters (e.g. Turkish ü/İ).
    // Copy icon.ico into OUT_DIR (which lives in the ASCII target-dir) so windres always succeeds.
    if let Ok(out_dir) = std::env::var("OUT_DIR") {
        let src_ico = PathBuf::from("icons").join("icon.ico");
        if src_ico.is_file() {
            let dst_ico = PathBuf::from(out_dir).join("tkplay-icon.ico");
            if std::fs::copy(&src_ico, &dst_ico).is_ok() {
                windows_attrs = windows_attrs.window_icon_path(dst_ico);
            }
        }
    }

    let attrs = tauri_build::Attributes::new().windows_attributes(windows_attrs);
    tauri_build::try_build(attrs).expect("failed to run tauri-build");
}
