import XCTest
@testable import BudsCore

/// Behaves like a Tune 770NC, following the documented replies.
final class FakeJbl {
    var s: JblSession!, mode: UInt8 = 1, latency: UInt8 = 150, talk: UInt8 = 0x0B, size: Int?, stuck = false, next: UInt8?, silent = false, clock = 0.0, failure: String?
    var out: [UInt8] = [], seen: [[UInt8]] = []
    private var p = RaceParser()
    var cfg: [UInt8: [UInt8]] = [6: [2, 0], 7: [0], 9: [0], 1: [1, 0, 8, 7]], limit: UInt8 = 0
    init() { s = JblSession(send: { [unowned self] in receive($0) }, now: { [unowned self] in clock }, onState: { _ in }, onFail: { [unowned self] in failure = $0 }) }
    func open() { s.start(); pump() }
    func settle() { for _ in 0..<12 { pump(); clock += 0.5; if let n = next { mode = n; next = nil }; s.tick(); pump() } }
    func push(_ t: UInt8, _ c: Int, _ d: [UInt8]) { out += Race(t, c, d).encoded }
    func pump() { while !out.isEmpty { s.feed([out.removeFirst()]) } }
    func receive(_ b: [UInt8]) {
        if silent { return }
        for f in p.feed(b) {
            seen.append(f.encoded)
            switch f.cmd {
            case 0x0901: push(0x5B, f.cmd, [5, 0, 0, mode])
            case 0x0CD6: push(0x5B, f.cmd, [0]); push(0x5D, f.cmd, [0, 0, 50])
            case 0x0E06: if stuck {} else if f.data[1] == 0x0B { next = 0 } else if size == nil || f.data.count == size, [1, 0x0A, talk].contains(f.data[2]) { next = f.data[2] }; push(0x5B, f.cmd, [0])
            case 0x2C83: push(0x5B, f.cmd, [0, f.data[0], 0] + cfg[f.data[0]]!)
            case 0x2C82: cfg[f.data[0]] = Array(f.data[2...]); push(0x5B, f.cmd, [0])
            case 0x0014: push(0x5B, f.cmd, [0, limit])
            case 0x0015: limit = f.data[0]; push(0x5B, f.cmd, [0, limit])
            default: if f.data[0] == 0xA8 { latency = f.data[6]; push(0x5B, f.cmd, [0]) } else { push(0x5B, f.cmd, [0, 0xA9, 0, 0, 1, 53, 0, latency, 0, 0, 0, 250, 0, 0, 0]) }
            }
        }
    }
}

final class JblTests: XCTestCase {
    func testReads() {
        let j = FakeJbl(); j.open()
        XCTAssertEqual(j.s.state.phase, .ready); XCTAssertEqual(j.s.state.noise, .anc); XCTAssertEqual(j.s.state.left?.percent, 50); XCTAssertEqual(j.s.state.lowLatency, false)
    }
    func testModesAndBytes() {
        for talk: UInt8 in [0x0B, 0x09] {
            let j = FakeJbl(); j.talk = talk; j.open(); j.seen = []
            for n in Noise.allCases { j.s.setNoise(n); j.settle(); XCTAssertEqual(j.s.state.noise, n) }
            XCTAssertEqual(j.seen.first, [5, 0x5A, 6, 0, 6, 0x0E, 0, 0x0A, 1, 0])
        }
    }
    func testEitherFormatAndStuck() {
        for size in [3, 4] {
            let j = FakeJbl(); j.size = size; j.open()
            for n: Noise in [.off, .anc, .ambient, .talk, .anc] { j.s.setNoise(n); j.settle(); XCTAssertEqual(j.s.state.noise, n) }
        }
        let j = FakeJbl(); j.stuck = true; j.open(); j.s.setNoise(.ambient); j.settle()
        XCTAssertEqual(j.s.state.message, "The headphones stayed on Noise cancelling (reply 00).")
    }
    func testExtras() {
        let j = FakeJbl(); j.open()
        XCTAssertEqual(j.s.state.extras, [.voice: 0, .limit: 0, .autoOff: 30, .prompts: 1])
        j.s.setExtra(.voice, 3); j.s.setExtra(.limit, 1); j.s.setExtra(.autoOff, 120); j.s.setExtra(.prompts, 0); j.pump()
        XCTAssertEqual(j.s.state.extras, [.voice: 3, .limit: 1, .autoOff: 120, .prompts: 0])
    }
    func testLatencyAndEarcup() {
        let j = FakeJbl(); j.open()
        j.s.setLowLatency(true); j.pump(); XCTAssertEqual(j.s.state.lowLatency, true)
        j.push(0x5C, 0x0901, [5, 0, 0, 0x0A]); j.pump(); XCTAssertEqual(j.s.state.noise, .ambient)
    }
    func testSilenceFails() { let j = FakeJbl(); j.silent = true; j.open(); for _ in 0..<5 { j.clock += 3; j.s.tick() }; XCTAssertNotNil(j.failure) }
    func testModels() {
        XCTAssertEqual(Model.of("JBL TUNE770NC"), .jbl); XCTAssertEqual(Model.of("Redmi Buds 6 Play"), .buds)
        for n in ["JBL LIVE770NC", "AirPods Pro", nil] { XCTAssertEqual(Model.of(n), .other) }
    }
    func testSharedEq() {
        let p = Equalizer.presets[2]
        XCTAssertEqual(EqPreset(shared: p.shared), p); XCTAssertEqual(p.shared, "buddeck-eq|Punch|2,5,5,1,-2,0,2,3,1,0")
        for bad in ["", "hello", "buddeck-eq|x|1,2", "buddeck-eq|x|99,0,0,0,0,0,0,0,0,0"] { XCTAssertNil(EqPreset(shared: bad)) }
    }
}
