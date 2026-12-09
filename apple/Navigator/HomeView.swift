import NavigatorKit
import SwiftUI

struct HomeView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback
    @AppStorage("navigator.jellyfin-sign-in-offered") private var offeredSignIn = false
    @State private var showsSignIn = false

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            HomeFeed(store: model.homeStore, signedIn: model.service != nil, metrics: metrics) {
                showsSignIn = true
            }
            .sheet(isPresented: $showsSignIn, onDismiss: { offeredSignIn = true }) {
                #if os(iOS)
                if metrics.isRoomy {
                    SignInView().presentationSizing(.form)
                } else {
                    SignInView()
                        .presentationDetents([.height(420), .large])
                        .presentationDragIndicator(.visible)
                }
                #else
                SignInView()
                #endif
            }
        }
        .background(Palette.background.ignoresSafeArea())
        .task(id: ObjectIdentifier(model.homeStore)) { await model.homeStore.load() }
        .task(id: model.phase) {
            if model.phase == .signedOut, !offeredSignIn {
                showsSignIn = true
            } else if model.phase == .signedIn {
                showsSignIn = false
            }
        }
        .onChange(of: playback.request) { previous, current in
            guard previous != nil, current == nil, model.phase == .signedIn else { return }
            Task { await model.homeStore.refresh() }
        }
        #if os(iOS)
        .toolbar(.hidden, for: .navigationBar)
        #endif
    }
}

private struct HomeFeed: View {
    let store: HomeStore
    let signedIn: Bool
    let metrics: LayoutMetrics
    let signIn: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                hero
                if let content = store.content {
                    if signedIn, !resumeEntries.isEmpty {
                        MediaSection(title: "Continue Watching", id: "continue", metrics: metrics, items: resumeEntries,
                                     gutter: metrics.homeRailGutter) { entry in
                            ContinueCard(entry: entry, width: metrics.continueWidth, store: store)
                        }
                        .padding(.top, firstRailGap)
                        .padding(.bottom, 16)
                    }
                    catalogs(content.sections)
                } else if store.error == nil {
                    HomeLoadingRail(metrics: metrics)
                        .padding(.top, firstRailGap)
                }
                accountAction
                    .padding(.horizontal, metrics.homeRailGutter)
                    .padding(.top, railGap)
            }
            .padding(.bottom, metrics.isRoomy ? 24 : 106)
        }
        .coordinateSpace(.named(HomeScrollSpace.viewport))
        .scrollBounceBehavior(.always, axes: .vertical)
        .scrollIndicators(.hidden)
        #if os(iOS)
        .ignoresSafeArea(edges: [.top, .bottom])
        #endif
        .accessibilityIdentifier("home")
    }

    private var resumeEntries: [ContinueWatchingEntry] {
        store.content?.continueWatching.filter { $0.state == .resume } ?? []
    }

    private var firstRailGap: CGFloat { metrics.isRoomy ? 16 : 8 }
    private var railGap: CGFloat { metrics.isRoomy ? 32 : 20 }

    @ViewBuilder private var hero: some View {
        if let featured = store.content?.featured, !featured.isEmpty {
            HeroCarousel(items: featured, metrics: metrics, signIn: signIn)
        } else if store.error != nil {
            HomeMessage(
                title: signedIn ? "Could not load your library" : "Featured titles are unavailable",
                message: "Check your connection and try again."
            ) {
                Button("Try again") { Task { await store.refresh() } }
                    .navigatorButton(.primary)
                    .accessibilityIdentifier("home-retry")
            }
        } else if store.content == nil {
            HomeLoadingHero(metrics: metrics)
        } else {
            HomeMessage(
                title: signedIn ? "Nothing in your library yet" : "Browse movies and TV shows",
                message: signedIn ? "Add movies and shows to your Jellyfin server. Navigator shows titles that have an IMDb ID." : nil
            ) { EmptyView() }
        }
    }

    private func catalogs(_ sections: [CatalogSection]) -> some View {
        VStack(alignment: .leading, spacing: railGap) {
            ForEach(sections) { section in
                MediaSection(title: section.name, id: railID(section), metrics: metrics,
                             items: section.items, gutter: metrics.homeRailGutter) { entry in
                    MediaCard(item: entry.homeItem, width: metrics.posterWidth,
                              catalogPoster: entry.title.poster, preferPressScale: true,
                              zoomSource: "\(section.id)-\(entry.id)")
                }
            }
        }
        .padding(.top, sections.isEmpty ? 0 : firstRailGap)
        .padding(.bottom, Spacing.s)
    }

    private func railID(_ section: CatalogSection) -> String {
        switch section.id {
        case "jellyfin:recent-movies": "movies"
        case "jellyfin:recent-shows": "shows"
        default: section.id
        }
    }

    @ViewBuilder private var accountAction: some View {
        if signedIn {
            HomeSignOut()
        } else {
            Button("Sign in to Jellyfin", action: signIn)
                .navigatorButton(.primary)
                .accessibilityIdentifier("home-sign-in")
        }
    }
}

enum HomeScrollSpace: Hashable {
    case viewport
}

private struct HomeSignOut: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Button("Sign out") { Task { await model.signOut() } }
            .navigatorButton(.secondary, size: .compact)
            .accessibilityIdentifier("sign-out")
    }
}

private struct HomeMessage<Action: View>: View {
    let title: String
    let message: String?
    @ViewBuilder let action: Action

    var body: some View {
        VStack(spacing: Spacing.l) {
            Text(title)
                .navigatorFont(.sectionTitle)
                .accessibilityAddTraits(.isHeader)
            if let message {
                Text(message)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
            }
            action
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, Spacing.xxxl)
        .padding(.top, 64)
        .frame(maxWidth: .infinity, minHeight: 380)
    }
}

private struct HomeLoadingHero: View {
    let metrics: LayoutMetrics
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        VStack(alignment: metrics.isWide ? .leading : .center, spacing: 18) {
            placeholder(min(metrics.logoSize.width, 240), height: 64, radius: 12)
            placeholder(min(metrics.logoSize.width, 190), height: 12, radius: 6)
            placeholder(128, height: 48, radius: 24)
            placeholder(142, height: 28, radius: 14)
        }
        .padding(.horizontal, metrics.heroPadding)
        .padding(.bottom, 28)
        .frame(maxWidth: .infinity)
        .frame(height: metrics.heroHeight, alignment: metrics.isWide ? .bottomLeading : .bottom)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading featured titles")
        .accessibilityIdentifier("home-loading-hero")
    }

    private func placeholder(_ width: CGFloat, height: CGFloat, radius: CGFloat) -> some View {
        RoundedRectangle(cornerRadius: radius)
            .fill(Color(hex: colorScheme == .light ? 0xDEDEDE : 0x242424))
            .frame(width: width, height: height)
    }
}

private struct HomeLoadingRail: View {
    let metrics: LayoutMetrics
    @Environment(\.colorScheme) private var colorScheme

    private var shade: Color { Color(hex: colorScheme == .light ? 0xDEDEDE : 0x242424) }

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.m) {
            RoundedRectangle(cornerRadius: 5).fill(shade)
                .frame(width: 144, height: 18)
            HStack(spacing: metrics.railSpacing) {
                ForEach(0..<Int(ceil(metrics.width / (metrics.posterWidth + metrics.railSpacing))), id: \.self) { _ in
                    VStack(alignment: .leading, spacing: Spacing.s) {
                        RoundedRectangle(cornerRadius: Radius.medium).fill(shade)
                            .frame(width: metrics.posterWidth, height: metrics.posterWidth * 1.5)
                        RoundedRectangle(cornerRadius: Spacing.xs).fill(shade)
                            .frame(width: metrics.posterWidth * 0.8, height: 12)
                    }
                }
            }
            .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.leading, metrics.homeRailGutter)
        .frame(width: metrics.width, alignment: .leading)
        .clipped()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading catalogs")
        .accessibilityIdentifier("home-loading-catalogs")
    }
}

extension CatalogEntry {
    func homeDetail() async -> CatalogTitle? {
        let metadata = MetadataClient(cache: .shared)
        if let cached = await metadata.cachedTitle(kind: title.kind, imdbID: title.id) { return cached }
        return try? await metadata.title(kind: title.kind, imdbID: title.id)
    }

    /// The router still accepts the library summary used by the title and player screens.
    var homeItem: MediaItem {
        MediaItem(id: libraryItemID ?? title.id, kind: title.kind == .movie ? .movie : .series,
                  name: title.name, overview: title.overview, year: title.year, officialRating: title.certification,
                  communityRating: title.imdbRating, genres: title.genres ?? [])
    }
}
