import NavigatorKit
import SwiftUI

/// The signed-in user's picture as a circle: their Jellyfin profile picture,
/// else the first letter of their name on a neutral fill, else (signed
/// out) the Lucide user icon. Settings and the account button share it.
struct AccountAvatar: View {
    @Environment(AppModel.self) private var model
    @Environment(\.displayScale) private var displayScale

    let size: CGFloat
    /// Signed out, draws the icon on the neutral circle. Off where the
    /// button's own glass is the circle.
    var framed = true

    var body: some View {
        ZStack {
            if let name {
                Circle().fill(Palette.secondary)
                Text(AccountProfile.initial(of: name))
                    // a fixed size: the letter belongs to the circle, which does not grow.
                    .font(.custom(NavigatorFace.semibold.rawValue, fixedSize: (size * 0.42).rounded()))
                    .foregroundStyle(Palette.secondaryForeground)
                if let pictureURL {
                    // the letter stays under the picture until it loads, or if it fails.
                    ArtworkImage(url: pictureURL, placeholder: .clear, identity: pictureURL.absoluteString, symbol: false)
                        .clipShape(Circle())
                }
            } else {
                if framed { Circle().fill(Palette.secondary) }
                LucideIcon(.user, size: (size * 0.5).rounded())
                    .foregroundStyle(Palette.foreground)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }

    private var name: String? {
        guard let session = model.service?.session else { return nil }
        return model.account?.name ?? session.userName
    }

    private var pictureURL: URL? {
        guard let account = model.account, let service = model.service, account.userID == service.session.userID else { return nil }
        return service.userImageURL(tag: account.imageTag, maxWidth: ArtworkSize.tier(forPixels: size * displayScale))
    }
}

// parity: account.avatar-button
/// The round account button at the top trailing edge of Home, Library and
/// Downloads. It opens Settings on the current tab. Account switching and
/// a list of sources will open from here later, so it stays one reusable
/// view.
struct AccountButton: View {
    enum Style {
        /// Over artwork, as on Home's hero: the title page's 40-point glass
        /// circle inside a 48-point target.
        case floating
        /// A navigation bar item: a 36-point circle.
        case toolbar
    }

    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics

    var style: Style = .floating

    var body: some View {
        Button(action: open) {
            switch style {
            case .floating:
                AccountAvatar(size: ControlMetrics.compactHeight, framed: false)
            case .toolbar:
                AccountAvatar(size: 36)
                    .frame(width: 44, height: 44)
                    .contentShape(Circle())
            }
        }
        .modifier(AccountButtonStyle(style: style))
        .accessibilityLabel("Account and settings")
        .accessibilityIdentifier("account-button")
    }

    private func open() {
        haptics.play(.selection)
        router.open(.settings)
    }
}

private struct AccountButtonStyle: ViewModifier {
    let style: AccountButton.Style

    func body(content: Content) -> some View {
        switch style {
        case .floating:
            // the picture fills the glass circle, so the glass shows only as
            // its edge and press feedback; signed out, the icon sits on it.
            content.glassIconButton(compact: true)
        case .toolbar:
            content.buttonStyle(.plain)
        }
    }
}

/// The account button as a trailing navigation bar item. On iOS 26 the
/// bar's shared glass is hidden behind a picture, as the App Store does,
/// so the avatar is not boxed in a second circle.
struct AccountToolbarItem: ToolbarContent {
    var body: some ToolbarContent {
        #if os(iOS)
        if #available(iOS 26, *) {
            ToolbarItem(placement: .topBarTrailing) {
                AccountButton(style: .toolbar)
            }
            .sharedBackgroundVisibility(.hidden)
        } else {
            ToolbarItem(placement: .topBarTrailing) {
                AccountButton(style: .toolbar)
            }
        }
        #else
        ToolbarItem {
            AccountButton(style: .toolbar)
        }
        #endif
    }
}

extension View {
    /// Puts the floating account button at the top trailing corner, where
    /// the title page puts Back at the leading one: the same row, gutter and
    /// size, so the two pages' header controls line up. On an iPad with the
    /// tab bar at the top, it shares the tab bar's row.
    ///
    /// `scrollSpace` is the scroll view's viewport space. The button keeps
    /// its place while the page is pulled down past its top, and scrolls
    /// away with the page as normal.
    func accountButtonOverlay(metrics: LayoutMetrics, topInset: CGFloat, scrollSpace: NamedCoordinateSpace) -> some View {
        modifier(AccountButtonOverlay(metrics: metrics, topInset: topInset, scrollSpace: scrollSpace))
    }
}

private struct AccountButtonOverlay: ViewModifier {
    let metrics: LayoutMetrics
    let topInset: CGFloat
    let scrollSpace: NamedCoordinateSpace

    func body(content: Content) -> some View {
        let width = Double(metrics.width)
        let tablet = TitleLayout.isTablet(width: width, height: Double(metrics.height))
        let toolbar = ArtworkToolbar(topInset: Double(topInset), fontScale: 1,
                                     gutter: TitleLayout.gutter(roomy: TitleLayout.isRoomy(width: width)),
                                     tablet: tablet, windowTopInset: Self.windowTopInset.map(Double.init))
        content.overlay(alignment: .topTrailing) {
            AccountButton(style: .floating)
                .padding(.trailing, toolbar.backGutter - (ControlMetrics.minHeight - ControlMetrics.compactHeight) / 2)
                .padding(.top, toolbar.paddingTop)
                .visualEffect { [scrollSpace] content, proxy in
                    // the pull-down stretches the hero but should not drag
                    // the button with it, so cancel the overscroll. this is
                    // the same render-time read the hero's stretch uses, not
                    // a second scroll observer.
                    content.offset(y: -max(0, proxy.frame(in: scrollSpace).minY))
                }
        }
    }

    /// The window's top safe area (the status bar), without the inset the
    /// iPad floating tab bar adds.
    @MainActor
    private static var windowTopInset: CGFloat? {
        #if os(iOS)
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return scene?.keyWindow?.safeAreaInsets.top
        #else
        nil
        #endif
    }
}
