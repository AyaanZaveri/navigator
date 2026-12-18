#if os(iOS)
// the library tab is iphone and ipad only; apple tv browses from home and search.
import NavigatorKit
import SwiftUI

/// The library tab's state for one user: their libraries, the selected one,
/// its saved sort, filters and view, the page store, the letter index for
/// the A to Z scrubber and the filter choices.
@MainActor
@Observable
final class LibraryBrowserModel {
    enum ViewsPhase: Equatable {
        case loading
        case loaded
        case failed
    }

    let source: any LibraryBrowseSource
    let userID: String
    let store: LibraryPageStore

    private(set) var views: [LibraryView] = []
    private(set) var viewsPhase = ViewsPhase.loading
    private(set) var selectedID: String?
    private(set) var preferences = LibraryPreferences.defaults
    /// Where each letter starts, for the current sort and filters. Nil
    /// until counted, and for any sort but title.
    private(set) var letters: LibraryLetterIndex?
    private(set) var filterOptions: LibraryFilterOptions?
    private(set) var filterOptionsFailed = false
    /// False on servers whose name bounds are wrong (10.11.0 to 10.11.2).
    /// true until the version is known: nearly every server supports them,
    /// so the loading grid already keeps the letter lane.
    private(set) var supportsNameBounds = true
    /// The first item on screen when scrolling last came to rest. Rotation
    /// and window resizing bring it back to the top.
    var anchorIndex = 0

    @ObservationIgnored private let preferenceStore = LibraryPreferencesStore()
    @ObservationIgnored private var lettersTask: Task<Void, Never>?
    @ObservationIgnored private var optionsTask: Task<Void, Never>?
    @ObservationIgnored private var queryTask: Task<Void, Never>?
    @ObservationIgnored private var debounce: Task<Void, Never>?

    init(source: any LibraryBrowseSource, userID: String) {
        self.source = source
        self.userID = userID
        store = LibraryPageStore { query, start, limit in try await source.libraryPage(query, startIndex: start, limit: limit) }
    }

    var selectedView: LibraryView? { views.first { $0.id == selectedID } }

    var query: LibraryQuery? {
        selectedID.map { LibraryQuery(libraryID: $0, preferences: preferences) }
    }

    /// The scrubber shows only for a title sort, once the letters are
    /// counted, on a server whose name bounds work.
    /// Whether the grid keeps a lane for the letter index. It does not wait
    /// for the letters, so the cells do not shift when they arrive.
    var reservesLetterLane: Bool {
        preferences.sort == .title && supportsNameBounds
    }

    var showsLetterIndex: Bool {
        preferences.sort == .title && supportsNameBounds && letters != nil && (store.total ?? 0) > 0
    }

    // MARK: Loading

    /// Loads the libraries and opens the saved one, or the first.
    func start() async {
        guard viewsPhase != .loaded || views.isEmpty else { return }
        viewsPhase = .loading
        async let version = try? source.libraryServerVersion()
        do {
            let found = try await source.libraryViews()
            supportsNameBounds = LibraryLetterIndex.supportsNameBounds(serverVersion: await version ?? nil)
            views = found
            viewsPhase = .loaded
            let saved = preferenceStore.selectedLibraryID(userID: userID)
            if let view = found.first(where: { $0.id == saved }) ?? found.first {
                select(view.id, remember: false)
            }
        } catch {
            guard !Task.isCancelled else { return }
            viewsPhase = .failed
        }
    }

    /// Opens a library with its saved choices.
    func select(_ id: String, remember: Bool = true) {
        guard id != selectedID || store.query == nil else { return }
        selectedID = id
        if remember { preferenceStore.setSelectedLibraryID(id, userID: userID) }
        preferences = preferenceStore.preferences(userID: userID, libraryID: id)
        filterOptions = nil
        filterOptionsFailed = false
        anchorIndex = 0
        apply(resultChanged: true)
        loadFilterOptions()
    }

    /// Pull to refresh: the pages, the letters and the filter choices again.
    func refresh() async {
        guard selectedID != nil else {
            await start()
            return
        }
        loadLetters()
        loadFilterOptions()
        await store.reload()
    }

    func retry() {
        if viewsPhase == .failed {
            Task { await start() }
        } else {
            Task { await store.retry() }
        }
    }

    // MARK: Choices

    func setSort(_ sort: LibrarySort) {
        change { $0.select(sort) }
    }

    func setOrder(_ order: LibrarySortOrder) {
        change { $0.order = order }
    }

    func setLayout(_ layout: LibraryLayout) {
        change { $0.layout = layout }
    }

    /// Filters apply as they change, after a short pause, so tapping several
    /// chips in a row runs one query.
    func setFilters(_ filters: LibraryFilters) {
        guard filters != preferences.filters else { return }
        preferences.filters = filters
        save()
        debounce?.cancel()
        debounce = Task {
            // long enough to cover a quick run of taps, short enough to feel live.
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            apply(resultChanged: true)
        }
    }

    func clearFilters() {
        debounce?.cancel()
        change { $0.filters = .none }
    }

    private func change(_ update: (inout LibraryPreferences) -> Void) {
        let before = query
        update(&preferences)
        guard query != before else { return }
        save()
        apply(resultChanged: before?.resultKey != query?.resultKey)
    }

    private func save() {
        guard let selectedID else { return }
        preferenceStore.save(preferences, userID: userID, libraryID: selectedID)
    }

    /// Runs the current query. A change to the matches or their order
    /// starts from the top and counts the letters again. A change of view
    /// alone keeps the count, the letters and the place, since only the art
    /// and cell sizes differ.
    private func apply(resultChanged: Bool) {
        guard let query else { return }
        guard resultChanged else {
            store.restyle(query)
            return
        }
        anchorIndex = 0
        loadLetters()
        queryTask?.cancel()
        queryTask = Task { await store.reset(query) }
    }

    private func loadLetters() {
        lettersTask?.cancel()
        letters = nil
        guard let query, query.sort == .title, supportsNameBounds else { return }
        lettersTask = Task {
            let index = try? await source.libraryLetterIndex(query)
            guard !Task.isCancelled, self.query?.resultKey == query.resultKey else { return }
            letters = index
        }
    }

    func loadFilterOptions() {
        guard let selectedID else { return }
        optionsTask?.cancel()
        filterOptionsFailed = false
        optionsTask = Task {
            do {
                let options = try await source.libraryFilterOptions(libraryID: selectedID)
                guard !Task.isCancelled, self.selectedID == selectedID else { return }
                filterOptions = options
                // a saved choice the library no longer has would hide every title.
                let kept = preferences.filters.keeping(options)
                if kept != preferences.filters {
                    preferences.filters = kept
                    save()
                    apply(resultChanged: true)
                }
            } catch {
                guard !Task.isCancelled, self.selectedID == selectedID else { return }
                filterOptionsFailed = true
            }
        }
    }
}
#endif
