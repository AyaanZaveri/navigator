use objc2::{msg_send, rc::Retained};
use objc2::runtime::{AnyClass, AnyObject, Bool};
use objc2_app_kit::NSAutoresizingMaskOptions;
use objc2_foundation::{NSArray, NSNumber, NSString, ns_string};
use objc2_quartz_core::{CABasicAnimation, CAFrameRateRange, CALayer, CAMediaTiming};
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
    // Keep painted tiles when rails and the Home hero scroll out of view.
    set_feature(&view, "AggressiveTileRetentionEnabled", true);
    Ok(webview)
}

/// Set a WKPreferences feature, returning its previous value when available.
fn set_feature(view: &AnyObject, name: &str, enabled: bool) -> Option<bool> {
    // SAFETY: private but long-standing WKPreferences SPI, the one Safari's
    // Feature Flags menu uses. Each selector is checked before it is sent,
    // and an unknown feature key is skipped, so a WebKit change only loses
    // the optimization.
    unsafe {
        let class = AnyClass::get(c"WKPreferences")?;
        let listed: Bool = msg_send![class, respondsToSelector: objc2::sel!(_features)];
        let config: *mut AnyObject = msg_send![view, configuration];
        if !listed.as_bool() || config.is_null() {
            return None;
        }
        let prefs: *mut AnyObject = msg_send![config, preferences];
        if prefs.is_null() {
            return None;
        }
        let settable: Bool =
            msg_send![prefs, respondsToSelector: objc2::sel!(_setEnabled:forFeature:)];
        if !settable.as_bool() {
            return None;
        }
        let features: *mut NSArray<AnyObject> = msg_send![class, _features];
        if features.is_null() {
            return None;
        }
        for feature in (*features).iter() {
            let key: *mut NSString = msg_send![&*feature, key];
            if key.is_null() || (*key).to_string() != name {
                continue;
            }
            let readable: Bool =
                msg_send![prefs, respondsToSelector: objc2::sel!(_isEnabledForFeature:)];
            if !readable.as_bool() {
                // Tile retention is permanent. A temporary change must be reversible.
                if name == "AggressiveTileRetentionEnabled" {
                    let _: () = msg_send![prefs, _setEnabled: Bool::YES, forFeature: &*feature];
                }
                return None;
            }
            let previous: Bool = msg_send![prefs, _isEnabledForFeature: &*feature];
            if previous.as_bool() != enabled {
                let _: () =
                    msg_send![prefs, _setEnabled: Bool::new(enabled), forFeature: &*feature];
            }
            return Some(previous.as_bool());
        }
    }
    None
}

/// Let WebKit follow a ProMotion display while fullscreen video is active.
/// Restore the WebView's original preference on exit, including a user override.
#[derive(Default)]
pub struct PlaybackRefresh {
    active: bool,
    previous: Option<bool>,
    interactive: bool,
    timing_layer: Option<Retained<CALayer>>,
}

impl PlaybackRefresh {
    pub fn update(&mut self, webview: &WebView, active: bool, interactive: bool) {
        if self.interactive != interactive {
            self.interactive = interactive;
            if let Some(layer) = self.timing_layer.take() {
                layer.removeFromSuperlayer();
            }
            if interactive {
                self.timing_layer = controls_timing_layer(webview);
            }
        }
        if self.active == active {
            return;
        }
        self.active = active;
        let view = webview.webview();
        const CAP: &str = "PreferPageRenderingUpdatesNear60FPSEnabled";
        if active {
            self.previous = set_feature(&view, CAP, false);
        } else if let Some(previous) = self.previous.take() {
            set_feature(&view, CAP, previous);
        }
    }
}

// Fullscreen AVPlayer can pace the framebuffer at video cadence even when
// WebKit is delivering 120 callbacks/s. Give Core Animation a timing hint
// while the controls are visible. Keep it off the video and WebKit layers.
fn controls_timing_layer(webview: &WebView) -> Option<Retained<CALayer>> {
    let view = webview.webview();
    let hz = view.window()?.screen()?.maximumFramesPerSecond() as f32;
    if hz <= 60.0 {
        return None;
    }
    // SAFETY: Wry's child and its parent belong to the live AppKit window.
    let parent = unsafe { view.superview() }?.layer()?;
    let layer = CALayer::layer();
    let timing = CABasicAnimation::animationWithKeyPath(Some(ns_string!("opacity")));
    let constant = NSNumber::numberWithFloat(1.0);
    // SAFETY: opacity accepts NSNumber. Identical endpoints on an empty
    // layer request pacing without changing any pixels or running a timer.
    unsafe {
        timing.setFromValue(Some(&constant));
        timing.setToValue(Some(&constant));
    }
    timing.setDuration(1.0);
    timing.setRepeatCount(f32::INFINITY);
    timing.setPreferredFrameRateRange(CAFrameRateRange {
        minimum: 60.0,
        maximum: hz,
        preferred: hz,
    });
    parent.addSublayer(&layer);
    layer.addAnimation_forKey(&timing, Some(ns_string!("controlsTiming")));
    Some(layer)
}
