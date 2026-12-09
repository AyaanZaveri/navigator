import SwiftUI

/// Sizes derived from the current window, not the device. Every screen reads
/// these from the window size SwiftUI hands it, so rotation and Stage Manager
/// resizing re-layout in the same pass as the system's own resize.
struct LayoutMetrics: Equatable {
    let size: CGSize

    var width: CGFloat { size.width }
    var height: CGFloat { size.height }

    #if os(tvOS)
    static let isTV = true
    #else
    static let isTV = false
    #endif

    /// 16 points on phones, 24 on medium windows, 32 on wide ones (mobile DESIGN.md).
    var gutter: CGFloat {
        if Self.isTV { return 80 }
        if width < 600 { return 16 }
        if width < 1000 { return 24 }
        return 32
    }

    /// Wide windows put the hero copy on the leading edge.
    var isWide: Bool { Self.isTV || width >= 768 }

    var isLandscape: Bool { width > height }

    /// About 68% of the height in landscape and half of it in portrait,
    /// at most 740 points, so the first rail stays in view.
    var heroHeight: CGFloat {
        if Self.isTV { return height * 0.72 }
        if width < 600 { return min(max(width * 1.2, 420), height * 0.7) }
        let target = isLandscape ? height * 0.68 : height * 0.5
        return min(max(target, 360), 740)
    }

    var railSpacing: CGFloat { Self.isTV ? 48 : 12 }

    var posterWidth: CGFloat {
        if Self.isTV { return 220 }
        if width < 600 { return 120 }
        if width < 1000 { return 148 }
        return 168
    }

    /// About two full cards and part of a third on tablets, at most 360 points.
    var continueWidth: CGFloat {
        if Self.isTV { return 480 }
        if width < 720 { return 280 }
        let available = width - gutter * 2 - railSpacing * 2
        return min(360, max(280, available / 2.4))
    }

    var logoSize: CGSize {
        if Self.isTV { return CGSize(width: 640, height: 200) }
        return isWide ? CGSize(width: 420, height: 136) : CGSize(width: min(width - gutter * 2, 320), height: 112)
    }
}
