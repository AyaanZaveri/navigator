#if os(iOS)
// live tv is iphone and ipad only for now.
import NavigatorKit
import SwiftUI

/// A channel's logo on a tile in the channel's own color (`LogoTile`), or
/// its name when it has none.
struct LiveChannelLogo: View {
    let channel: LiveChannel
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var loaded: Loaded?

    /// What a load found, and for which channel: the guide hands a view that
    /// scrolled away to another channel.
    private struct Loaded {
        let key: String
        /// Nil when the channel has no logo, or none that loaded.
        let logo: LiveLogoTile?
    }

    private var key: String { "\(channel.id) \(settings.channelLogoSource.rawValue)" }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        // a known logo is there on the first frame, so a row that comes back does not blink.
        let mine = loaded?.key == key ? loaded : nil
        let logo = mine?.logo ?? LiveLogoTiles.shared.cached(channel, source: settings.channelLogoSource)
        ZStack {
            Color(logo?.tile.color ?? LogoTile.base)
            if let logo {
                artwork(logo).transition(.opacity)
            } else if mine != nil {
                Text(channel.name)
                    .navigatorFont(.chip)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .padding(Spacing.xs)
            }
        }
        .frame(width: size.width, height: size.height)
        .clipShape(shape)
        // black tiles on the dark page and white ones on the light page need an edge.
        .overlay { shape.strokeBorder(Palette.border, lineWidth: 1) }
        .task(id: key) { await load() }
        .accessibilityHidden(true)
    }

    /// The canvas drawn so that its ink fills the middle of the tile. The
    /// sides get more air than the top, or a wide wordmark towers over a square mark.
    private func artwork(_ logo: LiveLogoTile) -> some View {
        let box = CGSize(width: size.width * 0.72, height: size.height * 0.66)
        let place = logo.tile.placement(width: box.width, height: box.height)
        return Image(uiImage: logo.image)
            .resizable()
            .interpolation(.high)
            .frame(width: place.width, height: place.height)
            // a finished picture has corners of its own; every other logo ends in clear space or the tile's color.
            .clipShape(RoundedRectangle(cornerRadius: logo.tile.route == .plain ? 4 : 0, style: .continuous))
            .position(x: (size.width - box.width) / 2 + place.x + place.width / 2,
                      y: (size.height - box.height) / 2 + place.y + place.height / 2)
    }

    private func load() async {
        let source = settings.channelLogoSource, key = key
        guard LiveLogoTiles.shared.cached(channel, source: source) == nil else { return }
        // a fling passes hundreds of rows; only the ones that stay load.
        guard (try? await Task.sleep(for: .milliseconds(60))) != nil else { return }
        // the name stands in after the first try; a row still on screen gets two more.
        for wait in [Duration.seconds(4), .seconds(15), .zero] {
            let found = await LiveLogoTiles.shared.tile(for: channel, source: source, service: app.service)
            guard !Task.isCancelled else { return }
            if let found {
                withAnimation(reduceMotion ? nil : Motion.easeOut(0.2)) { loaded = Loaded(key: key, logo: found) }
                return
            }
            loaded = Loaded(key: key, logo: nil)
            guard wait > .zero, (try? await Task.sleep(for: wait)) != nil else { return }
        }
    }
}

private extension Color {
    init(_ rgb: LogoTile.RGB) {
        self.init(.sRGB, red: Double(rgb.red) / 255, green: Double(rgb.green) / 255, blue: Double(rgb.blue) / 255)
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
                            // the sheet is glass over bright tiles, where gray is lost.
                            .foregroundStyle(Palette.foreground)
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
                            .foregroundStyle(Palette.foreground)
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
