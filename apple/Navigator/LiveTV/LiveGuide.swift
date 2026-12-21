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

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var now = Date.now
    @State private var start = LiveGuideTimeline.start(for: .now)
    @State private var rows = 0..<16
    /// The half hours to draw, a screen past each side of the one shown.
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
        .onChange(of: start) { load() }
        .task { await followTheClock() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { tick() }
        }
    }

    private static let columnGap = Spacing.s

    // MARK: Columns

    private func channels(total: Int) -> some View {
        ZStack(alignment: .topLeading) {
            ForEach(rows.clamped(to: 0..<total), id: \.self) { index in
                Group {
                    if let channel = store.channel(at: index) {
                        LiveGuideChannel(channel: channel, layout: layout,
                                         watch: { watch(channel, store.lineup(around: index)) },
                                         lineup: { store.lineup(around: index) })
                    } else {
                        LiveGuideSkeleton(width: layout.tileWidth, height: layout.rowHeight)
                    }
                }
                .offset(y: CGFloat(index) * layout.pitch)
            }
        }
        .frame(width: layout.tileWidth, height: height(total), alignment: .topLeading)
    }

    private func programs(total: Int) -> some View {
        let from = start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot)
        let to = start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot)
        let shown = rows.clamped(to: 0..<total)
        return ZStack(alignment: .topLeading) {
            // the time now, between the rows on screen. each current program
            // draws its own part under its words, so the line never crosses them.
            Rectangle()
                .fill(Palette.primary)
                .frame(width: LiveGuideLayout.nowWidth, height: CGFloat(shown.count) * layout.pitch)
                .offset(x: layout.x(now.timeIntervalSince(start)) - LiveGuideLayout.nowWidth / 2, y: CGFloat(shown.lowerBound) * layout.pitch)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            ForEach(shown, id: \.self) { index in
                Group {
                    if let channel = store.channel(at: index) {
                        LiveGuideRow(channel: channel,
                                     blocks: store.blocks(for: channel, from: start, to: start.addingTimeInterval(LiveGuideTimeline.length))
                                         .filter { $0.end > from && $0.start < to },
                                     start: start, now: now, layout: layout,
                                     watch: { watch(channel, store.lineup(around: index)) },
                                     lineup: { store.lineup(around: index) },
                                     showInfo: { showInfo(LiveProgramInfo(channel: channel, program: $0, lineup: store.lineup(around: index))) })
                            .equatable()
                    } else {
                        LiveGuideSkeleton(width: layout.x(LiveGuideTimeline.slot * 4), height: layout.rowHeight)
                    }
                }
                .offset(y: CGFloat(index) * layout.pitch)
            }
        }
        .frame(width: layout.width, height: height(total), alignment: .topLeading)
        .padding(.trailing, layout.gutter)
    }

    private func height(_ total: Int) -> CGFloat { max(0, CGFloat(total) * layout.pitch - LiveGuideLayout.gap) }

    // MARK: What is on screen

    /// The rows to draw: the visible ones and a few more, in steps of four,
    /// so a scroll does not rebuild the list at every row.
    private func visibleRows(_ geometry: ScrollGeometry, total: Int) -> Range<Int> {
        guard total > 0 else { return 0..<0 }
        let step = 4
        let first = Int((geometry.visibleRect.minY / layout.pitch).rounded(.down))
        let last = Int((geometry.visibleRect.maxY / layout.pitch).rounded(.up))
        let lower = min(total, max(0, (first / step - 1) * step))
        return lower..<max(lower, min(total, (last / step + 2) * step))
    }

    private func visibleSlots(_ geometry: ScrollGeometry) -> Range<Int> {
        let slot = layout.x(LiveGuideTimeline.slot)
        let screen = max(1, Int((geometry.containerSize.width / slot).rounded(.up)))
        let first = Int((max(0, geometry.contentOffset.x) / slot).rounded(.down)) / screen * screen
        let last = Int(LiveGuideTimeline.length / LiveGuideTimeline.slot)
        let lower = min(last, max(0, first - screen))
        return lower..<min(last, first + screen * 3)
    }

    private func load() {
        store.show(rows: rows,
                   from: start.addingTimeInterval(Double(slots.lowerBound) * LiveGuideTimeline.slot),
                   to: start.addingTimeInterval(Double(slots.upperBound) * LiveGuideTimeline.slot))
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
private struct LiveGuideChannel: View {
    let channel: LiveChannel
    let layout: LiveGuideLayout
    let watch: () -> Void
    let lineup: () -> [LiveChannel]

    var body: some View {
        Button(action: watch) {
            LiveChannelLogo(channel: channel, size: CGSize(width: layout.tileWidth, height: layout.rowHeight))
        }
        .cardButton()
        .liveChannelMenu(channel, lineup: lineup)
        .accessibilityLabel([channel.name, channel.number.map { "channel \($0)" }, channel.isFavorite ? "favorite" : nil]
            .compactMap { $0 }.joined(separator: ", "))
        .accessibilityHint("Watch channel")
        .accessibilityIdentifier("live-channel-\(channel.id)")
    }
}

/// One channel's programs. Equatable, so a schedule that arrives for one
/// channel redraws only its row.
private struct LiveGuideRow: View, Equatable {
    let channel: LiveChannel
    let blocks: [LiveGuideBlock]
    let start: Date
    let now: Date
    let layout: LiveGuideLayout
    let watch: () -> Void
    let lineup: () -> [LiveChannel]
    let showInfo: (LiveProgram) -> Void

    nonisolated static func == (lhs: LiveGuideRow, rhs: LiveGuideRow) -> Bool {
        lhs.channel == rhs.channel && lhs.blocks == rhs.blocks && lhs.start == rhs.start && lhs.now == rhs.now && lhs.layout == rhs.layout
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            ForEach(blocks) { block in
                let width = layout.x(block.end.timeIntervalSince(block.start)) - LiveGuideLayout.gap
                cell(block, width: max(2, width))
                    .offset(x: layout.x(block.start.timeIntervalSince(start)))
            }
        }
        .frame(width: layout.width, height: layout.rowHeight, alignment: .topLeading)
    }

    @ViewBuilder private func cell(_ block: LiveGuideBlock, width: CGFloat) -> some View {
        switch block.content {
        case .loading:
            LiveGuideSkeleton(width: width, height: layout.rowHeight)
        case .unknown, .program:
            let airing = block.start <= now && now < block.end
            let program = block.program
            Button {
                if let program, !airing { showInfo(program) } else { watch() }
            } label: {
                label(block, airing: airing, width: width)
            }
            .cardButton(scale: Motion.episodePressScale)
            .liveChannelMenu(channel, lineup: lineup, showInfo: program.map { program in { showInfo(program) } })
            .accessibilityLabel(spoken(block, airing: airing))
            .accessibilityHint(program != nil && !airing ? "Show program info" : "Watch channel")
            .accessibilityIdentifier(program.map { "live-program-\($0.id)" } ?? "live-row-\(channel.id)")
        }
    }

    private func label(_ block: LiveGuideBlock, airing: Bool, width: CGFloat) -> some View {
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
                    Text(title(block))
                        .navigatorFont(.cardTitle)
                        .foregroundStyle(airing ? Palette.foreground : Palette.mutedForeground)
                    Text(detail(block, airing: airing))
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

    private func title(_ block: LiveGuideBlock) -> String {
        // with no schedule the row still says which channel it is.
        block.program?.name ?? (block.start <= now ? channel.name : "No information")
    }

    /// What is on now names its channel, since logos are often unclear;
    /// what comes later gives its time.
    private func detail(_ block: LiveGuideBlock, airing: Bool) -> String {
        guard let program = block.program else { return block.start <= now ? "No schedule" : channel.name }
        return airing ? channel.name : LiveTime.clock(program.start)
    }

    private func spoken(_ block: LiveGuideBlock, airing: Bool) -> String {
        guard let program = block.program else { return "\(channel.name), no schedule" }
        return "\(program.name), \(channel.name), \(airing ? "on now, " : "")\(LiveTime.day(program.start)) \(LiveTime.range(program))"
    }
}

struct LiveGuideSkeleton: View {
    let width: CGFloat
    let height: CGFloat

    var body: some View {
        RoundedRectangle(cornerRadius: Radius.large, style: .continuous)
            .fill(Palette.skeleton)
            .frame(width: width, height: height)
            .accessibilityHidden(true)
    }
}
#endif
