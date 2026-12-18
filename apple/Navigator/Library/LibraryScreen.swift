#if os(iOS)
// the library tab is iphone and ipad only; apple tv browses from home and search.
import NavigatorKit
import SwiftUI

// parity: browse.library-grid
/// The Library tab: the user's movie and show libraries as a grid they can
/// sort, filter and jump through by letter. Signed out, it offers sign-in.
struct LibraryScreen: View {
    @Environment(AppModel.self) private var app
    @Environment(\.horizontalSizeClass) private var sizeClass

    @State private var model: LibraryBrowserModel?
    /// The source the model was made for.
    @State private var modelKey: String?
    @State private var showsSignIn = false

    var body: some View {
        Group {
            if let model {
                LibraryBrowser(model: model)
                    .id(ObjectIdentifier(model))
            } else {
                signedOut
            }
        }
        // the title on the bar buttons' line, as on Downloads.
        .tabRootTitle("Library")
        .task(id: sourceKey) { makeModel() }
        .sheet(isPresented: $showsSignIn) {
            #if os(iOS)
            // as Home presents it: a dialog on wide windows, a drawer on phones.
            SignInView(presentation: sizeClass == .regular ? .dialog : .sheet)
            #else
            SignInView()
            #endif
        }
        .onChange(of: app.service != nil) { _, signedIn in
            if signedIn { showsSignIn = false }
        }
        .accessibilityIdentifier("library")
    }

    /// A new user or server gets a new model, so nothing from the last
    /// account shows for a frame.
    private var sourceKey: String {
        #if DEBUG
        if let count = LibraryFakeSource.requestedCount { return "fake-\(count)" }
        #endif
        guard let session = app.service?.session else { return "signed-out" }
        return "\(session.server.absoluteString)|\(session.userID)|\(session.accessToken)"
    }

    private func makeModel() {
        // the task runs again whenever the tab root reappears, as after
        // Settings closes; the same source keeps its model and its place.
        guard modelKey != sourceKey else { return }
        modelKey = sourceKey
        #if DEBUG
        if let count = LibraryFakeSource.requestedCount {
            model = LibraryBrowserModel(source: LibraryFakeSource(count: count), userID: "fake", server: "fake")
            return
        }
        #endif
        guard let service = app.service else {
            model = nil
            return
        }
        model = LibraryBrowserModel(source: service, userID: service.session.userID, server: service.session.server.absoluteString)
    }

    private var signedOut: some View {
        ContentUnavailableView {
            Label {
                Text("Browse your library")
            } icon: {
                LucideIcon(.clapperboard, size: 40)
            }
        } description: {
            Text("Sign in to Jellyfin to see your movies and shows, sorted and filtered your way.")
        } actions: {
            Button("Sign in") { showsSignIn = true }
                .pillButton(.secondary)
                .accessibilityIdentifier("library-sign-in")
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Palette.background)
        .toolbar { AccountToolbarItem() }
    }
}

/// One user's libraries: the chip row, the count, the grid and its
/// states, and the view options in the bar.
private struct LibraryBrowser: View {
    let model: LibraryBrowserModel

    @Environment(AppModel.self) private var app
    @Environment(AppRouter.self) private var router
    @Environment(HapticsService.self) private var haptics
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.displayScale) private var displayScale
    @ScaledMetric(relativeTo: .subheadline) private var titleLine: CGFloat = 20
    @ScaledMetric(relativeTo: .caption) private var detailLine: CGFloat = 16

    @State private var showsFilters = false

    var body: some View {
        GeometryReader { proxy in
            let layout = LibraryGridLayout(
                kind: model.preferences.layout,
                metrics: LayoutMetrics(size: proxy.size),
                textScale: dynamicTypeSize.isAccessibilitySize ? 1.5 : 1,
                titleLine: titleLine, detailLine: detailLine,
                letterLane: model.reservesLetterLane ? LibraryLetterScrubber.lane : 0
            )
            LibraryGrid(model: model, layout: layout, viewportHeight: proxy.size.height,
                        imagePixels: CGFloat(layout.artPixelWidth(scale: displayScale)),
                        maxPixel: max(layout.art.width, layout.art.height) * displayScale,
                        open: open)
        }
        .background(Palette.background)
        .task { await model.start() }
        .toolbar {
            if model.selectedID != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    LibraryViewOptions(model: model, showsFilters: $showsFilters)
                }
                if #available(iOS 26, *) {
                    // its own glass circle, apart from the avatar's.
                    ToolbarSpacer(.fixed, placement: .topBarTrailing)
                }
            }
            AccountToolbarItem()
        }
        .sheet(isPresented: $showsFilters) {
            LibraryFiltersSheet(model: model)
        }
    }

    private func open(_ item: LibraryGridItem) {
        haptics.play(.selection)
        let entry = model.source.catalogEntry(for: item, libraryArtwork: app.metadataSettings.client.usesLibraryMetadata)
        router.open(.catalogTitle(entry), zoomSourceID: LibraryCell.zoomID(item), artwork: .catalog(entry.title))
    }
}

/// The view options button: sort, order, view and filters in a native
/// menu, with a dot while filters are on.
private struct LibraryViewOptions: View {
    let model: LibraryBrowserModel
    @Binding var showsFilters: Bool

    @Environment(HapticsService.self) private var haptics

    var body: some View {
        let preferences = model.preferences
        Menu {
            // a submenu, so the whole menu fits a phone without scrolling to
            // reach filters. it shows the current sort under its name.
            Picker(selection: Binding(get: { preferences.sort }, set: { choose { model.setSort($0) }($0) })) {
                ForEach(LibrarySort.allCases, id: \.self) { sort in
                    Text(sort.label).tag(sort)
                }
            } label: {
                // the second line shows the current sort, as system menus do.
                Label {
                    Text("Sort by")
                    Text(preferences.sort.label)
                } icon: {
                    Image(systemName: "arrow.up.arrow.down")
                }
            }
            .pickerStyle(.menu)
            Picker("Order", selection: Binding(get: { preferences.order }, set: { choose { model.setOrder($0) }($0) })) {
                ForEach(preferences.sort.orders, id: \.self) { order in
                    Text(preferences.sort.orderLabel(order)).tag(order)
                }
            }
            .pickerStyle(.inline)
            Picker("View", selection: Binding(get: { preferences.layout }, set: { choose { model.setLayout($0) }($0) })) {
                ForEach(LibraryLayout.allCases, id: \.self) { layout in
                    Label(layout.label, systemImage: Self.symbol(layout)).tag(layout)
                }
            }
            .pickerStyle(.inline)
            Section {
                Button {
                    showsFilters = true
                } label: {
                    Label("Filters…", systemImage: "line.3.horizontal.decrease")
                }
                .accessibilityIdentifier("library-open-filters")
                if preferences.filters.isActive {
                    Button {
                        haptics.play(.selection)
                        model.clearFilters()
                    } label: {
                        Label("Clear filters", systemImage: "xmark.circle")
                    }
                    .accessibilityIdentifier("library-clear-filters")
                }
            }
        } label: {
            // just the icon: the bar draws its own circular glass and runs the
            // menu's morph. the dot is an overlay, so it never changes the size.
            LucideIcon(.slidersHorizontal, size: 20)
                .foregroundStyle(Palette.foreground)
                .overlay(alignment: .topTrailing) {
                    if preferences.filters.isActive {
                        Circle()
                            .fill(Palette.primary)
                            .frame(width: 8, height: 8)
                            .offset(x: 3, y: -3)
                            .allowsHitTesting(false)
                    }
                }
        }
        .accessibilityLabel("View options")
        .accessibilityValue(preferences.filters.isActive
            ? "\(preferences.filters.activeCount) \(preferences.filters.activeCount == 1 ? "filter" : "filters") on" : "")
        .accessibilityIdentifier("library-view-options")
    }

    private func choose<Value>(_ apply: @escaping (Value) -> Void) -> (Value) -> Void {
        { value in
            haptics.play(.selection)
            apply(value)
        }
    }

    private static func symbol(_ layout: LibraryLayout) -> String {
        switch layout {
        case .posters: "square.grid.3x2"
        case .landscape: "rectangle.grid.1x2"
        case .list: "list.bullet"
        }
    }
}
#endif
