import NavigatorKit
import SwiftUI

/// The signed-in user's picture as a circle: their Jellyfin profile
/// picture over a generated avatar (a gradient from their user ID with the
/// first letter of their name), which shows while the picture loads and
/// when there is none. Signed out, the Lucide user icon. Settings and the
/// account button share it.
struct AccountAvatar: View {
    @Environment(AppModel.self) private var model
    @Environment(\.displayScale) private var displayScale

    let size: CGFloat
    /// Signed out, draws the icon on the neutral circle. Off where the
    /// button's own glass is the circle.
    var framed = true

    var body: some View {
        ZStack {
            if let session = model.service?.session {
                GeneratedAvatarView(userID: session.userID, name: model.account?.name ?? session.userName, size: size)
                if let pictureURL {
                    // the generated avatar stays under the picture until it loads, or if it fails.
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

    private var pictureURL: URL? {
        guard let account = model.account, let service = model.service, account.userID == service.session.userID else { return nil }
        return service.userImageURL(tag: account.imageTag, maxWidth: ArtworkSize.tier(forPixels: size * displayScale))
    }
}

/// The drawn avatar: one of eight gradients picked from the user ID, with
/// the name's first letter, or a person icon when there is no name. Drawn
/// here rather than fetched, so the name never goes to another service.
struct GeneratedAvatarView: View {
    let userID: String
    let name: String?
    let size: CGFloat

    var body: some View {
        let colors = GeneratedAvatar.colors(userID: userID)
        Circle()
            .fill(LinearGradient(colors: [Color(hex: colors.top), Color(hex: colors.bottom)],
                                 startPoint: .topLeading, endPoint: .bottomTrailing))
            .overlay {
                if let initial = GeneratedAvatar.initial(of: name) {
                    Text(initial)
                        // a fixed size: the letter belongs to the circle, which does not grow.
                        .font(.custom(NavigatorFace.semibold.rawValue, fixedSize: (size * 0.42).rounded()))
                        .foregroundStyle(.white)
                } else {
                    LucideIcon(.user, size: (size * 0.5).rounded())
                        .foregroundStyle(.white)
                }
            }
            .frame(width: size, height: size)
    }
}

// parity: account.avatar-button
/// The round account button at the top trailing edge of Home, Library and
/// Downloads. It opens Settings on the current tab. Account switching and
/// a list of sources will open from here later, so it stays one reusable
/// view.
struct AccountButton: View {
    enum Style {
        /// Over artwork, as on Home's hero, centered where the title page's
        /// header buttons sit, inside a 48-point target.
        case floating
        /// A navigation bar item.
        case toolbar
    }

    /// The picture's size everywhere it shows as a button: the height of
    /// the bar's glass buttons on iOS 26, so it lines up with the one
    /// beside it, and a plain bar button's height before that.
    static var size: CGFloat {
        if #available(iOS 26, *) { 44 } else { 32 }
    }

    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics

    var style: Style = .floating

    var body: some View {
        Button(action: open) {
            switch style {
            case .floating:
                // the same picture as in the bars, in the title page's 48-point target.
                AccountAvatar(size: Self.size)
                    .frame(width: ControlMetrics.minHeight, height: ControlMetrics.minHeight)
                    .contentShape(Circle())
            case .toolbar:
                // no frame or padding: the bar centers the item on its own line.
                AccountAvatar(size: Self.size)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Account and settings")
        .accessibilityIdentifier("account-button")
    }

    private func open() {
        haptics.play(.selection)
        router.open(.settings)
    }
}

/// The account button as a trailing navigation bar item. On iOS 26 the
/// bar's shared glass is hidden behind a picture, as the App Store does,
/// so the avatar is not boxed in a second circle or merged into the glass
/// of the item beside it.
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
