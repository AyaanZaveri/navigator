import NavigatorKit
import SwiftUI

struct HomeView: View {
    @Environment(AppModel.self) private var model
    @Environment(AppRouter.self) private var router

    var body: some View {
        GeometryReader { proxy in
            let metrics = LayoutMetrics(container: proxy)
            Group {
                switch model.homeState {
                case .idle where model.service == nil:
                    Button("Sign in to Jellyfin") { router.tab = .settings }
                        .pillButton(.action)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .accessibilityIdentifier("home-sign-in")
                case .idle, .loading:
                    ProgressView()
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                case let .failed(message):
                    HomeMessage(title: "Home did not load", message: message, retry: true)
                case let .loaded(content) where content.isEmpty:
                    HomeMessage(title: "Nothing in your library yet", message: nil, retry: true)
                case let .loaded(content):
                    HomeContentView(content: content, metrics: metrics)
                }
            }
        }
        .background(Palette.background)
        .task(id: model.phase) { await model.loadHome() }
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
        VStack(spacing: Spacing.l) {
            Text(title)
                .navigatorFont(.title)
                .foregroundStyle(Palette.foreground)
                .multilineTextAlignment(.center)
            if let message {
                Text(message)
                    .navigatorFont(.caption)
                    .foregroundStyle(Palette.mutedForeground)
                    .multilineTextAlignment(.center)
            }
            HStack(spacing: Spacing.m) {
                if retry {
                    Button("Try again") { Task { await model.loadHome(force: true) } }
                        .navigatorButton(.primary)
                }
                Button("Sign out") { Task { await model.signOut() } }
                    .navigatorButton(.outline)
            }
        }
        .padding(Spacing.xxxl)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct HomeContentView: View {
    @Environment(AppModel.self) private var model
    let content: HomeContent
    let metrics: LayoutMetrics

    var body: some View {
        ScrollView(.vertical) {
            VStack(alignment: .leading, spacing: LayoutMetrics.isTV ? 56 : Spacing.xxxl) {
                if !content.featured.isEmpty {
                    HeroCarousel(items: content.featured, metrics: metrics)
                }
                if !content.continueWatching.isEmpty {
                    MediaSection(title: "Continue Watching", id: "continue", metrics: metrics, items: content.continueWatching) { item in
                        ContinueCard(item: item, width: metrics.continueWidth)
                    }
                }
                if !content.recentMovies.isEmpty {
                    MediaSection(title: "Recently added movies", id: "movies", metrics: metrics, items: content.recentMovies) { item in
                        MediaCard(item: item, width: metrics.posterWidth)
                    }
                }
                if !content.recentShows.isEmpty {
                    MediaSection(title: "Recently added shows", id: "shows", metrics: metrics, items: content.recentShows) { item in
                        MediaCard(item: item, width: metrics.posterWidth)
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
        HStack(spacing: Spacing.l) {
            if let session = model.service?.session {
                Text("\(session.userName) on \(session.serverName ?? session.server.host() ?? "Jellyfin")")
                    .navigatorFont(.footnote)
                    .foregroundStyle(Palette.mutedForeground)
            }
            Spacer(minLength: 0)
            Button("Sign out") { Task { await model.signOut() } }
                .navigatorButton(.secondary, size: .compact)
                .accessibilityIdentifier("sign-out")
        }
        .padding(.horizontal, metrics.gutter)
        #if os(tvOS)
        .focusSection()
        #endif
    }
}
