import Foundation
import Get
import JellyfinAPI

/// Loads titles by ID for title pages, many at a time.
///
/// It uses the server's list request (`/Items?ids=`), not the one for a
/// single item. A single item also carries its media sources, and a server
/// that finds streams on demand (AIOStreams) looks up every stream first,
/// which takes 2 to 7 seconds. A title page does not use them. A list row
/// has everything else, and one request for 24 titles takes about as long
/// as one for a single title.
///
/// Requests for a title already on its way share it, so a page opened while
/// its card is being prefetched does not start over. A loaded title is
/// reused for `lifetime`. `clear` drops everything after a change to
/// watched state, progress or a favorite.
actor TitleItemLoader {
    typealias List = @Sendable (_ ids: [String]) async throws -> [BaseItemDto]
    typealias Single = @Sendable (_ id: String) async throws -> BaseItemDto

    static let batchSize = 24
    static let lifetime: TimeInterval = 60
    /// Rows with full credits are 10 to 30 KB each.
    static let limit = 160

    private struct Load {
        let id: UUID
        let task: Task<[String: BaseItemDto], Error>
    }

    private var ready: [String: (item: BaseItemDto, loadedAt: Date)] = [:]
    private var loads: [String: Load] = [:]
    private var generation = 0

    /// Starts loading titles whose cards came on screen together.
    func prepare(_ ids: [String], list: @escaping List, now: Date = .now) {
        var seen = Set<String>()
        let wanted = ids.filter { seen.insert(Self.key($0)).inserted && loads[Self.key($0)] == nil && fresh($0, now: now) == nil }
        for start in stride(from: 0, to: wanted.count, by: Self.batchSize) {
            _ = load(Array(wanted[start..<min(start + Self.batchSize, wanted.count)]), list: list)
        }
    }

    func item(_ id: String, list: @escaping List, single: Single, now: Date = .now) async throws -> BaseItemDto {
        if let item = fresh(id, now: now) { return item }
        let known = loads[Self.key(id)]
        do {
            if let item = try await (known ?? load([id], list: list)).task.value[Self.key(id)] { return item }
        } catch is APIError {
            // the server refused the list request; it may still serve the single item.
        } catch {
            try Task.checkCancellation()
            // the shared request failed, for example on a timeout. this title gets its own try.
            guard known != nil else { throw error }
            if let item = try? await load([id], list: list).task.value[Self.key(id)] { return item }
        }
        try Task.checkCancellation()
        return try await single(id)
    }

    /// Drops loaded titles and ignores the answers still on their way, which
    /// may describe the server before the change.
    func clear() {
        generation += 1
        ready = [:]
        loads = [:]
    }

    private func load(_ ids: [String], list: @escaping List) -> Load {
        let load = Load(id: UUID(), task: Task {
            let rows = try await list(ids)
            // a server that ignores `ids` answers with other titles, so only the asked ones count.
            let wanted = Set(ids.map(Self.key))
            return Dictionary(rows.compactMap { row in
                row.id.map(Self.key).flatMap { wanted.contains($0) ? ($0, row) : nil }
            }, uniquingKeysWith: { first, _ in first })
        })
        for id in ids { loads[Self.key(id)] = load }
        let started = generation
        Task {
            let items = (try? await load.task.value) ?? [:]
            finish(load, ids: ids, items: items, generation: started)
        }
        return load
    }

    private func finish(_ load: Load, ids: [String], items: [String: BaseItemDto], generation started: Int) {
        for id in ids.map(Self.key) where loads[id]?.id == load.id { loads[id] = nil }
        guard started == generation else { return }
        let now = Date.now
        for (key, item) in items { ready[key] = (item, now) }
        guard ready.count > Self.limit else { return }
        let oldest = ready.sorted { $0.value.loadedAt < $1.value.loadedAt }.prefix(ready.count - Self.limit)
        for (key, _) in oldest { ready[key] = nil }
    }

    private func fresh(_ id: String, now: Date) -> BaseItemDto? {
        guard let saved = ready[Self.key(id)], now.timeIntervalSince(saved.loadedAt) < Self.lifetime else { return nil }
        return saved.item
    }

    /// Jellyfin writes the same ID with and without dashes.
    private static func key(_ id: String) -> String {
        id.replacingOccurrences(of: "-", with: "").lowercased()
    }
}

extension JellyfinService {
    /// What a title page reads from a list row.
    static let titleFields: [ItemFields] = [
        .providerIDs, .genres, .overview, .people, .studios, .taglines, .chapters, .primaryImageAspectRatio,
    ]

    /// Asks for several titles' details with one request, ahead of
    /// `loadTitleDetails(id:)` or `loadItem(id:)` for each of them.
    public func prepareTitles(_ ids: [String]) async {
        guard !ids.isEmpty else { return }
        await titleItems.prepare(ids, list: listTitles)
    }

    func titleItem(id: String) async throws -> BaseItemDto {
        try await titleItems.item(id, list: listTitles) { [self] id in
            try await client.send(Paths.getItem(itemID: id, userID: session.userID)).value
        }
    }

    private var listTitles: TitleItemLoader.List {
        { [self] ids in
            var parameters = Paths.GetItemsParameters()
            parameters.userID = session.userID
            parameters.ids = ids
            parameters.fields = Self.titleFields
            parameters.enableUserData = true
            parameters.enableTotalRecordCount = false
            return try await client.send(Paths.getItems(parameters: parameters)).value.items ?? []
        }
    }
}
