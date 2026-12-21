#if os(iOS)
// live tv is iphone and ipad only for now.
import NavigatorKit
import SwiftUI

/// A channel's logo fitted on a neutral tile, or its name when it has none.
/// Providers' logos come in every shape, so nothing is cropped, and a
/// one-color logo is redrawn when it would vanish on the tile.
struct LiveChannelLogo: View {
    let channel: LiveChannel
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large

    @Environment(AppModel.self) private var app
    @Environment(\.displayScale) private var displayScale
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var logo: UIImage?
    @State private var analysis: WordmarkAnalysis?
    @State private var failed = false

    var body: some View {
        Palette.muted
            .overlay {
                if let logo {
                    Image(uiImage: logo)
                        .resizable()
                        .interpolation(.high)
                        .aspectRatio(contentMode: .fit)
                        .modifier(WordmarkTreatment(treatment: Wordmark.treatment(analysis, light: colorScheme == .light)))
                        .padding(.horizontal, size.width * 0.14)
                        .padding(.vertical, size.height * 0.2)
                        .transition(.opacity)
                } else if url == nil || failed {
                    Text(channel.name)
                        .navigatorFont(.chip)
                        .foregroundStyle(Palette.foreground)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .minimumScaleFactor(0.8)
                        .padding(Spacing.xs)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .task(id: url) { await load() }
            .accessibilityHidden(true)
    }

    private var url: URL? { LiveChannelArt.logoURL(channel, service: app.service, pixels: size.width * displayScale) }

    private func load() async {
        failed = false
        guard let url else { logo = nil; return }
        if let cached = ImagePipeline.shared.cached(url), let known = ImagePipeline.shared.cachedWordmark(url) {
            (logo, analysis) = (cached, known)
            return
        }
        logo = nil
        // a fling passes hundreds of rows; only the ones that stay load.
        guard (try? await Task.sleep(for: .milliseconds(60))) != nil else { return }
        // measured before it shows, so its color never flips on screen.
        let measured = await ImagePipeline.shared.wordmark(for: url)
        let image = await ImagePipeline.shared.image(for: url)
        guard !Task.isCancelled else { return }
        analysis = measured
        guard let image else { failed = true; return }
        withAnimation(reduceMotion ? nil : Motion.easeOut(0.2)) { logo = image }
    }
}

enum LiveChannelArt {
    @MainActor
    static func logoURL(_ channel: LiveChannel, service: JellyfinService?, pixels: CGFloat) -> URL? {
        channel.logo.flatMap { service?.imageURL($0, maxWidth: ArtworkSize.tier(forPixels: pixels)) }
    }
}

/// How the app writes program times.
enum LiveTime {
    static func clock(_ date: Date) -> String { date.formatted(date: .omitted, time: .shortened) }

    static func range(_ program: LiveProgram) -> String { (program.start..<program.end).formatted(.interval.hour().minute()) }

    /// "Today", "Tomorrow" or the weekday.
    static func day(_ date: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "Today" }
        if calendar.isDateInTomorrow(date) { return "Tomorrow" }
        return date.formatted(.dateTime.weekday(.wide))
    }
}

/// A channel as a rail card on Home and in Search: its logo, its name and
/// what is on now.
struct LiveChannelCard: View {
    let channel: LiveChannel
    let width: CGFloat
    /// The channels beside it, for channel up and down in the player.
    let lineup: [LiveChannel]
    var onOpen: (() -> Void)?

    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        Button {
            haptics.play(.impact)
            onOpen?()
            playback.watch(channel, lineup: lineup)
        } label: {
            VStack(alignment: .leading, spacing: Spacing.s) {
                LiveChannelLogo(channel: channel, size: CGSize(width: width, height: (width * 9 / 16).rounded()))
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(channel.name)
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(Palette.foreground)
                    // a space holds the line, so cards with and without a program line up.
                    Text(channel.current?.name ?? " ")
                        .navigatorFont(.cardSubtitle)
                        .foregroundStyle(Palette.mutedForeground)
                }
                .lineLimit(1)
            }
            .frame(width: width, alignment: .leading)
            .contentShape(Rectangle())
        }
        .cardButton()
        .liveChannelMenu(channel, lineup: { lineup })
        .accessibilityLabel([channel.name, channel.current?.name].compactMap { $0 }.joined(separator: ", "))
        .accessibilityHint("Watch channel")
        .accessibilityIdentifier("live-card-\(channel.id)")
    }

    /// Two and a bit on a phone, so the rail shows that it scrolls.
    static func width(_ metrics: LayoutMetrics) -> CGFloat { metrics.isRoomy ? 200 : 156 }
}

/// Press and hold on a channel: watch it, read about the program, or
/// change the favorite.
private struct LiveChannelMenu: ViewModifier {
    let channel: LiveChannel
    let lineup: () -> [LiveChannel]
    let showInfo: (() -> Void)?

    @Environment(AppModel.self) private var app
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @State private var failed = false

    func body(content: Content) -> some View {
        let favorite = app.liveTV?.isFavorite(channel) ?? channel.isFavorite
        content
            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: Radius.large, style: .continuous))
            .contextMenu {
                Button {
                    haptics.play(.impact)
                    playback.watch(channel, lineup: lineup())
                } label: {
                    Label("Watch Channel", systemImage: "play.fill")
                }
                .accessibilityIdentifier("live-menu-watch")
                if let showInfo {
                    Button(action: showInfo) { Label("Program Info", systemImage: "info.circle") }
                        .accessibilityIdentifier("live-menu-info")
                }
                Button {
                    setFavorite(!favorite)
                } label: {
                    Label(favorite ? "Remove from Favorites" : "Add to Favorites", systemImage: favorite ? "heart.slash" : "heart")
                }
                .accessibilityIdentifier("live-menu-favorite")
            }
            .alert("Could not change favorites", isPresented: $failed) {
                Button("OK") {}
            } message: {
                Text("Check your connection and try again.")
            }
    }

    private func setFavorite(_ favorite: Bool) {
        guard let live = app.liveTV else { return }
        haptics.play(favorite ? .toggleOn : .toggleOff)
        Task {
            do {
                try await live.setFavorite(favorite, channel)
            } catch {
                haptics.play(.failure)
                failed = true
            }
        }
    }
}

extension View {
    /// Adds a channel's hold menu. `lineup` runs only when the viewer chooses to watch.
    func liveChannelMenu(_ channel: LiveChannel, lineup: @escaping () -> [LiveChannel], showInfo: (() -> Void)? = nil) -> some View {
        modifier(LiveChannelMenu(channel: channel, lineup: lineup, showInfo: showInfo))
    }
}

/// A program the viewer asked about, with its channel.
struct LiveProgramInfo: Identifiable {
    let channel: LiveChannel
    let program: LiveProgram
    let lineup: [LiveChannel]
    var id: String { program.id }
}

/// About one program: when it airs, what it is, and its channel.
struct LiveProgramSheet: View {
    let info: LiveProgramInfo

    @Environment(\.dismiss) private var dismiss
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics

    var body: some View {
        let program = info.program
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Spacing.xl) {
                    HStack(spacing: Spacing.m) {
                        LiveChannelLogo(channel: info.channel, size: CGSize(width: 80, height: 48))
                        Text(info.channel.name)
                            .navigatorFont(.bodyMedium)
                            .foregroundStyle(Palette.mutedForeground)
                    }
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text(program.name)
                            .navigatorFont(.sheetHeading)
                            .accessibilityAddTraits(.isHeader)
                        if let episode = program.episodeTitle {
                            Text(episode).navigatorFont(.bodyMedium)
                        }
                        Text("\(LiveTime.day(program.start)), \(LiveTime.range(program))")
                            .navigatorFont(.caption)
                            .monospacedDigit()
                            .foregroundStyle(Palette.mutedForeground)
                    }
                    Button {
                        haptics.play(.impact)
                        dismiss()
                        playback.watch(info.channel, lineup: info.lineup)
                    } label: {
                        // the channel, not the program: a later program is not on yet.
                        Label {
                            Text("Watch channel")
                        } icon: {
                            LucideIcon(.play, size: 18, filled: true)
                        }
                        .frame(maxWidth: .infinity)
                    }
                    .navigatorButton(.primary)
                    .accessibilityIdentifier("live-info-watch")
                    if let overview = program.overview {
                        Text(overview)
                            .navigatorFont(.synopsis)
                            .foregroundStyle(Palette.foreground)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Spacing.xl)
                .padding(.bottom, Spacing.xxl)
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("live-info-done")
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .accessibilityIdentifier("live-info")
    }
}
#endif
