//! System tray: TKPlay leaves the taskbar completely and keeps running (and playing music) from the
//! small icon at the bottom right. While hidden, WebView2 is asked to give memory back and the
//! interface stops drawing; everything returns to normal when the window opens.
//! The same happens when it is minimized or left under other windows. Browser tabs that are hidden and silent are put to sleep.

use crate::i18n::pick;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use tauri::{
    menu::{Menu, MenuItem, PredefinedMenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, Runtime, Window,
};

pub const MAIN_WINDOW: &str = "main";

/// In-memory copy of the settings, so window events don't read the database every time.
pub struct TrayPrefs {
    pub close_to_tray: AtomicBool,
    pub minimize_to_tray: AtomicBool,
    /// Is the window hidden in the tray right now (so the minimize event isn't handled twice).
    pub hidden: AtomicBool,
    /// The window can't be seen: in the tray, minimized or fully covered.
    background: AtomicBool,
}

impl TrayPrefs {
    pub fn new(close_to_tray: bool, minimize_to_tray: bool) -> Self {
        Self {
            close_to_tray: AtomicBool::new(close_to_tray),
            minimize_to_tray: AtomicBool::new(minimize_to_tray),
            hidden: AtomicBool::new(false),
            background: AtomicBool::new(false),
        }
    }

    pub fn update(&self, close_to_tray: bool, minimize_to_tray: bool) {
        self.close_to_tray.store(close_to_tray, Ordering::Relaxed);
        self.minimize_to_tray.store(minimize_to_tray, Ordering::Relaxed);
    }
}

const TRAY_ID: &str = "tkplay-tray";

fn menu<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<Menu<R>> {
    let show = MenuItem::with_id(app, "show", pick("Open TKPlay", "TKPlay'i Aç"), true, None::<&str>)?;
    let play = MenuItem::with_id(app, "toggle", pick("Play / Pause", "Oynat / Duraklat"), true, None::<&str>)?;
    let prev = MenuItem::with_id(app, "prev", pick("Previous Track", "Önceki Parça"), true, None::<&str>)?;
    let next = MenuItem::with_id(app, "next", pick("Next Track", "Sonraki Parça"), true, None::<&str>)?;
    let sep1 = PredefinedMenuItem::separator(app)?;
    let sep2 = PredefinedMenuItem::separator(app)?;
    let quit = MenuItem::with_id(app, "quit", pick("Quit", "Çıkış"), true, None::<&str>)?;
    Menu::with_items(app, &[&show, &sep1, &play, &prev, &next, &sep2, &quit])
}

/// The menu texts are fixed when it is made, so a new language needs a new menu.
pub fn translate_menu<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    match app.tray_by_id(TRAY_ID) {
        Some(tray) => tray.set_menu(Some(menu(app)?)),
        None => Ok(()),
    }
}

pub fn setup<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    let menu = menu(app)?;

    let mut builder = TrayIconBuilder::with_id(TRAY_ID)
        .tooltip("TKPlay")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "show" => show_from_tray(app),
            "toggle" | "prev" | "next" => {
                let _ = app.emit("tray-media", event.id().as_ref());
            }
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                let app = tray.app_handle();
                let hidden = app
                    .try_state::<TrayPrefs>()
                    .map(|p| p.hidden.load(Ordering::Relaxed))
                    .unwrap_or(false);
                if hidden {
                    show_from_tray(app);
                } else {
                    hide_to_tray(app);
                }
            }
        });

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }
    builder.build(app)?;

    let app = app.clone();
    std::thread::spawn(move || watch(&app));
    Ok(())
}

/// Switches to background mode when the window is left under others (a game, a browser…), and back when it is uncovered.
/// Checked often while covered, so it doesn't look empty when the window above goes away; bringing it to the front wakes it at once anyway.
fn watch<R: Runtime>(app: &AppHandle<R>) {
    let mut covered = 0;
    let mut rested = Instant::now();
    loop {
        std::thread::sleep(Duration::from_millis(if covered >= 2 { 400 } else { 5000 }));
        let hidden = app.state::<TrayPrefs>().hidden.load(Ordering::Relaxed);
        // In the tray and while minimized, window events manage the state.
        let now = if hidden { None } else { is_covered(app) };
        covered = if now == Some(true) { (covered + 1).min(2) } else { 0 };
        if now.is_some() {
            set_background_mode(app, covered >= 2);
        }
        if rested.elapsed() >= Duration::from_secs(20) {
            rested = Instant::now();
            rest_tabs(app);
        }
    }
}

/// Wakes up at once when the window is brought to the front. A focus event also arrives while the page is being hidden; the window is still covered then.
pub fn focused<R: Runtime>(app: &AppHandle<R>) {
    if is_covered(app) == Some(false) {
        set_background_mode(app, false);
    }
}

fn is_covered<R: Runtime>(app: &AppHandle<R>) -> Option<bool> {
    #[cfg(windows)]
    return win::covered(main_window(app)?.hwnd().ok()?.0 as isize);
    #[cfg(not(windows))]
    return main_window(app).map(|_| false);
}

/// Tabs that are hidden and silent are suspended: they use no processor or network and give memory back.
/// When the tab is shown again, WebView2 resumes it by itself where it left off.
fn rest_tabs<R: Runtime>(app: &AppHandle<R>) {
    #[cfg(windows)]
    {
        let background = app.state::<TrayPrefs>().background.load(Ordering::Relaxed);
        for (label, webview) in app.webviews() {
            if label != MAIN_WINDOW {
                let _ = webview.with_webview(move |pw| win::rest(&pw, label, background));
            }
        }
    }
    #[cfg(not(windows))]
    let _ = app;
}

/// While a browser tab is open the window has several views, and `get_webview_window` returns nothing.
fn main_window<R: Runtime>(app: &AppHandle<R>) -> Option<Window<R>> {
    app.get_window(MAIN_WINDOW)
}

/// Hides the window: it isn't in the taskbar or Alt+Tab, only the tray icon remains.
pub fn hide_to_tray<R: Runtime>(app: &AppHandle<R>) {
    let Some(win) = main_window(app) else { return };
    if let Some(p) = app.try_state::<TrayPrefs>() {
        p.hidden.store(true, Ordering::Relaxed);
    }
    let _ = win.hide();
    set_background_mode(app, true);
}

/// Brings the window back from the tray to the front.
pub fn show_from_tray<R: Runtime>(app: &AppHandle<R>) {
    let Some(win) = main_window(app) else { return };
    if let Some(p) = app.try_state::<TrayPrefs>() {
        p.hidden.store(false, Ordering::Relaxed);
    }
    set_background_mode(app, false);
    let _ = win.show();
    let _ = win.unminimize();
    let _ = win.set_focus();
}

/// While hidden: the interface and tabs stop drawing (animations and GPU surfaces are released) and all
/// web views are asked to give memory back. Sound/music keeps playing.
pub fn set_background_mode<R: Runtime>(app: &AppHandle<R>, background: bool) {
    if let Some(p) = app.try_state::<TrayPrefs>() {
        if p.background.swap(background, Ordering::Relaxed) == background {
            return;
        }
    }
    for (label, webview) in app.webviews() {
        let is_main = label == MAIN_WINDOW;
        let _ = webview.with_webview(move |pw| {
            #[cfg(windows)]
            win::apply(&pw, is_main, background);
            #[cfg(not(windows))]
            let _ = (pw, is_main, background);
        });
    }
    // The browser manager knows which tab to show.
    if !background {
        if let Some(state) = app.try_state::<crate::AppState>() {
            state.browser.show_current(app);
        }
    }
}

#[cfg(windows)]
mod win {
    use webview2_com::Microsoft::Web::WebView2::Win32::{
        ICoreWebView2_19, ICoreWebView2_3, ICoreWebView2_8, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW,
        COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL,
    };
    use webview2_com::TrySuspendCompletedHandler;
    use std::collections::HashMap;
    use std::sync::Mutex;
    use windows_core::{Interface, BOOL};

    #[repr(C)]
    #[derive(Clone, Copy, Default)]
    struct Point {
        x: i32,
        y: i32,
    }

    #[link(name = "user32")]
    extern "system" {
        fn WindowFromPoint(at: Point) -> isize;
        fn GetAncestor(hwnd: isize, flags: u32) -> isize;
        fn GetClientRect(hwnd: isize, rect: *mut [i32; 4]) -> i32;
        fn ClientToScreen(hwnd: isize, at: *mut Point) -> i32;
        fn IsIconic(hwnd: isize) -> i32;
        fn GetLayeredWindowAttributes(hwnd: isize, key: *mut u32, alpha: *mut u8, flags: *mut u32) -> i32;
    }

    /// Is no part of the window visible? `None` if it is minimized.
    pub fn covered(hwnd: isize) -> Option<bool> {
        const GA_ROOT: u32 = 2;
        const LWA_ALPHA: u32 = 2;
        const STEPS: i32 = 8;
        unsafe {
            if IsIconic(hwnd) != 0 {
                return None;
            }
            let (mut rect, mut origin) = ([0; 4], Point::default());
            GetClientRect(hwnd, &mut rect);
            ClientToScreen(hwnd, &mut origin);
            let (w, h) = (rect[2] - 5, rect[3] - 5);
            for i in 0..=STEPS {
                for j in 0..=STEPS {
                    let at = Point {
                        x: origin.x + 2 + w * i / STEPS,
                        y: origin.y + 2 + h * j / STEPS,
                    };
                    let top = GetAncestor(WindowFromPoint(at), GA_ROOT);
                    if top == hwnd {
                        return Some(false);
                    }
                    // What is under a translucent window can be seen.
                    let (mut key, mut alpha, mut flags) = (0, 255, 0);
                    if GetLayeredWindowAttributes(top, &mut key, &mut alpha, &mut flags) != 0
                        && flags & LWA_ALPHA != 0
                        && alpha < 255
                    {
                        return Some(false);
                    }
                }
            }
            Some(true)
        }
    }

    /// How many checks in a row the tab was hidden and silent.
    static QUIET: Mutex<Option<HashMap<String, u8>>> = Mutex::new(None);

    pub fn apply(pw: &tauri::webview::PlatformWebview, is_main: bool, background: bool) {
        let controller = pw.controller();
        unsafe {
            if is_main || background {
                let _ = controller.SetIsVisible(!background);
            }
            if let Ok(core) = controller.CoreWebView2() {
                if let Ok(core19) = core.cast::<ICoreWebView2_19>() {
                    let level = if background {
                        COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW
                    } else {
                        COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL
                    };
                    let _ = core19.SetMemoryUsageTargetLevel(level);
                }
            }
        }
    }

    pub fn rest(pw: &tauri::webview::PlatformWebview, label: String, background: bool) {
        let _ = unsafe { try_rest(pw, label, background) };
    }

    unsafe fn try_rest(
        pw: &tauri::webview::PlatformWebview,
        label: String,
        background: bool,
    ) -> windows_core::Result<()> {
        let controller = pw.controller();
        let core = controller.CoreWebView2()?;
        if background {
            controller.SetIsVisible(false)?;
        }
        let (mut visible, mut playing, mut asleep) = (BOOL(0), BOOL(0), BOOL(0));
        controller.IsVisible(&mut visible)?;
        core.cast::<ICoreWebView2_8>()?.IsDocumentPlayingAudio(&mut playing)?;
        let core3 = core.cast::<ICoreWebView2_3>()?;
        core3.IsSuspended(&mut asleep)?;
        let mut quiet = QUIET.lock().unwrap_or_else(|e| e.into_inner());
        let times = quiet.get_or_insert_default().entry(label).or_default();
        *times = if visible.as_bool() || playing.as_bool() { 0 } else { times.saturating_add(1) };
        // A tab put to sleep in the silence between two songs would never play again, so three checks are needed.
        if *times >= 3 && !asleep.as_bool() {
            core3.TrySuspend(&TrySuspendCompletedHandler::create(Box::new(|_, _| Ok(()))))?;
        }
        Ok(())
    }
}
