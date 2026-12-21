#if os(iOS)
import NavigatorKit
import SwiftUI

/// Every size in the guide, from the window width and the text size.
struct LiveGuideLayout: Equatable {
    let gutter: CGFloat
    /// The channel column.
    let tileWidth: CGFloat
    let rowHeight: CGFloat
    let pointsPerMinute: CGFloat

    /// Between rows and between programs.
    static let gap: CGFloat = Spacing.xs
    static let headerHeight: CGFloat = 32
    /// The line that marks the time now.
    static let nowWidth: CGFloat = 2

    init(metrics: LayoutMetrics, gutter: CGFloat, textLines: CGFloat) {
        self.gutter = gutter
        tileWidth = metrics.isRoomy ? 104 : 72
        // two lines of text with 12 above and below, and never under 60.
        rowHeight = max(60, (textLines + Spacing.xxl).rounded())
        // about an hour across a phone, and three or more across an ipad.
        pointsPerMinute = metrics.isRoomy ? 6 : 5
    }

    var pitch: CGFloat { rowHeight + Self.gap }
    var width: CGFloat { x(LiveGuideTimeline.length) }
    func x(_ seconds: TimeInterval) -> CGFloat { CGFloat(seconds / 60) * pointsPerMinute }
    func seconds(_ x: CGFloat) -> TimeInterval { Double(x / pointsPerMinute) * 60 }
}

/// Where the guide is scrolled sideways, apart from the guide's own state,
/// so the time header follows a drag without redrawing the rows.
@MainActor
@Observable
final class LiveGuideScroll {
    var x: CGFloat = 0
}

// the rows are placed by hand, not in a lazy stack. a row needs the channel
// column fixed and the programs scrolling sideways together, and a lazy stack
// inside a sideways scroll view builds all ten thousand rows at once. rows
// have one height, so the ones on screen follow from the scroll offset.
/// The guide: channels down the side, programs across.
struct LiveGuide: View {
    let store: LiveGuideStore
    let layout: LiveGuideLayout
    let bottomInset: CGFloat
    let refresh: () async -> Void
    let watch: (LiveChannel, [LiveChannel]) -> Void
    let showInfo: (LiveProgramInfo) -> Void

    @Environment(AppModel.self) private var app
    @Environment(AppSettings.self) private var settings
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var now = Date.now
    @State private var start = LiveGuideTimeline.start(for: .now)
    @State private var rows = 0..<16
    @State private var slots = 0..<8
    @State private var scroll = LiveGuideScroll()
    @State private var sideways = ScrollPosition(edge: .leading)
    @State private var viewport: CGFloat = 0

    var body: some View {
        let total = store.total ?? 0
        VStack(spacing: 0) {
            LiveGuideHeader(layout: layout, start: start, now: now, scroll: scroll) {
                withAnimation(reduceMotion ? nil : Motion.easeOut(0.35)) { sideways.scrollTo(x: 0) }
            }
            ScrollView {
                HStack(alignment: .top, spacing: Self.columnGap) {
                    channels(total: total)
                    ScrollView(.horizontal) {
                        programs(total: total)
                    }
                    .scrollPosition($sideways)
                    .scrollIndicators(.hidden)
                    .onScrollGeometryChange(for: CGFloat.self) { max(0, $0.contentOffset.x) } action: { _, x in
                        scroll.x = x
                    }
                    .onScrollGeometryChange(for: Range<Int>.self) { visibleSlots($0) } action: { _, slots in
                        self.slots = slots
                        load()
                    }
                }
                .padding(.leading, layout.gutter)
                .padding(.bottom, bottomInset)
            }
            .onScrollGeometryChange(for: Range<Int>.self) { visibleRows($0, total: total) } action: { _, rows in
                self.rows = rows
                load()
            }
            .refreshable { await refresh() }
            .accessibilityIdentifier("live-guide")
        }
        .onChange(of: store.total, initial: true) { load() }
        // the first channels after a jump arrive when no row has moved.
        .onChange(of: store.channel(at: rows.upperBound - 1) == nil) { prepareLogos(up: false) }
        // in steps, since a list of the next rows is not worth making for each one.
        .onChange(of: rows.lowerBound / 6) { old, new in prepareLogos(up: new < old) }
        .onChange(of: start) { load() }
        .task { await followTheClock() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { tick() }
        }
    }

    private static let columnGap = Spacing.s

    // MARK: Columns

    /// A place on screen that rows take turns in.
    private struct Place: Identifiable {
        let id: Int
        let index: Int
    }

    // a row that leaves one end becomes the next one at the other end. making
    // new views for each row took many times longer than a frame.
    private func places(total: Int) -> [Place] {
        let shown = rows.clamped(to: 0..<total)
        let count = max(1, rows.count)
        // in the order of the places, not of the rows, so none of them moves in the list.
        return shown.map { Place(id: $0 % count, index: $0) }.sorted { $0.id < $1.id }
    }

    private func channels(total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(places(total: total)) { place in
                LiveGuideChannel(store: store, index: place.index, layout: layout, watch: watch)
                    .equatable()
                    .offset(y: CGFloat(place.index) * layout.pitch)
                    .accessibilitySortPriority(Double(-place.index))
            }
        }
        .frame(width: layout.tileWidth, height: height(total), alignment: .topLeading)
    }

    private func programs(total: Int) -> some View {
        let shown = rows.clamped(to: 0..<total)
        return ZStack(alignment: .topLeading) {
            // the time now, between the rows on screen. each row draws its own
            // part under its words, loaded or not, so the line has no breaks
            // and never crosses a title.
            Rectangle()
                .fill(Palette.primary)
                .frame(width: LiveGuideLayout.nowWidth, height: CGFloat(shown.count) * layout.pitch)
                .offset(x: layout.x(now.timeIntervalSince(start)) - LiveGuideLayout.nowWidth / 2, y: CGFloat(shown.lowerBound) * layout.pitch)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            ForEach(places(total: total)) { place in
                LiveGuideRow(store: store, index: place.index, slots: slots, start: start, now: now, layout: layout, watch: watch, showInfo: showInfo)
                    .equatable()
                    .offset(y: CGFloat(place.index) * layout.pitch)
                    .accessibilitySortPriority(Double(-place.index))
            }
        }
        .frame(width: layout.width, height: height(total), alignment: .topLeading)
        .padding(.trailing, layout.gutter)
    }

    private func height(_ total: Int) -> CGFloat { max(0, CGFloat(total) * layout.pitch - LiveGuideLayout.gap) }

    // MARK: What is on screen

    /// The rows to draw: the visible ones and a few on each side. Always the
    /// same number, so each row has a place to take over.
    private func visibleRows(_ geometry: ScrollGeometry, total: Int) -> Range<Int> {
        guard total > 0 else { return 0..<0 }
        let spare = 3
        let count = min(total, Int((geometry.containerSize.height / layout.pitch).rounded(.up)) + 1 + spare * 2)
        let first = Int((geometry.visibleRect.minY / layout.pitch).rounded(.down)) - spare
        let lower = min(max(0, first), total - count)
        return lower..<lower + count
    }

    /// The visible half hours and one on each side.
    private func visibleSlots(_ geometry: ScrollGeometry) -> Range<Int> {
        let slot = layout.x(LiveGuideTimeline.slot)
        let count = Int((geometry.containerSize.width / slot).rounded(.up)) + 1
        let first = Int((max(0, geometry.contentOffset.x) / slot).rounded(.down))
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        return max(0, first - 1)..<max(1, min(last, first + count + 1))
    }

    private func load() {
        store.show(rows: rows,
                   from: start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot),
                   to: start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot))
    }

    /// Makes the logos of the rows a scroll reaches next: five screens the
    /// way it moves, and one the other way.
    private func prepareLogos(up: Bool) {
        let below = Array(rows.upperBound..<rows.upperBound + (up ? 12 : 60))
        let above = Array((rows.lowerBound - (up ? 60 : 12)..<rows.lowerBound).reversed())
        let near = up ? above + below : below + above
        LiveLogoTiles.shared.prepare(near.compactMap { store.channel(at: $0) }, source: settings.channelLogoSource, service: app.service)
    }

    // MARK: Clock

    private func followTheClock() async {
        while !Task.isCancelled {
            let toMinute = 60 - Date.now.timeIntervalSince1970.truncatingRemainder(dividingBy: 60)
            guard (try? await Task.sleep(for: .seconds(toMinute))) != nil else { return }
            tick()
        }
    }

    private func tick() {
        now = .now
        let next = LiveGuideTimeline.start(for: now)
        // the guide moves on by a half hour only at rest at its start: a
        // viewer reading tonight's programs must not have them slide away.
        if next != start, scroll.x < 1 || now.timeIntervalSince(start) > LiveGuideTimeline.chunk { start = next }
    }
}

/// The half hours over the programs, and the day at the leading edge. Away
/// from now, the day becomes the way back.
private struct LiveGuideHeader: View {
    let layout: LiveGuideLayout
    let start: Date
    let now: Date
    let scroll: LiveGuideScroll
    let returnToNow: () -> Void

    @Environment(HapticsService.self) private var haptics

    var body: some View {
        let away = scroll.x > layout.x(LiveGuideTimeline.slot)
        HStack(spacing: Spacing.s) {
            Group {
                if away {
                    Button {
                        haptics.play(.selection)
                        returnToNow()
                    } label: {
                        HStack(spacing: Spacing.xxs) {
                            LucideIcon(.chevronLeft, size: 14, strokeWidth: 2.5)
                            Text("Now")
                        }
                        .navigatorFont(TypeRole.facts.face(.semibold))
                        .foregroundStyle(Palette.primary)
                        // the row is 32 tall; the touch area reaches past it.
                        .frame(width: layout.tileWidth, height: LiveGuideLayout.headerHeight, alignment: .leading)
                        .contentShape(Rectangle().inset(by: -8))
                    }
                    .cardButton()
                    .accessibilityLabel("Back to now")
                    .accessibilityIdentifier("live-guide-now")
                } else {
                    Text("Today")
                        .navigatorFont(TypeRole.facts.face(.semibold))
                        .foregroundStyle(Palette.foreground)
                        .frame(width: layout.tileWidth, alignment: .leading)
                        .accessibilityAddTraits(.isHeader)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            Color.clear
                .frame(maxWidth: .infinity)
                .frame(height: LiveGuideLayout.headerHeight)
                .overlay(alignment: .leading) { times }
                .clipped()
        }
        .padding(.leading, layout.gutter)
        .background(Palette.background)
        .overlay(alignment: .bottom) { Palette.border.frame(height: 1).opacity(0.6) }
        .padding(.bottom, LiveGuideLayout.gap)
    }

    private var times: some View {
        let slot = layout.x(LiveGuideTimeline.slot)
        let first = max(0, Int(scroll.x / slot))
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        return ZStack(alignment: .leading) {
            // enough labels for the widest ipad.
            ForEach(first..<max(first, min(last, first + 12)), id: \.self) { index in
                let time = start.addingTimeInterval(Double(index) * LiveGuideTimeline.slot)
                Text(label(time))
                    .navigatorFont(.facts)
                    .monospacedDigit()
                    .foregroundStyle(Palette.mutedForeground)
                    .lineLimit(1)
                    .fixedSize()
                    .offset(x: CGFloat(index) * slot - scroll.x)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// The first label of a new day names it, so 12:30 AM is not read as today's.
    private func label(_ time: Date) -> String {
        let clock = LiveTime.clock(time)
        return Calendar.current.isDate(time, inSameDayAs: now) ? clock : "\(LiveTime.day(time)) \(clock)"
    }
}

/// A channel at the leading edge of its row. A tap watches it.
private struct LiveGuideChannel: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    let layout: LiveGuideLayout
    let watch: (LiveChannel, [LiveChannel]) -> Void

    nonisolated static func == (lhs: LiveGuideChannel, rhs: LiveGuideChannel) -> Bool {
        lhs.store === rhs.store && lhs.index == rhs.index && lhs.layout == rhs.layout
    }

    var body: some View {
        if let channel = store.channel(at: index) {
            Button {
                watch(channel, store.lineup(around: index))
            } label: {
                LiveChannelLogo(channel: channel, size: CGSize(width: layout.tileWidth, height: layout.rowHeight))
            }
            .cardButton()
            .liveChannelMenu(channel, lineup: { store.lineup(around: index) })
            .accessibilityLabel([channel.name, channel.number.map { "channel \($0)" }, channel.isFavorite ? "favorite" : nil]
                .compactMap { $0 }.joined(separator: ", "))
            .accessibilityHint("Watch channel")
            .accessibilityIdentifier("live-channel-\(channel.id)")
        } else {
            LiveGuideSkeleton(width: layout.tileWidth, height: layout.rowHeight)
        }
    }
}

/// One channel's programs. Equatable, and it reads the store itself, so a
/// scroll redraws only the rows that change.
private struct LiveGuideRow: View, Equatable {
    let store: LiveGuideStore
    let index: Int
    /// The half hours to draw.
    let slots: Range<Int>
    let start: Date
    let now: Date
    let layout: LiveGuideLayout
    let watchChannel: (LiveChannel, [LiveChannel]) -> Void
    let showProgram: (LiveProgramInfo) -> Void

    init(store: LiveGuideStore, index: Int, slots: Range<Int>, start: Date, now: Date, layout: LiveGuideLayout,
         watch: @escaping (LiveChannel, [LiveChannel]) -> Void, showInfo: @escaping (LiveProgramInfo) -> Void) {
        self.store = store
        self.index = index
        self.slots = slots
        self.start = start
        self.now = now
        self.layout = layout
        watchChannel = watch
        showProgram = showInfo
    }

    nonisolated static func == (lhs: LiveGuideRow, rhs: LiveGuideRow) -> Bool {
        lhs.store === rhs.store && lhs.index == rhs.index && lhs.slots == rhs.slots && lhs.start == rhs.start && lhs.now == rhs.now && lhs.layout == rhs.layout
    }

    private struct Cell: Identifiable {
        let id: Int
        let block: LiveGuideBlock
    }

    /// The programs on screen, by their place in the row, so the next channel
    /// to take the row reuses the cells.
    private func cells(_ channel: LiveChannel) -> [Cell] {
        let from = start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot)
        let to = start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot)
        return store.blocks(for: channel, from: start, to: start.addingTimeInterval(LiveGuideTimeline.length))
            .filter { $0.end > from && $0.start < to }
            .enumerated().map { Cell(id: $0.offset, block: $0.element) }
    }

    var body: some View {
        if let channel = store.channel(at: index) {
            ZStack(alignment: .topLeading) {
                ForEach(cells(channel)) { cell in
                    let width = layout.x(cell.block.end.timeIntervalSince(cell.block.start)) - LiveGuideLayout.gap
                    self.cell(cell.block, channel: channel, width: max(2, width))
                        .offset(x: layout.x(cell.block.start.timeIntervalSince(start)))
                }
            }
            .frame(width: layout.width, height: layout.rowHeight, alignment: .topLeading)
        } else {
            LiveGuideSkeleton(width: layout.width, height: layout.rowHeight, nowX: layout.x(now.timeIntervalSince(start)))
        }
    }

    @ViewBuilder private func cell(_ block: LiveGuideBlock, channel: LiveChannel, width: CGFloat) -> some View {
        switch block.content {
        // a row that waits for its schedule already names its channel, on
        // the same cell, so the program lands in place.
        case .loading where !(block.start <= now && now < block.end):
            Color.clear
                .frame(width: width, height: layout.rowHeight)
                .background(Palette.muted, in: RoundedRectangle(cornerRadius: min(Radius.large, width / 2), style: .continuous))
                .accessibilityHidden(true)
        case .loading, .unknown, .program:
            let airing = block.start <= now && now < block.end
            let program = block.program
            let lineup = { store.lineup(around: index) }
            let showInfo = { (program: LiveProgram) in showProgram(LiveProgramInfo(channel: channel, program: program, lineup: lineup())) }
            Button {
                if let program, !airing { showInfo(program) } else { watchChannel(channel, lineup()) }
            } label: {
                label(block, channel: channel, airing: airing, width: width)
            }
            .cardButton(scale: Motion.episodePressScale)
            .liveChannelMenu(channel, lineup: lineup, showInfo: program.map { program in { showInfo(program) } })
            .accessibilityLabel(spoken(block, channel: channel, airing: airing))
            .accessibilityHint(program != nil && !airing ? "Show program info" : "Watch channel")
            .accessibilityIdentifier(program.map { "live-program-\($0.id)" } ?? "live-row-\(channel.id)")
        }
    }

    private func label(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool, width: CGFloat) -> some View {
        let inset = min(Spacing.m, width / 6)
        let shape = RoundedRectangle(cornerRadius: min(Radius.large, width / 2), style: .continuous)
        return ZStack(alignment: .leading) {
            Palette.muted
            if airing {
                let aired = max(0, min(width, layout.x(now.timeIntervalSince(block.start))))
                if block.program != nil { Palette.foreground.opacity(0.07).frame(width: aired) }
                Palette.primary
                    .frame(width: LiveGuideLayout.nowWidth)
                    .offset(x: aired - LiveGuideLayout.nowWidth / 2)
            }
            // under 20 minutes there is no room for a word; the cell still opens the program.
            if width > 48 {
                VStack(alignment: .leading, spacing: Spacing.xxs) {
                    Text(title(block, channel: channel))
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(airing ? Palette.foreground : Palette.mutedForeground)
                    Text(detail(block, channel: channel, airing: airing))
                        .navigatorFont(.cardSubtitle)
                        .monospacedDigit()
                        .foregroundStyle(Palette.mutedForeground)
                }
                .lineLimit(1)
                .frame(width: width - inset * 2, alignment: .leading)
                // a long program's name stays in view while its cell scrolls past the edge.
                .visualEffect { [width] content, proxy in
                    let hidden = -proxy.frame(in: .scrollView(axis: .horizontal)).minX
                    return content.offset(x: min(max(0, hidden + inset), max(0, width - 120)))
                }
                .padding(.horizontal, inset)
            }
        }
        .frame(width: width, height: layout.rowHeight, alignment: .leading)
        .clipShape(shape)
        .contentShape(shape)
    }

    private func title(_ block: LiveGuideBlock, channel: LiveChannel) -> String {
        // with no schedule the row still says which channel it is.
        block.program?.name ?? (block.start <= now ? channel.name : "No information")
    }

    /// What is on now names its channel, since logos are often unclear;
    /// what comes later gives its time.
    private func detail(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> String {
        guard let program = block.program else {
            // a space keeps the name on its line until the schedule arrives.
            return block.content == .loading ? " " : block.start <= now ? "No schedule" : channel.name
        }
        return airing ? channel.name : LiveTime.clock(program.start)
    }

    private func spoken(_ block: LiveGuideBlock, channel: LiveChannel, airing: Bool) -> String {
        guard let program = block.program else { return block.content == .loading ? channel.name : "\(channel.name), no schedule" }
        return "\(program.name), \(channel.name), \(airing ? "on now, " : "")\(LiveTime.day(program.start)) \(LiveTime.range(program))"
    }
}

struct LiveGuideSkeleton: View {
    let width: CGFloat
    let height: CGFloat
    /// Where the time now crosses it, so the line does not stop at a row that loads.
    var nowX: CGFloat?

    var body: some View {
        RoundedRectangle(cornerRadius: Radius.large, style: .continuous)
            .fill(Palette.skeleton)
            .overlay(alignment: .leading) {
                if let nowX {
                    Palette.primary
                        .frame(width: LiveGuideLayout.nowWidth)
                        .offset(x: nowX - LiveGuideLayout.nowWidth / 2)
                }
            }
            .frame(width: width, height: height)
            .accessibilityHidden(true)
    }
}
#endif
