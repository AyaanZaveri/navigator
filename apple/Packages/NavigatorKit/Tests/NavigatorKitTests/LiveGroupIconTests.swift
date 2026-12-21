import Foundation
@testable import NavigatorKit
import Testing

struct LiveGroupIconTests {
    @Test(arguments: [
        ("USA SPORTS", "us"), ("US PARAMOUNT+", "us"), ("CA TSN+ EVENTS", "ca"), ("CANADA FRENCH", "ca"), ("UK SKY NETWORK", "gb"),
        ("ESPAÑA", "es"), ("LA LIGA ESPAÑOLA MOVISTAR⚽", "es"), ("BRASIL", "br"), ("REPUBLICA DOMINICANA", "do"), ("FILIPINO", "ph"),
        ("PERU DEPORTES EXCLUSIVO", "pe"), ("CUBA/MIAMI", "cu"), ("CARIBBEAN / CURACAO AMP", "cw"), ("Scottish SPFL", "gb-sct"),
        ("GR | SPORTS", "gr"), ("IT: CINEMA", "it"), ("English Canada", "ca"), ("DAZN CANADA & UK", "ca"),
    ])
    func aGroupThatNamesACountryHasItsFlag(name: String, code: String) {
        #expect(LiveGroupIcon(.named(name)) == .flag(code))
    }

    @Test(arguments: [
        ("NETWORK TV", Lucide.tv), ("SPORTSNET+", .trophy), ("SEC+ / ACC extra", .trophy), ("NCAAF", .trophy), ("LAT DEPORTES", .trophy),
        ("PREMIUM MOVIE CHANNELS", .clapperboard), ("24/7 KIDS", .toyBrick), ("24/7 | A-D", .repeat), ("24/7 CHRISTMAS", .treePine),
        ("LAT NOTICIAS", .newspaper), ("LOCALS", .radioTower), ("PPV - EVENTS", .ticket), ("UHD/4K", .ultraHd), ("4K CHANNELS", .ultraHd), ("VIP", .crown), ("LATINO", .globe),
        ("FOR ADULTS", .lock), ("RELIGION", .church), ("IT CROWD", .tv), ("NO LIMITS", .tv), ("", .tv),
    ])
    func anyOtherGroupHasAnIconForItsSubject(name: String, icon: Lucide) {
        #expect(LiveGroupIcon(.named(name)) == .symbol(icon))
    }

    @Test func theFixedGroupsHaveTheirOwn() {
        #expect(LiveGroupIcon(.all) == .symbol(.layoutGrid))
        #expect(LiveGroupIcon(.favorites) == .symbol(.star))
    }

    /// A flag without a picture would leave an empty circle in the list.
    @Test func everyFlagIsInTheApp() {
        let assets = URL(filePath: #filePath).deletingLastPathComponent().appending(path: "../../../../Navigator/Assets.xcassets/Flags").standardizedFileURL
        for code in LiveGroupIcon.flags {
            #expect(FileManager.default.fileExists(atPath: assets.appending(path: "flag-\(code).imageset/flag-\(code).svg").path), "\(code)")
        }
    }
}
