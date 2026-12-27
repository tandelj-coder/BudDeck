import XCTest
@testable import BudsCore

/// Behaves like a CMF Buds Neo, answering the way BudsLink's notes describe.
final class FakeNothing {
    var s: NothingSession!, clock = 0.0, noise = 5, id: Int?
    var out: [[UInt8]] = [], seen: [(Int, [Int])] = []
    private var p = NothingParser()
    init(id: Int? = 0xB193, name: String? = "Jigar's CMF Buds Neo") {
        self.id = id
        s = NothingSession(send: { [unowned self] in receive($0) }, now: { [unowned self] in clock }, onState: { _ in }, name: name)
    }
    func reply(_ t: Int, _ seq: Int, _ d: [UInt8]) { out.append(Nothing.encode(t, seq, d)) }
    func receive(_ b: [UInt8]) {
        for f in p.feed(b) {
            let d = f.data.map(Int.init)
            seen.append((f.type, d))
            switch f.type {
            case Nothing.modelGet: if let id { reply(Nothing.modelRet, f.seq, [UInt8(id & 255), UInt8(id >> 8)]) }
            case Nothing.batteryGet: reply(Nothing.batteryRet, f.seq, [3, 2, 70, 3, 0xCB, 4, 50])
            case Nothing.noiseGet: reply(Nothing.noiseRet, f.seq, [1, UInt8(noise)])
            case Nothing.noiseSet: noise = d[1]; reply(0x700F, f.seq, []); reply(Nothing.noiseEvt, 0, [1, UInt8(noise)])
            case Nothing.bassGet: reply(Nothing.bassRet, f.seq, [1, 2])
            case Nothing.gestureGet: reply(Nothing.gestureRet, f.seq, [2, 2, 1, 2, 2, 3, 1, 2, 9])
            default: reply(0x7000 | (f.type & 0xFFF), f.seq, [])
            }
        }
    }
    func run() { s.start(); settle() }
    func settle() { for _ in 0..<200 { while !out.isEmpty { s.feed(out.removeFirst()) }; clock += 0.1; s.tick() } }
    func last(_ t: Int) -> [Int]? { seen.last { $0.0 == t }?.1 }
}

final class NothingTests: XCTestCase {
    func testCrc() { XCTAssertEqual(Nothing.crc(Array("123456789".utf8)), 0x4B37) }

    func testModels() {
        XCTAssertEqual(Nothing.models.count, 22)
        XCTAssertEqual(Nothing.byName("Jigar's CMF Buds Neo")?.id, "B193")
        XCTAssertEqual(Model.of("CMF Buds Neo"), .nothing)
        XCTAssertEqual(Model.of("Galaxy Buds2 Pro"), .other)
    }

    func testReadsCmfBudsNeo() {
        let f = FakeNothing(); f.run()
        let s = f.s.state
        XCTAssertEqual(s.phase, .ready); XCTAssertEqual(s.nothing?.name, "CMF Buds Neo")
        XCTAssertEqual(s.left, Battery(percent: 70, charging: false)); XCTAssertEqual(s.right, Battery(percent: 75, charging: true))
        XCTAssertEqual(s.box?.percent, 50); XCTAssertEqual(s.noise, .off)
        XCTAssertEqual(s.values["bass"], 1); XCTAssertEqual(s.values["g:3:1:2"], 9)
    }

    func testSettings() {
        let f = FakeNothing(); f.run()
        f.s.set("noise", 3); f.s.setEq(1); f.s.set("bassLevel", 4); f.s.set("g:2:1:2", 9); f.s.find(2, on: true)
        f.settle()
        XCTAssertEqual(f.last(Nothing.noiseSet), [1, 3, 0]); XCTAssertEqual(f.s.state.noise, .anc)
        XCTAssertEqual(f.last(Nothing.modeSet), [1, 0]); XCTAssertEqual(f.last(Nothing.bassSet), [1, 8])
        XCTAssertEqual(f.last(Nothing.gestureSet), [1, 2, 1, 2, 9]); XCTAssertEqual(f.last(Nothing.ringSet), [3, 1])
        f.s.setNoise(.ambient); f.settle()
        XCTAssertEqual(f.noise, 7); XCTAssertEqual(f.s.state.noise, .ambient)
    }

    func testFallbacks() {
        let a = FakeNothing(id: nil); a.run()
        XCTAssertEqual(a.s.state.nothing?.id, "B193")
        let b = FakeNothing(id: 0xB999, name: "Nothing Ear (9)"); b.run()
        XCTAssertEqual(b.s.state.nothing, Nothing.generic); XCTAssertNotNil(b.s.state.message)
    }
}
