import Foundation
import Get
import JellyfinAPI
@testable import NavigatorKit
import Testing

struct TitleItemLoaderTests {
    /// Counts what the loader asks for, and answers with a row per known ID.
    private actor Server {
        private(set) var lists: [[String]] = []
        private(set) var singles: [String] = []
        private var failures: [any Error] = []
        var missing: Set<String> = []

        func fail(with error: any Error) { failures.append(error) }
        func hide(_ id: String) { missing.insert(id) }

        func list(_ ids: [String]) async throws -> [BaseItemDto] {
            lists.append(ids)
            // long enough that everything asked for at once overlaps.
            try await Task.sleep(for: .milliseconds(30))
            if !failures.isEmpty { throw failures.removeFirst() }
            return ids.filter { !missing.contains($0) }.map { BaseItemDto(id: $0, name: "list \(lists.count)") }
        }

        func single(_ id: String) -> BaseItemDto {
            singles.append(id)
            return BaseItemDto(id: id, name: "single")
        }
    }

    private func load(_ id: String, _ loader: TitleItemLoader, _ server: Server, now: Date = .now) async throws -> BaseItemDto {
        try await loader.item(id, list: { try await server.list($0) }, single: { await server.single($0) }, now: now)
    }

    @Test func cardsOnScreenTogetherShareOneRequestWithThePageThatOpens() async throws {
        let server = Server()
        let loader = TitleItemLoader()
        let ids = (0..<30).map { "id\($0)" }
        await loader.prepare(ids + ["id0"], list: { try await server.list($0) })
        // the page opens while its card's request is on its way.
        let page = try await load("id3", loader, server)
        #expect(page.id == "id3")
        _ = try await load("id29", loader, server)
        let lists = await server.lists
        #expect(lists.map(\.count).sorted() == [6, 24])
        #expect(await server.singles.isEmpty)
    }

    @Test func aLoadedTitleIsReusedUntilItIsOldOrTheUserChangesIt() async throws {
        let server = Server()
        let loader = TitleItemLoader()
        _ = try await load("a", loader, server)
        // the answer is stored just after its first reader gets it.
        try await Task.sleep(for: .milliseconds(20))
        _ = try await load("a", loader, server)
        #expect(await server.lists.count == 1)
        _ = try await load("a", loader, server, now: .now + TitleItemLoader.lifetime + 1)
        #expect(await server.lists.count == 2)
        await loader.clear()
        _ = try await load("a", loader, server)
        #expect(await server.lists.count == 3)
    }

    @Test func anAnswerFromBeforeAChangeIsNotKept() async throws {
        let server = Server()
        let loader = TitleItemLoader()
        await loader.prepare(["a"], list: { try await server.list($0) })
        await loader.clear()
        try await Task.sleep(for: .milliseconds(80))
        _ = try await load("a", loader, server)
        #expect(await server.lists.count == 2)
    }

    @Test func aTitleTheListLeavesOutOrRefusesStillLoads() async throws {
        let server = Server()
        let loader = TitleItemLoader()
        await server.hide("hidden")
        #expect(try await load("hidden", loader, server).name == "single")
        await server.fail(with: APIError.unacceptableStatusCode(400))
        #expect(try await load("refused", loader, server).name == "single")
        #expect(await server.singles == ["hidden", "refused"])
    }

    @Test func aFailedBatchDoesNotFailThePage() async throws {
        let server = Server()
        let loader = TitleItemLoader()
        await server.fail(with: URLError(.timedOut))
        await loader.prepare(["a", "b"], list: { try await server.list($0) })
        #expect(try await load("a", loader, server).id == "a")
        #expect(await server.lists == [["a", "b"], ["a"]])
        // with no batch to blame, the error reaches the page.
        await server.fail(with: URLError(.notConnectedToInternet))
        await #expect(throws: URLError.self) { try await load("c", loader, server) }
        #expect(await server.singles.isEmpty)
    }

    @Test func aServerThatIgnoresTheIDsDoesNotFillThePageWithAnotherTitle() async throws {
        let loader = TitleItemLoader()
        let item = try await loader.item("wanted", list: { _ in [BaseItemDto(id: "other", name: "Other")] },
                                         single: { BaseItemDto(id: $0, name: "Wanted") })
        #expect(item.name == "Wanted")
    }

    @Test func dashesInAnIDDoNotHideItsRow() async throws {
        let loader = TitleItemLoader()
        let item = try await loader.item("AB-12", list: { _ in [BaseItemDto(id: "ab12", name: "Row")] },
                                         single: { BaseItemDto(id: $0, name: "single") })
        #expect(item.name == "Row")
    }
}
