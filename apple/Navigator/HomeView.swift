import NavigatorKit
import SwiftUI

struct HomeView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(size: proxy.size)
            Group {
                switch model.homeState {
                case .idle, .loading:
                    ProgressView()
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                case let .failed(message):
                    HomeMessage(title: "Home did not load", message: message, retry: true)
                case let .loaded(content) where content.isEmpty:
                    HomeMessage(title: "Nothing in your library yet", message: nil, retry: true)
                case let .loaded(content):
                    HomeContentView(content: content, metrics: metrics, topInset: proxy.safeAreaInsets.top)
                }
            }
        }
        .background(Color.black)
        .task { await model.loadHome() }
        #if os(iOS)
        .toolbar(.hidden, for: .navigationBar)
        #endif
    }
}

private struct HomeMessage: View {
    @Environment(AppModel.self) private var model
    let title: String
    let message: String?
    let retry: Bool

    var body: some View {
        VStack(spacing: 16) {
            Text(title).font(.title2.weight(.semibold))
            if let message { Text(message).foregroundStyle(.secondary).multilineTextAlignment(.center) }
            HStack(spacing: 12) {
                if retry {
                    Button("Try again") { Task { await model.loadHome(force: true) } }.pillButton()
                }
                Button("Sign out") { Task { await model.signOut() } }.pillButton(prominent: false)
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct HomeContentView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlaybackController.self) private var playback
    let content: HomeContent
    let metrics: LayoutMetrics
    let topInset: CGFloat

    var body: some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: LayoutMetrics.isTV ? 56 : 32) {
                if !content.featured.isEmpty {
                    HeroCarousel(items: content.featured, metrics: metrics, topInset: topInset)
                }
                if !content.continueWatching.isEmpty {
                    MediaRail(title: "Continue Watching", id: "continue", metrics: metrics, items: content.continueWatching) { item in
                        ContinueCard(item: item, width: metrics.continueWidth) { playback.play(item) }
                    }
                }
                if !content.recentMovies.isEmpty {
                    MediaRail(title: "Recently added movies", id: "movies", metrics: metrics, items: content.recentMovies) { item in
                        PosterCard(item: item, width: metrics.posterWidth)
                    }
                }
                if !content.recentShows.isEmpty {
                    MediaRail(title: "Recently added shows", id: "shows", metrics: metrics, items: content.recentShows) { item in
                        PosterCard(item: item, width: metrics.posterWidth)
                    }
                }
                AccountFooter(metrics: metrics)
            }
            .padding(.bottom, 40)
        }
        .scrollIndicators(.hidden)
        .ignoresSafeArea(edges: .top)
        .refreshable { await model.loadHome(force: true) }
        .accessibilityIdentifier("home")
    }
}

private struct AccountFooter: View {
    @Environment(AppModel.self) private var model
    let metrics: LayoutMetrics

    var body: some View {
        HStack(spacing: 16) {
            if let session = model.service?.session {
                Text("\(session.userName) on \(session.serverName ?? session.server.host() ?? "Jellyfin")")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            Button("Sign out") { Task { await model.signOut() } }
                .pillButton(prominent: false)
                .accessibilityIdentifier("sign-out")
        }
        .padding(.horizontal, metrics.gutter)
        #if os(tvOS)
        .focusSection()
        #endif
    }
}

// MARK: Rails

struct MediaRail<Card: View>: View {
    let title: String
    let id: String
    let metrics: LayoutMetrics
    let items: [MediaItem]
    @ViewBuilder let card: (MediaItem) -> Card

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title)
                .font(LayoutMetrics.isTV ? .title3.weight(.semibold) : .system(size: 20, weight: .bold))
                .padding(.horizontal, metrics.gutter)
                .accessibilityAddTraits(.isHeader)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: metrics.railSpacing) {
                    ForEach(items) { item in
                        card(item)
                    }
                }
                .scrollTargetLayout()
            }
            .contentMargins(.horizontal, metrics.gutter, for: .scrollContent)
            .scrollIndicators(.hidden)
            .scrollClipDisabled()
            .scrollTargetBehavior(.viewAligned)
        }
        .accessibilityIdentifier("rail-\(id)")
        #if os(tvOS)
        .focusSection()
        #endif
    }
}

struct PosterCard: View {
    @Environment(AppModel.self) private var model
    let item: MediaItem
    let width: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            NavigationLink(value: item) {
                VStack(alignment: .leading, spacing: 8) {
                    ArtworkImage(url: item.poster.flatMap { model.service?.imageURL($0, maxWidth: 480) })
                        .frame(width: width, height: width * 1.5)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    #if !os(tvOS)
                    caption
                    #endif
                }
            }
            .cardButton()
            .accessibilityLabel(item.name)
            .accessibilityIdentifier("poster-\(item.id)")
            #if os(tvOS)
            caption
            #endif
        }
        .frame(width: width, alignment: .leading)
    }

    private var caption: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(item.name)
                .font(.system(size: LayoutMetrics.isTV ? 24 : 14, weight: .medium))
                .foregroundStyle(.primary)
                .lineLimit(1)
            if let year = item.year {
                Text(String(year))
                    .font(.system(size: LayoutMetrics.isTV ? 20 : 13))
                    .foregroundStyle(.secondary)
            }
        }
        .frame(width: width, alignment: .leading)
    }
}

struct ContinueCard: View {
    @Environment(AppModel.self) private var model
    let item: MediaItem
    let width: CGFloat
    let action: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button(action: action) {
                ZStack(alignment: .bottomLeading) {
                    ArtworkImage(url: item.backdrop.flatMap { model.service?.imageURL($0, maxWidth: 960) })
                    LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
                    meta
                }
                .frame(width: width, height: width * 9 / 16)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .cardButton()
            .accessibilityLabel("Resume \(item.seriesName ?? item.name)")
            .accessibilityIdentifier("continue-\(item.id)")
            Text(item.seriesName ?? item.name)
                .font(.system(size: LayoutMetrics.isTV ? 24 : 14, weight: .medium))
                .lineLimit(1)
                .frame(width: width, alignment: .leading)
        }
    }

    private var meta: some View {
        HStack(spacing: 8) {
            Image(systemName: "play.fill").font(.system(size: 11))
            Capsule()
                .fill(Color.white.opacity(0.3))
                .frame(width: 36, height: 4)
                .overlay(alignment: .leading) {
                    Capsule().fill(Color.white).frame(width: 36 * (item.progress ?? 0), height: 4)
                }
            if let code = item.episodeCode {
                Text(code)
            }
            Spacer(minLength: 0)
            if let left = item.minutesLeft {
                Text("\(left) min left")
            }
        }
        .font(.system(size: LayoutMetrics.isTV ? 20 : 13, weight: .medium))
        .foregroundStyle(.white)
        .padding(12)
    }
}
