// AppKit frames are in points, measured from the bottom left. Tao persists
// physical top-left positions but logical sizes. Keep fitting in points.
use crate::window_state::Placement;
use objc2::MainThreadMarker;
use objc2_app_kit::{NSScreen, NSWindow};
use objc2_foundation::NSRect;
use tao::{dpi::LogicalPosition, platform::macos::WindowExtMacOS, window::Window};

#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) struct Frame {
    pub origin: LogicalPosition<f64>,
    pub width: f64,
    pub height: f64,
}

impl Frame {
    fn from_screen(rect: NSRect, top: f64) -> Self {
        Self {
            origin: LogicalPosition::new(rect.origin.x, top - rect.origin.y - rect.size.height),
            width: rect.size.width,
            height: rect.size.height,
        }
    }

    fn contains(self, point: LogicalPosition<f64>) -> bool {
        (self.origin.x..self.origin.x + self.width).contains(&point.x)
            && (self.origin.y..self.origin.y + self.height).contains(&point.y)
    }

    fn fit(self, saved: Option<(&Placement, LogicalPosition<f64>)>) -> Self {
        let (width, height, position) = match saved {
            Some((p, _)) if p.maximized => return self,
            Some((p, origin)) => (p.width, p.height, Some(origin)),
            None => (1200.0, 750.0, None),
        };
        let width = width.max(720.0).min(self.width);
        let height = height.max(480.0).min(self.height);
        let dx = self.width - width;
        let dy = self.height - height;
        let origin = match position {
            Some(p) => LogicalPosition::new(
                p.x.clamp(self.origin.x, self.origin.x + dx),
                p.y.clamp(self.origin.y, self.origin.y + dy),
            ),
            None => LogicalPosition::new(
                self.origin.x + (dx / 2.0).round(),
                self.origin.y + (dy / 2.0).round(),
            ),
        };
        Self {
            origin,
            width,
            height,
        }
    }
}

pub(super) fn initial(saved: Option<Placement>) -> Option<Frame> {
    let mtm = MainThreadMarker::new()?;
    let screens = NSScreen::screens(mtm);
    let top = screens.firstObject()?.frame().size.height;
    if let Some(p) = saved
        .filter(|p| (480.0..=16384.0).contains(&p.width) && (360.0..=16384.0).contains(&p.height))
    {
        for screen in screens.iter() {
            let scale = screen.backingScaleFactor();
            let origin = LogicalPosition::new(f64::from(p.x) / scale, f64::from(p.y) / scale);
            if Frame::from_screen(screen.frame(), top).contains(origin) {
                return Some(
                    Frame::from_screen(screen.visibleFrame(), top).fit(Some((&p, origin))),
                );
            }
        }
    }
    Some(Frame::from_screen(NSScreen::mainScreen(mtm)?.visibleFrame(), top).fit(None))
}

pub(super) fn current(window: &Window) -> Option<Placement> {
    let position = window.outer_position().ok()?;
    let size = window.inner_size().to_logical::<f64>(window.scale_factor());
    // SAFETY: Tao owns this window, accessed only from the AppKit event loop.
    let native = unsafe { &*window.ns_window().cast::<NSWindow>() };
    let maximized = native
        .screen()
        .is_some_and(|screen| native.frame() == screen.visibleFrame());
    Some(Placement {
        x: position.x,
        y: position.y,
        width: size.width,
        height: size.height,
        maximized,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn center_first_launch_and_preserve_legacy_fill() {
        let area = Frame {
            origin: LogicalPosition::new(0., 33.),
            width: 1512.,
            height: 857.,
        };
        let first = area.fit(None);
        assert_eq!(
            first,
            Frame {
                origin: LogicalPosition::new(156., 87.),
                width: 1200.,
                height: 750.
            }
        );
        let mut saved = Placement {
            x: 0,
            y: 66,
            width: 1512.,
            height: 857.,
            maximized: false,
        };
        assert_eq!(area.fit(Some((&saved, area.origin))), area);
        saved.maximized = true;
        assert_eq!(first.fit(Some((&saved, area.origin))), first);
    }
    #[test]
    fn restore_only_adjusts_out_of_bounds_edges() {
        let area = Frame {
            origin: LogicalPosition::new(-1600., 20.),
            width: 1600.,
            height: 980.,
        };
        let saved = Placement {
            x: -1400,
            y: 45,
            width: 1080.,
            height: 650.,
            maximized: false,
        };
        let pos = LogicalPosition::new(-1400., 45.);
        assert_eq!(area.fit(Some((&saved, pos))).origin, pos);
        assert_eq!(
            area.fit(Some((&saved, LogicalPosition::new(-800., 0.))))
                .origin,
            LogicalPosition::new(-1080., 20.)
        );
    }
}
