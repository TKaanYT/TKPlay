//! Interface language. English is the base, Turkish is the second language.
use std::sync::atomic::{AtomicBool, Ordering};

static TURKISH: AtomicBool = AtomicBool::new(false);

/// `setting` is "en", "tr" or "auto" (follow Windows).
pub fn set_language(setting: &str) {
    let turkish = match setting {
        "tr" => true,
        "en" => false,
        _ => system_is_turkish(),
    };
    TURKISH.store(turkish, Ordering::Relaxed);
}

pub fn is_turkish() -> bool {
    TURKISH.load(Ordering::Relaxed)
}

/// Picks one of two fixed texts.
pub fn pick(en: &'static str, tr: &'static str) -> &'static str {
    if is_turkish() { tr } else { en }
}

/// Sort order of Turkish next to English (0 = first), for subtitles and lyrics.
pub fn turkish_rank() -> i32 {
    if is_turkish() { 0 } else { 1 }
}

/// Like `format!`, with an English and a Turkish text: `tx!("Error: {e}", "Hata: {e}")`.
macro_rules! tx {
    ($en:literal, $tr:literal $(, $arg:expr)* $(,)?) => {
        if $crate::i18n::is_turkish() { format!($tr $(, $arg)*) } else { format!($en $(, $arg)*) }
    };
}

#[cfg(windows)]
fn system_is_turkish() -> bool {
    #[link(name = "kernel32")]
    extern "system" {
        fn GetUserDefaultUILanguage() -> u16;
    }
    const PRIMARY_LANGUAGE: u16 = 0x3ff;
    const LANG_TURKISH: u16 = 0x1f;
    unsafe { GetUserDefaultUILanguage() & PRIMARY_LANGUAGE == LANG_TURKISH }
}

#[cfg(not(windows))]
fn system_is_turkish() -> bool {
    std::env::var("LANG").is_ok_and(|l| l.starts_with("tr"))
}
