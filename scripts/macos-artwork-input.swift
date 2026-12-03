// Post real mouse and pixel-wheel events into the isolated WKWebView fixture.
import AppKit
import CoreGraphics
import Foundation

guard CommandLine.arguments.count == 5,
      let pid = Int32(CommandLine.arguments[1]),
      let x = Double(CommandLine.arguments[3]),
      let y = Double(CommandLine.arguments[4]) else { exit(2) }

guard CGPreflightPostEventAccess() else {
    print("unavailable: event posting permission")
    exit(0)
}
let windows = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] ?? []
guard let window = windows.first(where: {
    ($0[kCGWindowOwnerPID as String] as? Int32) == pid && ($0[kCGWindowLayer as String] as? Int) == 0
}), let bounds = window[kCGWindowBounds as String] as? [String: Any],
      let rect = CGRect(dictionaryRepresentation: bounds as CFDictionary) else {
    print("unavailable: fixture window")
    exit(0)
}
let point = CGPoint(x: rect.minX + x, y: rect.minY + 28 + y)
let source = CGEventSource(stateID: .hidSystemState)
func mouse(_ type: CGEventType) {
    CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: point, mouseButton: .left)?.post(tap: .cghidEventTap)
}
func wheel(_ vertical: Int32, _ horizontal: Int32) {
    let event = CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 2, wheel1: vertical, wheel2: horizontal, wheel3: 0)
    event?.location = point
    event?.post(tap: .cghidEventTap)
}
mouse(.mouseMoved)
Thread.sleep(forTimeInterval: 0.10)
switch CommandLine.arguments[2] {
case "hover":
    break
case "press":
    for _ in 0..<3 {
        mouse(.leftMouseDown)
        Thread.sleep(forTimeInterval: 0.15)
        mouse(.leftMouseUp)
        Thread.sleep(forTimeInterval: 0.2)
    }
case "horizontal":
    for direction: Int32 in [-1, 1] {
        for _ in 0..<10 {
            wheel(0, 620 * direction)
            Thread.sleep(forTimeInterval: 0.025)
        }
        Thread.sleep(forTimeInterval: 0.15)
    }
case "vertical":
    for direction: Int32 in [-1, 1, -1, 1] {
        wheel(1500 * direction, 0)
        Thread.sleep(forTimeInterval: 0.15)
    }
case "up":
    for _ in 0..<14 {
        wheel(220, 0)
        Thread.sleep(forTimeInterval: 0.016)
    }
default: exit(2)
}
print("posted")
