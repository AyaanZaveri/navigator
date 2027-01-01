#if os(iOS)
// live tv is iphone and ipad only for now.
import NavigatorKit
import SwiftUI

/// A reusable place for a logo. The guide reads it once for both columns.
@MainActor
final class LiveLogoDisplay {
    /// A request belongs to one channel and logo source. A recycled row gets a
    /// new request, so an old answer cannot paint over the next channel.
    @MainActor @Observable final class Request {
        let key: String
        var result: Loaded?

        init(key: String, cached: LiveLogoTile?) {
            self.key = key
            result = cached.map(Loaded.init)
        }
    }

    /// A completed lookup can have no picture. Then the tile shows the name.
    final class Loaded: Sendable {
        let logo: LiveLogoTile?
        init(_ logo: LiveLogoTile?) { self.logo = logo }
    }

    /// The pinned tile and scrolling cells draw the same immutable result.
    struct Frame: Equatable, Sendable {
        let channel: LiveChannel
        let source: ChannelLogoSource
        let request: Request
        let result: Loaded?

        nonisolated static func == (lhs: Frame, rhs: Frame) -> Bool {
            lhs.request === rhs.request && lhs.result === rhs.result && lhs.channel == rhs.channel
        }
    }

    private var current: Request?
    private var emptyRow: Int?

    func frame(at row: Int, channel: LiveChannel?, source: ChannelLogoSource) -> Frame? {
        guard let channel else {
            current = nil
            emptyRow = row
            return nil
        }
        // A row that was visible before its channel arrived fades in even a cached logo.
        let waited = emptyRow == row
        emptyRow = nil
        return frame(channel, source: source, waited: waited)
    }

    func frame(_ channel: LiveChannel, source: ChannelLogoSource, waited: Bool = false) -> Frame {
        let key = LiveLogoTiles.key(channel, source) as String
        let request: Request
        if let current, current.key == key {
            request = current
        } else {
            // Sample the cache only on entry. A prefetch must not skip a pending reveal.
            let cached = waited ? nil : LiveLogoTiles.shared.cached(channel, source: source)
            request = Request(key: key, cached: cached)
            current = request
        }
        return Frame(channel: channel, source: source, request: request, result: request.result)
    }

    /// Takes a color that another page found since. A tab keeps its rows, so without this
    /// a channel stays gray in Search and is red in the guide.
    func refresh(_ channel: LiveChannel, source: ChannelLogoSource) {
        guard let current, current.key == LiveLogoTiles.key(channel, source) as String, let shown = current.result?.logo,
              let known = LiveLogoTiles.shared.cached(channel, source: source), known.tile.color != shown.tile.color else { return }
        current.result = Loaded(known)
    }
}

// parity: browse.live-tv
/// A channel's logo on a tile in the channel's own color (`LogoTile`), or
/// its name when it has none.
struct LiveChannelLogo: View {
    let channel: LiveChannel
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large
    /// A line around the tile, for a page. Over video it only looks like a dark frame.
    var hasEdge = true
    /// How much of what is on has aired, as a bar on the tile.
    var progress: Double?
    var fallbackIcon: Lucide?

    /// The tile before its logo.
    static let emptyColor = Color(LogoTile.base)
    static let edge = Palette.foreground.opacity(0.1)

    @Environment(AppSettings.self) private var settings
    @State private var ownDisplay = LiveLogoDisplay()

    var body: some View {
        let frame = ownDisplay.frame(channel, source: settings.channelLogoSource)
        LiveLogoTileView(frame: frame, size: size, cornerRadius: cornerRadius, hasEdge: hasEdge, progress: progress, fallbackIcon: fallbackIcon)
            .onAppear { ownDisplay.refresh(channel, source: settings.channelLogoSource) }
    }
}

/// The guide also uses this directly, so the tile never reads a second copy of the row's state.
struct LiveLogoTileView: View {
    let frame: LiveLogoDisplay.Frame
    let size: CGSize
    var cornerRadius: CGFloat = Radius.large
    var hasEdge = true
    var progress: Double?
    var fallbackIcon: Lucide?

    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private var channel: LiveChannel { frame.channel }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let logo = frame.result?.logo
        ZStack {
            Color(logo?.tile.color ?? LogoTile.base)
            if let logo {
                artwork(logo).transition(.opacity)
            } else if frame.result != nil, let fallbackIcon {
                LucideIcon(fallbackIcon, size: size.height * 0.5)
                    .foregroundStyle(.white)
                    .offset(y: -lift)
            } else if frame.result != nil {
                Text(channel.name)
                    .navigatorFont(.chip)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.8)
                    .padding(Spacing.xs)
                    .offset(y: -lift)
                    .transition(.opacity)
            }
        }
        .frame(width: size.width, height: size.height)
        // a tile is one flat color, so it needs no blur or shade: they only smear the letters and turn a white tile gray.
        .overlay(alignment: .bottom) {
            if let progress {
                LiveTileBar(progress: progress, width: size.width, tile: logo?.tile, hasShade: logo?.tile.isPicture == true)
            }
        }
        .clipShape(shape)
        // black tiles on the dark page and white ones on the light page need an
        // edge, also over the guide's gray cells.
        .overlay { if hasEdge { shape.strokeBorder(LiveChannelLogo.edge, lineWidth: 1) } }
        .task(id: ObjectIdentifier(frame.request)) { await load() }
        .accessibilityHidden(true)
    }

    private var lift: CGFloat { progress == nil || frame.result?.logo?.tile.isPicture == true ? 0 : LiveTileBar.lift }

    /// The canvas drawn so that its ink fills the middle of the tile. The
    /// sides get more air than the top, or a wide wordmark towers over a square mark.
    private func artwork(_ logo: LiveLogoTile) -> some View {
        let box = CGSize(width: size.width * 0.72, height: lift > 0 ? LiveTileBar.tallest(size.height) : size.height * 0.66)
        let place = logo.tile.placement(width: box.width, height: box.height)
        return Image(uiImage: logo.image)
            .resizable()
            .interpolation(.high)
            .frame(width: place.width, height: place.height)
            // a finished picture has corners of its own; every other logo ends in clear space or the tile's color.
            .clipShape(RoundedRectangle(cornerRadius: logo.tile.isCard ? 4 : 0, style: .continuous))
            .position(x: (size.width - box.width) / 2 + place.x + place.width / 2,
                      y: (size.height - box.height) / 2 + place.y + place.height / 2 - lift)
    }

    private func load() async {
        guard frame.result?.logo == nil else { return }
        let source = frame.source
        // a fling passes hundreds of rows; only the ones that stay load.
        if LiveLogoTiles.shared.cached(channel, source: source) == nil, (try? await Task.sleep(for: .milliseconds(60))) == nil { return }
        // the name stands in after the first try; a row still on screen gets two more.
        for wait in [Duration.seconds(4), .seconds(15), .zero] {
            let found = await LiveLogoTiles.shared.tile(for: channel, source: source, service: app.service)
            guard !Task.isCancelled else { return }
            withAnimation(reduceMotion ? nil : Motion.revealTile) { frame.request.result = .init(found) }
            if found != nil { return }
            guard wait > .zero, (try? await Task.sleep(for: wait)) != nil else { return }
        }
    }
}

extension Color {
    init(_ rgb: LogoTile.RGB) {
        self.init(.sRGB, red: Double(rgb.red) / 255, green: Double(rgb.green) / 255, blue: Double(rgb.blue) / 255)
    }
}

/// How the app writes program times.
enum LiveTime {
    static func clock(_ date: Date) -> String { date.formatted(date: .omitted, time: .shortened) }

    static func range(_ program: LiveProgram) -> String {
        // past midnight the system's own form has both dates, and the day is already on the line over it.
        guard Calendar.current.isDate(program.start, inSameDayAs: program.end) else { return "\(clock(program.start))–\(clock(program.end))" }
        return (program.start..<program.end).formatted(.interval.hour().minute())
    }

    /// "9:00 PM", with "Tomorrow" before it after midnight.
    static func start(_ program: LiveProgram) -> String { start(program.start) }

    static func start(_ date: Date) -> String { Calendar.current.isDateInToday(date) ? clock(date) : "\(day(date)) \(clock(date))" }

    /// "Today", "Tomorrow" or the weekday.
    static func day(_ date: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "Today" }
        if calendar.isDateInTomorrow(date) { return "Tomorrow" }
        return date.formatted(.dateTime.weekday(.wide))
    }
}

// parity: search.live-tv
/// A channel or a program in Search: the logo, the name that fits the search,
/// and under it when it is on and where. What is on opens the channel, and
/// what is not on yet opens its info.
// a viewer types the name of a game or a show, so that name leads. the guide leads with the channel, because there it stays in place.
struct LiveSearchRow: View {
    let hit: LiveSearchHit
    var section: SportsLeague?
    /// Another result has the same channel name, so this one says where its channel is from.
    let isNameShared: Bool
    /// The channels beside it, for channel up and down in the player.
    let lineup: [LiveChannel]
    let showInfo: (LiveProgramInfo) -> Void
    let onOpen: () -> Void

    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics

    static let tile = CGSize(width: 112, height: 63)

    /// The plate of every other card's hold menu (`TitleCardMenu`).
    private static let platePadding: CGFloat = 14

    /// The row's width on the page, for the copy over the hold menu.
    @State private var width: CGFloat = 0

    private var channel: LiveChannel { hit.channel }
    private var program: LiveProgram? { hit.program ?? channel.current }
    private var place: String { isNameShared ? channel.nameWithCountry : channel.name }
    /// What the feed of one event shows is only in its name.
    private var event: (feed: String, name: String)? { program == nil ? channel.event : nil }
    private var name: String { hit.title ?? event?.name ?? place }

    /// What is on now. Nil for what comes later and for a channel with nothing on.
    private func airing(at now: Date) -> LiveProgram? { hit.isLater || hit.isIdle ? nil : program.flatMap { $0.isOver(at: now) ? nil : $0 } }

    /// The minutes that are left and the channel, or "9:00 PM · VORN 1" for a later program. With `spoken`, the minutes as words.
    // the time is first, so it is never what a long name cuts off, and the rows can be compared down one edge.
    // it says how much is left and not when it ends, because an end time alone leaves the math to the viewer.
    private func detail(at now: Date, spoken: Bool = false) -> String? {
        guard let program else {
            // the provider's own words for the time when it does not say of which country its clock is.
            let start = channel.game?.start.map(LiveTime.start) ?? [channel.game?.day.map(LiveTime.day), channel.game?.clock].compactMap { $0 }.joined(separator: " ")
            let parts = [start.isEmpty ? nil : start, channel.gamePlace ?? event?.feed].compactMap { $0 }
            return parts.isEmpty ? nil : parts.joined(separator: " · ")
        }
        if hit.isIdle { return program.name }
        // a game on one channel names it, with its country beside another of that name.
        let source = channel.game.map { $0.isOnSeveral || !isNameShared ? channel.gamePlace ?? place : place } ?? (hit.program == nil ? program.name : place)
        if hit.isLater { return "\(LiveTime.start(program)) · \(source)" }
        // it ended while the row was on screen. the channel is still a place to go, and the old program's name is not.
        guard let airing = airing(at: now) else { return hit.program == nil && channel.game == nil ? nil : source }
        let left = TimeLeftLabel(seconds: airing.end.timeIntervalSince(now))
        return "\(spoken ? left.spoken : left.label) · \(source)"
    }

    var body: some View {
        Button {
            onOpen()
            if hit.isLater, let program {
                haptics.play(.selection)
                showInfo(LiveProgramInfo(channel: channel, program: program, lineup: lineup))
            } else {
                haptics.play(.impact)
                playback.watch(channel, lineup: lineup)
            }
        } label: {
            content.contentShape(Rectangle())
        }
        .cardButton()
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .liveChannelMenu(channel, lineup: { lineup }, showInfo: program.map { program in
            { showInfo(LiveProgramInfo(channel: channel, program: program, lineup: lineup)) }
        }) {
            // the row has no ground of its own, so the shadow of a lifted row would show through its text.
            content
                .frame(width: max(0, width - 2 * Self.platePadding))
                .padding(Self.platePadding)
                .background(Palette.card, in: RoundedRectangle(cornerRadius: Radius.plate))
        }
        .accessibilityHint(hit.isLater ? "Show program info" : channel.game == nil ? "Watch channel" : "Watch game")
        .accessibilityIdentifier("live-result-\(channel.id)")
    }

    // the minutes go down and the bar grows while the page is open.
    private var content: some View {
        TimelineView(.everyMinute) { content(at: $0.date) }
    }

    private func content(at now: Date) -> some View {
        HStack(spacing: Spacing.m) {
            LiveRowPicture(channel: channel, size: Self.tile, progress: airing(at: now)?.progress(at: now), searchIcon: section?.fallbackIcon ?? hit.sportIcon ?? .tv, competition: section?.darkIcon)
            VStack(alignment: .leading, spacing: Spacing.xxs) {
                Text(name)
                    .navigatorFont(.cardTitle)
                    .foregroundStyle(Palette.foreground)
                    .lineLimit(2)
                if let detail = detail(at: now) {
                    // the name's size. the weight and the color already make it the quieter one.
                    Text(detail)
                        .navigatorFont(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Palette.mutedForeground)
                        // a channel's own name is short, so what is on there has room for two lines. and large text
                        // must not hide how many channels have a game.
                        .lineLimit(hit.program == nil || channel.game != nil ? 2 : 1)
                }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([name, detail(at: now, spoken: true)].compactMap { $0 }.joined(separator: ", "))
    }
}

/// Holds the place of a `LiveSearchRow` that is on its way.
struct LiveSearchRowSkeleton: View {
    var body: some View {
        HStack(spacing: Spacing.m) {
            RoundedRectangle(cornerRadius: Radius.large, style: .continuous)
                .fill(Palette.skeleton)
                .frame(width: LiveSearchRow.tile.width, height: LiveSearchRow.tile.height)
            // the row's own text, so the bars grow with the text size.
            VStack(alignment: .leading, spacing: Spacing.xxs) {
                Text(" ").navigatorFont(.cardTitle).overlay(alignment: .leading) { bar(width: 160, height: 12) }
                Text(" ").navigatorFont(.caption).overlay(alignment: .leading) { bar(width: 112, height: 10) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityHidden(true)
    }

    private func bar(width: CGFloat, height: CGFloat) -> some View {
        Capsule().fill(Palette.skeleton).frame(width: width, height: height)
    }
}

/// Press and hold on a channel: watch it, read about the program, or
/// change the favorite.
private struct LiveChannelMenu<Preview: View>: ViewModifier {
    let channel: LiveChannel
    let lineup: () -> [LiveChannel]
    let showInfo: (() -> Void)?
    /// What to show over the menu. Nil shows the view itself.
    let preview: (() -> Preview)?

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    @State private var failed = false

    func body(content: Content) -> some View {
        menu(content.contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: Radius.large, style: .continuous)))
            .alert("Could not change favorites", isPresented: $failed) {
                Button("OK") {}
            } message: {
                Text("Check your connection and try again.")
            }
    }

    @ViewBuilder private func menu(_ content: some View) -> some View {
        if let preview {
            // ios draws a preview outside the page, where these are missing and a logo would crash.
            content.contextMenu { items } preview: { preview().environment(app).environment(settings) }
        } else {
            content.contextMenu { items }
        }
    }

    @ViewBuilder private var items: some View {
        let favorite = app.liveTV?.isFavorite(channel.station) ?? channel.hasFavorite
        Button {
            haptics.play(.impact)
            playback.watch(channel, lineup: lineup())
        } label: {
            Label(channel.game == nil ? "Watch Channel" : "Watch Game", systemImage: "play.fill")
        }
        .accessibilityIdentifier("live-menu-watch")
        if let showInfo {
            Button(action: showInfo) { Label("Program Info", systemImage: "info.circle") }
                .accessibilityIdentifier("live-menu-info")
        }
        // a favorite is a channel, and a game on several does not say which.
        if channel.game?.isOnSeveral != true {
            Button {
                setFavorite(!favorite)
            } label: {
                Label(favorite ? "Remove from Favorites" : "Add to Favorites", systemImage: favorite ? "heart.slash" : "heart")
            }
            .accessibilityIdentifier("live-menu-favorite")
        }
    }

    private func setFavorite(_ favorite: Bool) {
        guard let live = app.liveTV else { return }
        haptics.play(favorite ? .toggleOn : .toggleOff)
        Task {
            do {
                try await live.setFavorite(favorite, channel.station)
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
        modifier(LiveChannelMenu<EmptyView>(channel: channel, lineup: lineup, showInfo: showInfo, preview: nil))
    }

    /// The same menu under a view of its own, for a cell that is longer than the screen or has no ground.
    func liveChannelMenu(_ channel: LiveChannel, lineup: @escaping () -> [LiveChannel], showInfo: (() -> Void)?,
                         @ViewBuilder preview: @escaping () -> some View) -> some View {
        modifier(LiveChannelMenu(channel: channel, lineup: lineup, showInfo: showInfo, preview: preview))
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
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.usesLiquidGlass) private var usesLiquidGlass
    @Environment(PlaybackController.self) private var playback
    @Environment(HapticsService.self) private var haptics
    /// The bar and the content under it.
    @State private var fittedHeight: CGFloat = 0
    /// The room the home indicator takes below the content.
    @State private var bottomInset: CGFloat = 0
    /// The bar over the content.
    @State private var topInset: CGFloat = 0

    // parity: search.live-games
    /// A game's two teams.
    private var game: MatchupTile? { info.channel.game.flatMap(TennisArtwork.shared.tile) }

    var body: some View {
        NavigationStack {
            ScrollView {
                content
                    .frame(maxWidth: .infinity, alignment: game == nil ? .leading : .center)
                    .padding(.horizontal, Spacing.xl)
                    .padding(.top, game == nil ? Spacing.s : Self.artUnderBar - Self.artFade)
                    .background(alignment: .top) {
                        if let game, topInset > 0 {
                            // the sheet is about the game, so its colors are the top of the sheet itself, with the bar on them.
                            GeometryReader { room in
                                LiveGameArt(tile: game, shape: .sheet, size: CGSize(width: room.size.width, height: topInset + Self.artUnderBar), cornerRadius: 0, hasEdge: false)
                                    .offset(y: -topInset)
                            }
                        }
                    }
                    // the home indicator's room is part of the gap, not on top of it.
                    .padding(.bottom, max(Spacing.xs, Spacing.xl - bottomInset))
            }
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentInsets.bottom } action: { bottomInset = $1 }
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentInsets.top } action: { topInset = $1 }
            .onScrollGeometryChange(for: CGFloat.self) { $0.contentSize.height + $0.contentInsets.top } action: { fittedHeight = $1 }
            .scrollBounceBehavior(.basedOnSize)
            .background {
                // the sheet is glass over bright tiles, so it needs a tint to read on.
                if usesLiquidGlass { Palette.card.opacity(0.4).ignoresSafeArea() }
            }
            .navigationTitle(info.channel.gamePlace ?? info.channel.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // nothing here to finish or save, so it closes and is not "Done".
                ToolbarItem(placement: .cancellationAction) {
                    SheetCloseButton { dismiss() }
                        .accessibilityIdentifier("live-info-close")
                }
            }
        }
        .frame(idealHeight: fittedHeight > 0 ? fittedHeight : nil)
        .presentationSizing(.form.fitted(horizontal: false, vertical: true))
        // most programs have a line or two of text, so half the screen would be empty.
        .presentationDetents(fittedHeight > 0 ? [.height(fittedHeight)] : [.medium])
        .presentationDragIndicator(.hidden)
        .presentationBackground {
            if !usesLiquidGlass { Palette.card }
        }
        .accessibilityIdentifier("live-info")
    }

    /// How far the art goes below the bar, and how much of that is only its end, where the text starts.
    private static let artUnderBar: CGFloat = 200, artFade: CGFloat = 56

    private var content: some View {
        // beside the logo, very large text would break in the middle of words.
        let header = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: Spacing.m))
            : AnyLayout(HStackLayout(alignment: .center, spacing: Spacing.m))
        return VStack(alignment: .leading, spacing: Spacing.xl) {
            VStack(alignment: game == nil ? .leading : .center, spacing: Spacing.m) {
                if game != nil {
                    airing
                } else {
                    header {
                        LiveRowPicture(channel: info.channel, size: CGSize(width: 72, height: 48))
                            // the bar already says the channel's name.
                            .accessibilityHidden(true)
                        airing
                    }
                }
                about
            }
            // the crests are in the middle, so their game's text is under them.
            .multilineTextAlignment(game == nil ? .leading : .center)
            .frame(maxWidth: .infinity, alignment: game == nil ? .leading : .center)
            watch
            if let overview = info.program.overview {
                Text(overview)
                    .navigatorFont(.synopsis)
                    .foregroundStyle(Palette.foreground)
            }
        }
    }

    // parity: browse.live-tv
    /// Plays the program, or what its channel has on now when it has not started.
    // the strong button under a game of tonight promises the game, and then something else plays. so that one is quiet
    // and the line under it says what is on.
    private var watch: some View {
        let isOn = info.program.isAiring(at: .now), station = info.channel.station
        let current = isOn ? nil : station.current.flatMap { $0.isAiring(at: .now) && $0.id != info.program.id ? $0 : nil }
        return VStack(spacing: Spacing.s) {
            Button {
                haptics.play(.impact)
                dismiss()
                // a game that is not on yet is still only a channel.
                playback.watch(isOn ? info.channel : station, lineup: info.lineup)
            } label: {
                PlayActionLabel(verb: !isOn ? "Watch what’s on now" : game == nil ? "Watch channel" : "Watch game")
                    .frame(maxWidth: .infinity)
            }
            // it starts playback, so it is the title page's Play pill.
            .pillButton(isOn ? .action : .secondary)
            .accessibilityIdentifier("live-info-watch")
            if let current {
                Text("\(current.name) is on \(station.name) until \(LiveTime.clock(current.end))")
                    .navigatorFont(.caption)
                    .monospacedDigit()
                    .foregroundStyle(Palette.glassMutedForeground)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    /// Two lines, as high as the logo for every program. The title has its
    /// own full width below, since beside the logo a long one left the space
    /// under it empty.
    private var airing: some View {
        // the line heights space the pair. the day is the description's size, not smaller than it.
        VStack(alignment: game == nil ? .leading : .center, spacing: 0) {
            Text(LiveTime.day(info.program.start))
                .navigatorFont(.bodyMedium)
            Text(LiveTime.range(info.program))
                .navigatorFont(.caption)
                .monospacedDigit()
                // quieter than the day, as the second line on a channel card.
                .foregroundStyle(Palette.glassMutedForeground)
        }
        .foregroundStyle(Palette.foreground)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
    }

    private var about: some View {
        let program = info.program
        return VStack(alignment: game == nil ? .leading : .center, spacing: Spacing.xs) {
            Text(info.channel.game?.title ?? program.name)
                .navigatorFont(.sheetHeading)
                .accessibilityAddTraits(.isHeader)
            if let game = info.channel.game {
                // the bar says how many they are.
                if game.isOnSeveral {
                    Text(game.channels.map(\.feedName), format: .list(type: .and)).navigatorFont(.bodyMedium).lineLimit(3)
                }
            } else if let episode = program.episodeTitle {
                Text(episode).navigatorFont(.bodyMedium)
            }
        }
        .foregroundStyle(Palette.foreground)
        .fixedSize(horizontal: false, vertical: true)
    }
}
#endif
