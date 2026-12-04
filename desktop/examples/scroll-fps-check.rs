//! Runs the scroll benchmark fixture in Navigator's native webview setup.
//!
//! Flags reproduce each part of the app's window composition separately:
//! `--transparent` (a see-through web view), `--video-layer` (the full-window
//! native video surface beneath it) and, on macOS, `--fps120` (WebKit's
//! rendering updates at the display's full refresh rate).
#[cfg(target_os = "macos")]
#[path = "../src/platform/macos/webview.rs"]
mod macos_webview;

#[cfg(any(target_os = "macos", target_os = "windows"))]
fn main() {
    use tao::dpi::{LogicalPosition, LogicalSize};
    use tao::event::Event;
    use tao::event_loop::{ControlFlow, EventLoopBuilder};
    use tao::window::WindowBuilder;
    use wry::WebViewBuilder;

    let args: Vec<String> = std::env::args().skip(1).collect();
    let url = args.iter().find(|a| !a.starts_with("--")).expect("provide the fixture URL").clone();
    let flag = |name: &str| args.iter().any(|a| a == name);
    let (transparent, video_layer) = (flag("--transparent"), flag("--video-layer"));

    let event_loop = EventLoopBuilder::<String>::with_user_event().build();
    let proxy = event_loop.create_proxy();
    let builder = WindowBuilder::new()
        .with_title("Navigator scroll benchmark")
        .with_position(LogicalPosition::new(60.0, 60.0))
        .with_inner_size(LogicalSize::new(1100.0, 780.0));
    #[cfg(target_os = "macos")]
    let builder = {
        use tao::platform::macos::WindowBuilderExtMacOS;
        builder.with_titlebar_transparent(true).with_title_hidden(true).with_fullsize_content_view(true)
    };
    #[cfg(target_os = "windows")]
    let builder = builder.with_decorations(false);
    let window = builder.build(&event_loop).expect("create the benchmark window");

    #[cfg(target_os = "macos")]
    let _video = video_layer.then(|| mac::video_layer(&window));
    #[cfg(target_os = "windows")]
    let _video = video_layer.then(|| win::video_window(&window));

    let builder = WebViewBuilder::new()
        .with_url(&url)
        .with_transparent(transparent)
        .with_ipc_handler(move |request| {
            let _ = proxy.send_event(request.into_body());
        });
    // The app attaches WKWebView as a child of Tao's content view. `--direct`
    // lets Wry own the content view instead, as most Wry apps do.
    #[cfg(target_os = "macos")]
    let webview = if flag("--direct") { builder.build(&window).expect("start WKWebView") }
        else { macos_webview::build_window_webview(builder, &window).expect("start WKWebView") };
    #[cfg(target_os = "windows")]
    let webview = builder.build(&window).expect("start WebView2");

    // A spawned, unbundled binary starts in the background. The packaged app
    // is launched by Finder and becomes active, as Safari does with `open`.
    if flag("--activate") {
        window.set_focus();
        #[cfg(target_os = "macos")]
        mac::activate();
    }
    // Make the web view the window's first responder, as a click would.
    if flag("--focus") { let _ = webview.focus(); }
    #[cfg(target_os = "macos")]
    let info = mac::configure(&webview, flag("--fps120"));
    #[cfg(target_os = "windows")]
    let info = serde_json::json!({});
    let info = serde_json::json!({
        "transparent": transparent,
        "videoLayer": video_layer,
        "platform": info,
    });
    println!("NATIVE {info}");

    event_loop.run(move |event, _, flow| {
        let _keep_alive = (&window, &webview, &_video);
        *flow = ControlFlow::Wait;
        if let Event::UserEvent(report) = event {
            println!("{report}");
            *flow = ControlFlow::Exit;
        }
    });
}

#[cfg(target_os = "macos")]
#[allow(deprecated)] // The app's video layer is a CAOpenGLLayer too.
mod mac {
    use objc2::MainThreadOnly;
    use objc2::rc::Retained;
    use objc2::runtime::{AnyClass, AnyObject, Bool};
    use objc2::{MainThreadMarker, msg_send};
    use objc2_app_kit::{NSAutoresizingMaskOptions, NSScreen, NSView, NSWindowOrderingMode};
    use objc2_foundation::{NSArray, NSString};
    use objc2_quartz_core::{CAAutoresizingMask, CAOpenGLLayer, kCAContentsFormatRGBA16Float};
    use tao::platform::macos::WindowExtMacOS;
    use tao::window::Window;
    use wry::{WebView, WebViewExtMacOS};

    /// The app's full-window RGBA16F OpenGL layer, idle as it is without video.
    pub fn video_layer(window: &Window) -> Retained<NSView> {
        let mtm = MainThreadMarker::new().expect("main thread");
        // SAFETY: Tao owns this content view for the window's lifetime.
        let content = unsafe { &*window.ns_view().cast::<NSView>() };
        let view = NSView::initWithFrame(NSView::alloc(mtm), content.bounds());
        view.setAutoresizingMask(NSAutoresizingMaskOptions::ViewWidthSizable | NSAutoresizingMaskOptions::ViewHeightSizable);
        let layer = CAOpenGLLayer::layer();
        layer.setAsynchronous(false);
        layer.setNeedsDisplayOnBoundsChange(true);
        layer.setAutoresizingMask(CAAutoresizingMask::LayerWidthSizable | CAAutoresizingMask::LayerHeightSizable);
        layer.setContentsScale(window.scale_factor());
        // SAFETY: a valid constant string.
        layer.setContentsFormat(unsafe { kCAContentsFormatRGBA16Float });
        view.setLayer(Some(&layer));
        view.setWantsLayer(true);
        content.addSubview_positioned_relativeTo(&view, NSWindowOrderingMode::Below, None);
        layer.setNeedsDisplay();
        view
    }

    pub fn activate() {
        let mtm = MainThreadMarker::new().expect("main thread");
        let app = objc2_app_kit::NSApplication::sharedApplication(mtm);
        app.setActivationPolicy(objc2_app_kit::NSApplicationActivationPolicy::Regular);
        #[allow(deprecated)]
        app.activateIgnoringOtherApps(true);
    }

    fn string(value: *mut AnyObject) -> String {
        if value.is_null() { return String::new(); }
        // SAFETY: WebKit returns NSString keys.
        unsafe { (*value.cast::<NSString>()).to_string() }
    }

    /// Reports WebKit's frame-rate and scrolling switches, and optionally lets
    /// rendering updates follow a 120 Hz display instead of staying near 60.
    pub fn configure(webview: &WebView, fps120: bool) -> serde_json::Value {
        let mtm = MainThreadMarker::new().expect("main thread");
        let screen_fps = NSScreen::mainScreen(mtm).map(|s| s.maximumFramesPerSecond()).unwrap_or(0);
        let wk = webview.webview();
        let wk: &AnyObject = &wk;
        let mut features = serde_json::Map::new();
        let mut fps120_applied = None;
        // SAFETY: private but long-standing WKPreferences SPI, the same one
        // Safari's Feature Flags use. Every selector is checked first.
        unsafe {
            let config: *mut AnyObject = msg_send![wk, configuration];
            let prefs: *mut AnyObject = msg_send![config, preferences];
            let class = AnyClass::get(c"WKPreferences").expect("WebKit is loaded");
            let responds: Bool = msg_send![class, respondsToSelector: objc2::sel!(_features)];
            if responds.as_bool() {
                let list: *mut NSArray<AnyObject> = msg_send![class, _features];
                for feature in (*list).iter() {
                    let key = string(msg_send![&*feature, key]);
                    let relevant = ["FPS", "Scroll", "Compositing", "DisplayLink", "Momentum", "Frame"]
                        .iter().any(|needle| key.contains(needle));
                    if !relevant { continue; }
                    if fps120 && key == "PreferPageRenderingUpdatesNear60FPSEnabled" {
                        let _: () = msg_send![prefs, _setEnabled: Bool::NO, forFeature: &*feature];
                    }
                    let enabled: Bool = msg_send![prefs, _isEnabledForFeature: &*feature];
                    if key == "PreferPageRenderingUpdatesNear60FPSEnabled" { fps120_applied = Some(!enabled.as_bool()); }
                    features.insert(key, enabled.as_bool().into());
                }
            }
        }
        serde_json::json!({
            "screenMaximumFramesPerSecond": screen_fps,
            "fullRefreshRendering": fps120_applied,
            "features": features,
        })
    }
}

#[cfg(target_os = "windows")]
mod win {
    use tao::platform::windows::WindowExtWindows;
    use tao::window::Window;
    use windows_sys::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
    use windows_sys::Win32::Graphics::Gdi::{BLACK_BRUSH, GetStockObject};
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        CreateWindowExW, DefWindowProcW, HWND_BOTTOM, RegisterClassW, SWP_NOACTIVATE, SetWindowPos, WNDCLASSW, WS_CHILD,
        WS_VISIBLE,
    };

    unsafe extern "system" fn video_proc(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
        unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
    }

    /// The app's black child window that mpv presents into, below WebView2.
    pub fn video_window(window: &Window) -> usize {
        let class: Vec<u16> = "NavigatorFpsVideo\0".encode_utf16().collect();
        let size = window.inner_size();
        // SAFETY: plain Win32 window creation on the UI thread with a live parent.
        unsafe {
            let instance = GetModuleHandleW(std::ptr::null());
            let wc = WNDCLASSW {
                lpfnWndProc: Some(video_proc),
                hInstance: instance,
                lpszClassName: class.as_ptr(),
                hbrBackground: GetStockObject(BLACK_BRUSH),
                ..std::mem::zeroed()
            };
            RegisterClassW(&wc);
            let hwnd = CreateWindowExW(0, class.as_ptr(), std::ptr::null(), WS_CHILD | WS_VISIBLE, 0, 0,
                size.width as i32, size.height as i32, window.hwnd() as HWND, std::ptr::null_mut(), instance, std::ptr::null());
            SetWindowPos(hwnd, HWND_BOTTOM, 0, 0, size.width as i32, size.height as i32, SWP_NOACTIVATE);
            hwnd as usize
        }
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows")))]
fn main() {}
