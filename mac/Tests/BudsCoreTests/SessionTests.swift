import XCTest
@testable import BudsCore

/// Behaves like the earbuds: does its half of the handshake and stores settings.
final class FakeBuds {
    var session: Session!
    var config: [UInt8: [UInt8]] = [7: [1], 0x2F: [0], 2: [4, 8, 8, 1, 1, 1, 2, 2, 3, 3, 0, 0]]
    var out: [[UInt8]] = [], ignore = 0, clock = 0.0, failure: String?
    private var parser = FrameParser()
    private let mine = (0..<16).map { UInt8($0 * 7) }

    init() {
        session = Session(send: { [unowned self] in receive($0) }, now: { [unowned self] in clock }, onState: { _ in }, onFail: { [unowned self] in failure = $0 })
    }
    func open() { session.start(); pump() }
    func push(_ f: Frame) { out += f.encoded.map { [$0] } } // one byte at a time, the worst case
    func pump() { while !out.isEmpty { session.feed(out.removeFirst()) } }
    func receive(_ b: [UInt8]) {
        if ignore > 0 { ignore -= 1; return }
        for f in parser.feed(b) {
            func reply(_ d: [UInt8]) { push(Frame(0x04, f.op, f.seq, d)) }
            switch (f.op, f.isRequest) {
            case (0x50, true): reply([1] + Auth.answer(Array(f.data[1...])))
            case (0x51, true): reply([1]); push(Frame(0xC0, 0x50, 9, [1] + mine))
            case (0x50, false): XCTAssertEqual(Array(f.data[1...]), Auth.answer(mine)); push(Frame(0xC0, 0x51, 10, [1, 0]))
            case (0x02, _): reply([5, 1, 0x10, 0x51, 0x10, 0x51, 4, 7, 80, 203, 255])
            case (0xF3, _): let v = config[f.data[1]]!; reply([UInt8(2 + v.count), 0, f.data[1]] + v)
            case (0xF2, _):
                let v = Array(f.data[3...])
                if f.data[2] == 2 {
                    var g = config[2]!
                    for i in stride(from: 0, to: g.count, by: 3) where g[i] == v[0] { for k in 1...2 where v[k] != 255 { g[i + k] = v[k] } }
                    config[2] = g
                } else if f.data[2] != 9 { config[f.data[2]] = v }
                reply([])
            default: break
            }
        }
    }
}

final class SessionTests: XCTestCase {
    func testCipherMatchesCapturedPairs() {
        func hex(_ s: String) -> [UInt8] { stride(from: 0, to: 32, by: 2).map { UInt8(s.dropFirst($0).prefix(2), radix: 16)! } }
        for (c, a) in [("9762e8a1836d32cc4b7b8605c553545f", "f7fe2d0211bab715efe4c33ac740574d"),
                       ("9ddc4d55a9f74b1c2df9d11a2762b281", "ac0512878403a24c87d1b6cb974061c9"),
                       ("60c881a805416aeeaa3a1e079d879568", "787748b987ecf34ab33464eaa78f44ba")] { XCTAssertEqual(Auth.answer(hex(c)), hex(a)) }
    }
    func testConnectAndRead() {
        let b = FakeBuds(); b.open(); let s = b.session.state
        XCTAssertEqual(s.phase, .ready); XCTAssertEqual(s.left, Battery(percent: 80, charging: false)); XCTAssertEqual(s.right, Battery(percent: 75, charging: true))
        XCTAssertNil(s.box); XCTAssertEqual(s.firmware, "1.0.5.1"); XCTAssertEqual(s.eq, 1); XCTAssertEqual(s.gestures[2], [2, 3])
    }
    func testSettingsAreReadBack() {
        let b = FakeBuds(); b.open()
        b.session.setEq(5); b.session.setLowLatency(true); b.session.setGesture(1, left: 4, right: nil); b.pump()
        XCTAssertEqual(b.session.state.eq, 5); XCTAssertEqual(b.session.state.lowLatency, true); XCTAssertEqual(b.session.state.gestures[1], [4, 1])
    }
    func testOneBudMode() {
        let b = FakeBuds(); b.open(); XCTAssertFalse(Buds.isOneBud(b.session.state.gestures)); XCTAssertFalse(Buds.isOneBud([:]))
        for (id, a) in Buds.oneBud { b.session.setGesture(id, left: a, right: a) }
        b.pump(); XCTAssertTrue(Buds.isOneBud(b.session.state.gestures))
    }
    func testLostMessageIsResent() {
        let b = FakeBuds(); b.open(); b.ignore = 1
        b.session.setEq(6); b.pump(); XCTAssertEqual(b.session.state.eq, 1)
        b.clock += 3; b.session.tick(); b.pump(); XCTAssertEqual(b.session.state.eq, 6)
    }
    func testSilenceFails() {
        let b = FakeBuds(); b.ignore = 99; b.open()
        for _ in 0..<5 { b.clock += 3; b.session.tick() }
        XCTAssertNotNil(b.failure)
    }
}
