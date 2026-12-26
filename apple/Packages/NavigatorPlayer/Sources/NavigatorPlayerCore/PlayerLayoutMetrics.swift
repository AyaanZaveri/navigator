import Foundation

/// Safe-area insets in points, independent of UIKit so the rules test on the Mac.
public struct PlayerInsets: Equatable, Sendable {
    public var top: Double
    public var leading: Double
    public var bottom: Double
    public var trailing: Double

    public init(top: Double = 0, leading: Double = 0, bottom: Double = 0, trailing: Double = 0) {
        self.top = top
        self.leading = leading
        self.bottom = bottom
        self.trailing = trailing
    }
}

/// Which side of a landscape phone holds the Dynamic Island or notch.
public enum SensorHousingSide: Sendable {
    case leading, trailing
}

/// Every size inside a player drawer, so all its panels grow together.
public struct PlayerDrawerSizes: Equatable, Sendable {
    /// True on a full-size tablet window.
    public var roomy: Bool
    public var widthLimit: Double
    public var titleFont: Double
    public var sectionFont: Double
    public var rowFont: Double
    public var detailFont: Double
    public var emptyFont: Double
    public var titleHeight: Double
    public var rowHeight: Double
    public var rowPaddingVertical: Double
    /// Before a row's flag or icon, and after its checkmark. Headers align to it.
    public var rowPadding: Double
    /// A picture sits closer to the row's edge than an icon does.
    public var rowPicturePadding: Double
    public var rowSpacing: Double
    public var rowPictureSpacing: Double
    /// The box that holds a row's flag or icon, and its checkmark.
    public var leadingWidth: Double
    public var iconSize: Double
    public var flagSize: Double
    public var checkSize: Double
    public var channelLogoWidth: Double
    public var channelLogoHeight: Double
    public var chapterMinWidth: Double
    public var chapterMaxWidth: Double
    public var chapterIconSize: Double
    public var progressWidth: Double
    public var progressHeight: Double
    public var stepCircleSize: Double
    public var stepTargetSize: Double
    public var stepIconSize: Double
    public var stepValueWidth: Double

    /// Phones, narrow tablet windows and Apple TV.
    public static let compact = PlayerDrawerSizes(
        roomy: false, widthLimit: 400, titleFont: 17, sectionFont: 12, rowFont: 15, detailFont: 13, emptyFont: 14,
        titleHeight: 44, rowHeight: 48, rowPaddingVertical: 6, rowPadding: 10, rowPicturePadding: 6,
        rowSpacing: 10, rowPictureSpacing: 12, leadingWidth: 20, iconSize: 18, flagSize: 20, checkSize: 17,
        channelLogoWidth: 60, channelLogoHeight: 40, chapterMinWidth: 56, chapterMaxWidth: 96, chapterIconSize: 16,
        progressWidth: 36, progressHeight: 4, stepCircleSize: 36, stepTargetSize: 44, stepIconSize: 16, stepValueWidth: 52)

    /// A tablet is held a little farther away than a phone. Rows use Apple's
    /// 17-point body size, two points over the phone's, and pictures are a
    /// fifth larger. The width fits a release name and its format on one line
    /// and leaves about two thirds of a landscape screen to the video.
    public static let roomy = PlayerDrawerSizes(
        roomy: true, widthLimit: 480, titleFont: 20, sectionFont: 13, rowFont: 17, detailFont: 14, emptyFont: 15,
        titleHeight: 48, rowHeight: 54, rowPaddingVertical: 8, rowPadding: 12, rowPicturePadding: 8,
        rowSpacing: 12, rowPictureSpacing: 14, leadingWidth: 22, iconSize: 20, flagSize: 22, checkSize: 19,
        channelLogoWidth: 72, channelLogoHeight: 48, chapterMinWidth: 96, chapterMaxWidth: 120, chapterIconSize: 18,
        progressWidth: 40, progressHeight: 4, stepCircleSize: 40, stepTargetSize: 48, stepIconSize: 18, stepValueWidth: 60)

    /// The short side a window needs for the roomy sizes. Every full iPad
    /// window has it; half of a split iPad screen does not.
    public static let roomyShortSide: Double = 700

    /// The chapter frame: a quarter of the drawer, within its limits.
    public func chapterWidth(drawerWidth: Double) -> Double {
        min(chapterMaxWidth, max(chapterMinWidth, drawerWidth * 0.25)).rounded()
    }

    /// From the drawer's trailing edge to the round button on the title's
    /// line. A small corner puts it over the checkmarks' edge. An iPhone's
    /// large one curves into that spot, so half its radius keeps the circle clear.
    public func titleButtonInset(cornerRadius: Double) -> Double {
        max(8 + rowPadding, (cornerRadius / 2).rounded())
    }
}

/// Every size the player chrome uses, from the window size, insets and text
/// scale. Ported from `playerLayoutMetrics` in `mobile/lib/player-presentation.ts`.
public struct PlayerLayoutMetrics: Equatable, Sendable {
    public static let drawerMargin: Double = 8
    public static let drawerRadius: Double = 24
    /// Half of the timeline's 44-point touch row, less the half height of
    /// what it draws (the 13-point times, about 16 points tall).
    public static let inlineTimelineSlack: Double = 14

    public var gutter: Double
    /// From the top edge to the top bar's 48-point touch targets.
    public var topPadding: Double
    /// From the bottom edge to the lowest visible chrome.
    public var bottomPadding: Double
    /// The bottom padding of the chrome stack. With inline times, the
    /// timeline row's 44-point touch area reaches past the drawn track and
    /// times, so the row starts lower and its visible bottom lands on
    /// `bottomPadding`. The touch area never enters the bottom safe area.
    public var chromeBottomPadding: Double
    /// One horizontal margin for both edges.
    public var horizontalInset: Double
    public var landscape: Bool
    public var tablet: Bool
    public var inlineSideTimes: Bool
    public var stackTitleAndTools: Bool
    public var titleFontSize: Double
    public var titleLineHeight: Double
    public var titleMaxLines: Int
    public var drawerWidth: Double
    public var drawerSizes: PlayerDrawerSizes
    public var drawerTopInset: Double
    public var drawerBottomInset: Double
    public var drawerTrailingInset: Double
    /// Radius of the trailing corners: concentric with the display corner when the drawer sits in it.
    public var drawerTrailingRadius: Double
    public var subtitleBaseBottom: Double
    public var subtitleRaisedBottom: Double
    public var subtitleFontSize: Double
    public var chromeButtonSize: Double
    public var chromeIconSize: Double
    public var seekButtonSize: Double
    public var playButtonSize: Double
    public var transportGap: Double
    /// Where the skip pill and the Up Next play button sit, and their size.
    public var skipAnchor: PlayerSkipAnchor

    /// - Parameters:
    ///   - iPhone: true on an iOS phone, where landscape reports the sensor
    ///     housing inset on both sides and the display has rounded corners.
    ///   - sensorHousing: the measured side, when known.
    public init(width: Double, height: Double, insets: PlayerInsets, fontScale: Double = 1, iPhone: Bool = false, sensorHousing: SensorHousingSide? = nil) {
        landscape = width > height
        tablet = min(width, height) >= 600
        // A tablet uses one 32-point margin on every edge, the same as its
        // bottom margin above the home indicator, so the corners balance.
        gutter = tablet ? 32 : landscape ? 32 : 16
        // One horizontal margin on both edges, so a cutout on one side does not
        // push the title and timeline off center under the transport.
        horizontalInset = max(insets.leading, insets.trailing, gutter)
        let safeWidth = max(1, width - insets.leading - insets.trailing)
        let contentWidth = max(1, width - horizontalInset * 2)
        inlineSideTimes = contentWidth >= 520 && fontScale <= 1.3
        stackTitleAndTools = !landscape && (contentWidth < 340 || fontScale > 1.3)
        titleFontSize = tablet ? 28 : 22
        titleLineHeight = tablet ? 34 : 28
        titleMaxLines = landscape && !tablet ? 1 : 2
        chromeButtonSize = tablet ? 40 : 36
        // The top bar's circles sit inside 48-point touch targets. On a
        // tablet the circle's top edge lands on the gutter, as its side does.
        let circleSlack = (48 - chromeButtonSize) / 2
        topPadding = tablet
            ? max(insets.top + 8, gutter) - circleSlack
            : landscape ? max(insets.top + 2, 20) : max(insets.top + 6, 14)
        bottomPadding = tablet
            ? max(insets.bottom + 12, 32)
            : landscape ? max(insets.bottom + 8, 24) : max(insets.bottom + 12, 24)
        chromeBottomPadding = inlineSideTimes
            ? max(insets.bottom, bottomPadding - Self.inlineTimelineSlack)
            : bottomPadding

        let margin = Self.drawerMargin
        drawerTopInset = max(insets.top, margin)
        // A landscape iPhone reports the housing inset on both sides. Clear it
        // only on its actual side. Without a reading, assume the forced
        // landscape orientation, which puts the housing on the leading side.
        let symmetricPhoneInsets = iPhone && landscape && !tablet && insets.leading == insets.trailing
        drawerBottomInset = symmetricPhoneInsets ? margin : max(insets.bottom, margin)
        drawerTrailingInset = symmetricPhoneInsets
            ? (sensorHousing == .trailing ? max(insets.trailing, margin) : margin)
            : max(insets.trailing, margin)
        let drawerAvailable = max(1, width - max(insets.leading, margin) - drawerTrailingInset)
        let inCorner = drawerTopInset == margin && drawerTrailingInset == margin
        let displayRadius = iPhone && inCorner ? Self.displayCornerRadius(width: width, height: height, insets: insets) : 0
        drawerTrailingRadius = max(Self.drawerRadius, (displayRadius - margin).rounded())
        #if os(tvOS)
        // the television keeps its own width and the compact contents.
        drawerSizes = .compact
        let drawerWidthLimit: Double = tablet ? 420 : 360
        let landscapeDrawerFraction = 0.42
        #else
        // Give chapter titles and track names more room while keeping most of the video visible.
        drawerSizes = min(width, height) >= PlayerDrawerSizes.roomyShortSide ? .roomy : .compact
        // a narrow tablet window keeps the drawer width it had.
        let drawerWidthLimit = drawerSizes.roomy ? drawerSizes.widthLimit : tablet ? 460 : 400
        let landscapeDrawerFraction = 0.46
        #endif
        drawerWidth = min(drawerAvailable, drawerWidthLimit, max(260, (safeWidth * (landscape ? landscapeDrawerFraction : 0.86)).rounded()))

        subtitleBaseBottom = PlayerSubtitleStyle.baseBottom(height: height, bottomInset: insets.bottom)
        subtitleRaisedBottom = chromeBottomPadding + (inlineSideTimes ? 104 : 124) + (stackTitleAndTools ? 48 : 0)
        subtitleFontSize = PlayerSubtitleStyle.fontSize(width: width)
        chromeIconSize = tablet ? 20 : 18
        seekButtonSize = tablet ? 72 : landscape ? 64 : 56
        playButtonSize = tablet ? 96 : landscape ? 88 : 76
        transportGap = max(0, min(tablet ? 80 : landscape ? 60 : 32, (contentWidth - seekButtonSize * 2 - playButtonSize) / 2))
        skipAnchor = PlayerSkipAnchor(
            height: height,
            tablet: tablet,
            trailing: horizontalInset,
            chromeTop: subtitleRaisedBottom
        )
    }

    /// Display corner radii in points, keyed by the portrait screen size. UIKit
    /// has no public API for this value. Sizes shared by models use the smaller radius.
    static let iPhoneDisplayRadii: [String: Double] = [
        "375x812": 39, "414x896": 39, "360x780": 44, "390x844": 47.33, "428x926": 53.33,
        "393x852": 55, "430x932": 55, "402x874": 62, "420x912": 62, "440x956": 62,
    ]

    public static func displayCornerRadius(width: Double, height: Double, insets: PlayerInsets) -> Double {
        let key = "\(Int(min(width, height).rounded()))x\(Int(max(width, height).rounded()))"
        // A new iPhone with a sensor housing still has rounded corners.
        return iPhoneDisplayRadii[key] ?? (max(insets.top, insets.bottom, insets.leading, insets.trailing) >= 44 ? 55 : 0)
    }

    /// The loading wordmark box: the larger of 80% of the short side and 55%
    /// of the width (up to 560 points), and up to 26% of the height (up to 140).
    public static func loadingWordmarkSlot(width: Double, height: Double) -> (width: Double, height: Double) {
        let shortSide = min(width, height)
        return (min(max(shortSide * 0.8, width * 0.55), 560), min(height * 0.26, 140))
    }
}

/// The web default subtitle look: white Sunghyun Sans Medium, sized by the
/// viewport width, with a black outline and no box.
public enum PlayerSubtitleStyle {
    public static let fontName = "SunghyunSans-Medium"
    public static let lineHeight: Double = 1.4
    public static let outlineWidth: Double = 1.5
    public static let maxWidthFraction: Double = 0.9

    /// The optional box behind the text: its padding and corner radius, as
    /// shares of the text size.
    public static let boxPaddingX: Double = 0.4
    public static let boxPaddingY: Double = 0.15
    public static let boxRadius: Double = 0.25

    public static func fontSize(width: Double) -> Double {
        max(18, min(30, width * 0.021))
    }

    /// How far above the window bottom cues rest while the chrome is hidden:
    /// 6% of the height, and at least 12 points above the home indicator.
    /// The web's 10% sat too high on tall windows, most of all on iPad.
    public static func baseBottom(height: Double, bottomInset: Double = 0) -> Double {
        max(bottomInset + 12, (height * 0.06).rounded())
    }

    /// How far below the window top the second subtitle track rests in the
    /// "top" placement: 8% of the height, and never inside the top safe area.
    public static func secondaryTop(height: Double, topInset: Double = 0) -> Double {
        max(topInset + 8, (height * 0.08).rounded())
    }

    /// Space between a lifted cue and the top of the visible bottom chrome.
    public static let chromeGap: Double = 12

    /// How far above the window bottom cues sit while the chrome shows.
    /// `visibleChromeTops` are the distances from the window bottom to the top
    /// of what the viewer sees: the title text and the utility glass circles.
    /// Their layout boxes carry touch target slack, so the chrome's own box
    /// would push cues up to the transport buttons. The fixed `estimate` is
    /// used only until the chrome is measured.
    public static func raisedBottom(visibleChromeTops: [Double], estimate: Double) -> Double {
        guard let top = visibleChromeTops.filter({ $0 > 0 }).max() else { return estimate }
        return top + chromeGap
    }

    /// Eight evenly spaced offsets for the exterior half of the web's stroke.
    public static let outlineOffsets: [(x: Double, y: Double)] = outlineOffsets(width: outlineWidth)

    /// Eight copies around the glyphs draw a stroke of `width` points, the
    /// web's `-webkit-text-stroke`. A zero width draws none.
    public static func outlineOffsets(width: Double) -> [(x: Double, y: Double)] {
        guard width > 0 else { return [] }
        return (0..<8).map { index in
            let radians = Double(index) * .pi / 4
            let radius = width / 2
            return (cos(radians) * radius, sin(radians) * radius)
        }
    }
}

/// Where a resting thumb lands: the skip pill and the Up Next play button
/// sit here, and stay put when the chrome shows or hides.
///
/// A phone held in landscape pivots at its bottom corners, so the thumb
/// rests on the trailing side about a third of the height up. A tablet is
/// much taller, so the same share put the pill near the middle of the
/// picture. On a tablet it sits low instead, about 20 % up, just above the
/// chrome, where streaming apps put it. The share follows the window height
/// between the two, so Split View, Stage Manager and small windows land in
/// between. The anchor always clears the chrome (the title and utility row
/// above the timeline) and never passes the vertical center.
public struct PlayerSkipAnchor: Equatable, Sendable {
    /// The share of the height on a short (phone) window, up to 430 points.
    public static let shortShare: Double = 0.32
    /// The share on a tall (tablet) window, from 744 points.
    public static let tallShare: Double = 0.20
    public static let shortHeight: Double = 430
    public static let tallHeight: Double = 744

    /// From the window bottom to the control's vertical center.
    public var centerFromBottom: Double
    /// From the window's trailing edge to the control's trailing edge: the
    /// safe area and the horizontal inset, clear of the sensor housing.
    public var trailing: Double
    /// The visible capsule's height.
    public var pillHeight: Double
    /// The touch target's height around the capsule.
    public var touchHeight: Double
    public var fontSize: Double
    /// The chevrons glyph's box; the glyph is 10/24 of it tall. At 22 the
    /// glyph and its stroke stand as tall as the label's capitals.
    public var iconSize: Double
    /// Stroke width on Lucide's 24-point grid: heavier than the default 2,
    /// so the glyph's 2-point stem matches the semibold label's.
    public var iconStroke: Double

    /// - Parameter chromeTop: from the window bottom to just above the
    ///   chrome's title and utility row while it shows.
    public init(height: Double, tablet: Bool, trailing: Double, chromeTop: Double) {
        // a tablet is seen from farther away: scale by about the title's
        // ratio (28 / 22 points), so the pill reads as a main control.
        let scale = tablet ? 1.2 : 1
        pillHeight = (40 * scale).rounded()
        touchHeight = max(48, pillHeight + 8)
        fontSize = (15 * scale).rounded()
        iconSize = (22 * scale).rounded()
        iconStroke = 2.25
        self.trailing = trailing

        let progress = min(1, max(0, (height - Self.shortHeight) / (Self.tallHeight - Self.shortHeight)))
        let share = Self.shortShare + (Self.tallShare - Self.shortShare) * progress
        let lowest = chromeTop + pillHeight / 2
        let highest = height / 2 - pillHeight / 2
        centerFromBottom = min(max(height * share, lowest), highest).rounded()
    }
}
