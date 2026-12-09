import XCTest

/// Layout checks that need the system window chrome. Run on an iPad simulator
/// with Settings > Multitasking & Gestures set to Windowed Apps or Stage
/// Manager, while recording video, then inspect the frames.
final class WindowResizeUITests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    /// Drags the window's bottom-trailing resize grabber inward, holds, then
    /// drags it back. Asserts that Home is still laid out at each size.
    @MainActor
    func testHomeFollowsWindowResize() throws {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.descendants(matching: .any)["home-hero"].waitForExistence(timeout: 30), "Sign in first; this test starts on Home.")
        sleep(2)

        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let full = app.windows.firstMatch.frame
        print("window before:", full)

        // The grabber sits in the window's bottom-trailing corner.
        let origin = springboard.coordinate(withNormalizedOffset: .zero)
        let grabber = origin.withOffset(CGVector(dx: full.maxX - 8, dy: full.maxY - 8))
        let smaller = origin.withOffset(CGVector(dx: full.minX + full.width * 0.6, dy: full.minY + full.height * 0.7))
        grabber.press(forDuration: 0.8, thenDragTo: smaller, withVelocity: .slow, thenHoldForDuration: 0.5)
        sleep(2)
        let small = app.windows.firstMatch.frame
        print("window after shrink:", small)
        XCTAssertLessThan(small.width, full.width - 100, "The window did not shrink.")
        XCTAssertTrue(app.descendants(matching: .any)["home-hero"].exists)

        let smallGrabber = origin.withOffset(CGVector(dx: small.maxX - 8, dy: small.maxY - 8))
        let back = origin.withOffset(CGVector(dx: full.maxX - 2, dy: full.maxY - 2))
        smallGrabber.press(forDuration: 0.8, thenDragTo: back, withVelocity: .slow, thenHoldForDuration: 0.5)
        sleep(2)
        print("window after grow:", app.windows.firstMatch.frame)
        XCTAssertTrue(app.descendants(matching: .any)["home-hero"].exists)
    }
}
