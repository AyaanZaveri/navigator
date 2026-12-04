use objc2::msg_send;
use objc2::runtime::{AnyClass, AnyObject, Bool};
use objc2_app_kit::NSAutoresizingMaskOptions;
use objc2_foundation::{NSArray, NSString};
use tao::window::Window;
use wry::{WebView, WebViewBuilder, WebViewExtMacOS};

pub fn build_window_webview(builder: WebViewBuilder<'_>, window: &Window) -> wry::Result<WebView> {
    // Keep Tao's content view and the native video view beneath WebKit. Wry's
    // child mode defaults to a fixed size, so opt into AppKit's resize pass.
    let webview = builder.build_as_child(window)?;
    let view = webview.webview();
    // SAFETY: The live window owns this content view and Wry just attached
    // the web view to it on the AppKit thread.
    let content = unsafe { view.superview() }.expect("Wry attached the child web view");
    view.setFrame(content.bounds());
    view.setAutoresizingMask(
        NSAutoresizingMaskOptions::ViewWidthSizable | NSAutoresizingMaskOptions::ViewHeightSizable,
    );
    enable_safari_features(&view);
    Ok(webview)
}

/// WebKit features that Safari turns on for itself but leaves off for other
/// WKWebView apps ("embedder" features).
///
/// Aggressive tile retention keeps painted tiles of content that scrolls out
/// of view. Without it, the Home hero and Continue Watching rail drop their
/// tiles offscreen and appear blank for a moment when they scroll back in,
/// which Safari never shows on the same page.
const SAFARI_FEATURES: &[&str] = &["AggressiveTileRetentionEnabled"];

fn enable_safari_features(view: &AnyObject) {
    // SAFETY: private but long-standing WKPreferences SPI, the one Safari's
    // Feature Flags menu uses. Each selector is checked before it is sent,
    // and an unknown feature key is skipped, so a WebKit change only loses
    // the optimization.
    unsafe {
        let Some(class) = AnyClass::get(c"WKPreferences") else { return };
        let listed: Bool = msg_send![class, respondsToSelector: objc2::sel!(_features)];
        let config: *mut AnyObject = msg_send![view, configuration];
        if !listed.as_bool() || config.is_null() { return; }
        let prefs: *mut AnyObject = msg_send![config, preferences];
        if prefs.is_null() { return; }
        let settable: Bool = msg_send![prefs, respondsToSelector: objc2::sel!(_setEnabled:forFeature:)];
        if !settable.as_bool() { return; }
        let features: *mut NSArray<AnyObject> = msg_send![class, _features];
        if features.is_null() { return; }
        for feature in (*features).iter() {
            let key: *mut NSString = msg_send![&*feature, key];
            if key.is_null() || !SAFARI_FEATURES.contains(&(*key).to_string().as_str()) { continue; }
            let _: () = msg_send![prefs, _setEnabled: Bool::YES, forFeature: &*feature];
        }
    }
}
