# Porting conventions: NavigatorKit to `:core`

Every agent and contributor who ports Swift from `apple/Packages/NavigatorKit` to `android/core` follows these rules. They keep files that different people port in parallel compatible, so the module compiles when the parts come together.

## Files and names

- One Kotlin file per Swift file, in package `app.navigator.core`, under `core/src/main/kotlin/app/navigator/core/`. Swift files in `Downloads/` go to `.../core/downloads/` but stay in package `app.navigator.core` (one flat package, like the Swift module).
- File names drop the `+`: `JellyfinService+Library.swift` becomes `JellyfinServiceLibrary.kt`.
- Keep every Swift type, property, function, parameter and case name. Other files call them by the Swift name.
- Nested Swift types stay nested: `StartupCache.Scope` stays `StartupCache.Scope`.
- Swift `extension JellyfinService { func x() }` in another file becomes a Kotlin extension function in the matching file (`suspend fun JellyfinService.x()`). If it needs private state, make that state `internal` on the class.
- Swift `public` becomes Kotlin public (the default). Swift `internal` (no modifier) becomes Kotlin `internal`. Swift `private` and `fileprivate` become `private`.
- Keep Swift doc comments as KDoc. Keep the short lowercase "why" comments.

## Types

| Swift | Kotlin |
| --- | --- |
| `struct` | `data class` with `val` properties only. Change a copy with `copy(...)`. Never use `var` in a data class. |
| `enum` without payloads | `enum class`. Entry names keep the Swift case name exactly, in camelCase (`MediaKind.movie`). |
| `enum: String` with raw values | `enum class X(val rawValue: String)` plus `@SerialName(raw)` on each entry, and `companion object { fun fromRawValue(raw: String): X? }`. |
| `enum` with associated values | `sealed interface X` with `data class` or `data object` variants. Variant names are the Swift case name with a capital first letter (`.available(itemID:)` becomes `X.Available(itemID)`). |
| `protocol` | `interface`. |
| `class` / `final class` | `class`. |
| `actor` | `class` whose state is guarded by a `kotlinx.coroutines.sync.Mutex`; its methods are `suspend`. |
| `@Observable` store | `class` that exposes each observed property as `val name: StateFlow<T>`, backed by a private `MutableStateFlow` named `_name`. Callers read `store.name.value`. |
| `@MainActor` | Drop it. |
| `Sendable`, `Hashable`, `Equatable`, `Identifiable` | Drop them; data classes give equality. Keep an `id` property where Swift has one. |
| `Codable` | `@Serializable`, with `@SerialName` where a JSON key differs from the property name. |
| `Optional` | Nullable type. |
| `[T]`, `[K: V]`, `Set<T>` | `List<T>`, `Map<K, V>`, `Set<T>` (read-only). |
| `Int` | `Int`. Use `Long` only for Jellyfin ticks (`...Ticks`) and byte counts. |
| `Double`, `TimeInterval`, `CGFloat` | `Double`. Time intervals stay in seconds. |
| `String` (URL text) and `URL` (web) | `String`. |
| `URL` (local file or folder) | `java.io.File`. |
| `Date` | `java.time.Instant`. |
| `Data` | `ByteArray`. |
| `UUID` | `String` in Navigator types. Convert at the Jellyfin SDK boundary. |
| `CGSize`, `CGPoint`, `CGRect` | `Size`, `Point`, `Rect` from `Foundation.kt`. |
| `CGPath` | `PathCommand` lists from `Foundation.kt`. |
| `Range` / `ClosedRange` of numbers | `ClosedFloatingPointRange<Double>` or `IntRange`. |

## Errors

- A Swift error enum becomes `sealed class Name(message: String) : Exception(message)`. Cases become `data object` or `class` subtypes. `errorDescription` becomes the exception message.
- `throws` needs no marker in Kotlin. `try?` becomes `runCatching { ... }.getOrNull()`. Never catch `CancellationException` without rethrowing it; use `runCatchingCancellable` from `Foundation.kt`.

## Concurrency

- `async` becomes `suspend`. `async let` and task groups become `coroutineScope { async { } }`.
- `Task.sleep` becomes `delay`. `Task.isCancelled` becomes `currentCoroutineContext().isActive` checks.
- `Synchronization.Mutex` or locks around non-suspending code become `synchronized` or `java.util.concurrent` atomics.
- Pass dispatchers in only when the Swift code hops actors on purpose. Otherwise use `Dispatchers.IO` for disk and network work.

## Network and JSON

- `URLSession` becomes an injected `okhttp3.OkHttpClient`. Keep the Swift parameter name (`session:` stays `session`). Default to `NavigatorHttp.default`.
- Send requests with `session.send(request)` from `Foundation.kt`. It suspends and supports cancellation.
- Parse JSON with `NavigatorJson` from `Foundation.kt` (it ignores unknown keys and accepts missing optional keys).
- Build URLs with `okhttp3.HttpUrl` so query encoding matches the Swift tests.

## Jellyfin

- `JellyfinAPI` (Swift SDK) becomes the Kotlin SDK `org.jellyfin.sdk` (`jellyfin-core` 1.9.4). Its generated models live in `org.jellyfin.sdk.model.api` and its endpoint APIs are extensions such as `api.itemsApi`.
- `JellyfinService` takes an `OkHttpClient` and builds the SDK client with `OkHttpFactory(base = session)`, so tests can stub every request.
- The Kotlin SDK uses `java.util.UUID` for ids. Navigator types keep `String` ids; convert with `org.jellyfin.sdk.model.serializer.toUUID()` and `UUID.toString().replace("-", "")` (`jellyfinId()` in `Foundation.kt`).

## Platform services

- Keychain: `SecureStore` interface in `KeychainStore.kt`. The app module supplies the Android Keystore version. Tests use `InMemorySecureStore`.
- Haptics, on-device models and anything else from UIKit, AVFoundation or FoundationModels: an interface in `core`, implemented in `app`.
- Bundle resources go in `core/src/main/resources/` and load with `NavigatorResources.text(name)`.
- CryptoKit SHA-256 becomes `sha256Hex()` in `Foundation.kt`.
- `os.Logger` calls are dropped unless they matter for behavior.

## Tests

- Each Swift test file has a Kotlin file with the same name in `core/src/test/kotlin/app/navigator/core/` and the same test names in backticks: ``@Test fun `card actions send the expected jellyfin requests`()``.
- Use JUnit 5 with `kotlin.test` assertions: `#expect(a == b)` becomes `assertEquals(b, a)`, `#require(x)` becomes `assertNotNull(x)`.
- Wrap suspending tests in `runTest { }`.
- Stub HTTP with `StubHttp` from the test sources. It plays the part of the Swift `URLProtocol` fixtures: route on host, path and query, return a status and a body.
- Copy fixture JSON from the Swift tests exactly.
- Live tests run only when `NAVIGATOR_LIVE_DEMO=1`, like the Swift tests. Use `assumeTrue(Live.enabled)`.
- Jellyfin ids in Swift fixtures (`"movie"`, `"show"`) are not UUIDs, and the Kotlin SDK parses ids as UUID. In Kotlin tests, write `jf("movie")` in both the fixture JSON and the assertions. Other ids (media source ids, TMDB and IMDb ids) stay as they are.
