import XCTest
@testable import BudsCore

final class EqualizerTests: XCTestCase {
    /// Level of a sine after the equalizer, in dB relative to the input.
    private func level(_ hz: Double, _ bands: [Double], bass: Double = 0, amp: Float = 0.1, rate: Double = 48000, peak: inout Float) -> Double {
        let e = Equalizer(rate: rate), n = 48000
        e.set(bands: bands, bass: bass)
        let input = (0..<n).flatMap { i -> [Float] in let s = amp * Float(sin(2 * .pi * hz * Double(i) / rate)); return [s, s] }
        var out = [Float](repeating: 0, count: n * 2)
        input.withUnsafeBufferPointer { i in out.withUnsafeMutableBufferPointer { o in
            e.process(i.baseAddress!, i.baseAddress! + 1, inStride: 2, o.baseAddress!, o.baseAddress! + 1, outStride: 2, frames: n) } }
        XCTAssertEqual(out[n], out[n + 1])
        peak = out.map(abs).max()!
        let tail = out[n...]
        return 20 * log10(Double(sqrt(tail.map { $0 * $0 }.reduce(0, +) / Float(n))) / (Double(amp) / 2.0.squareRoot()))
    }
    private func band(_ i: Int, _ g: Double) -> [Double] { var b = [Double](repeating: 0, count: 10); b[i] = g; return b }

    func testFlatChangesNothing() { var p: Float = 0; for f in [40.0, 1000, 12000] { XCTAssertEqual(level(f, band(0, 0), peak: &p), 0, accuracy: 0.01) } }
    func testBandBoostsItsOwnFrequency() {
        var p: Float = 0
        XCTAssertEqual(level(1000, band(5, 6), peak: &p), 6 - 3, accuracy: 0.05) // 3 dB is the headroom
        XCTAssertEqual(level(60, band(5, 6), peak: &p), -3, accuracy: 0.1)
        XCTAssertEqual(level(1000, band(5, -12), peak: &p), -12, accuracy: 0.05)
    }
    func testBassBoost() {
        var p: Float = 0
        XCTAssertEqual(level(30, band(0, 0), bass: 8, peak: &p), 8 - 4, accuracy: 0.4)
        XCTAssertEqual(level(5000, band(0, 0), bass: 8, peak: &p), -4, accuracy: 0.1)
    }
    func testNeverClips() { var p: Float = 0; _ = level(62, [Double](repeating: 12, count: 10), bass: 10, amp: 1, peak: &p); XCTAssertLessThanOrEqual(p, 0.971); XCTAssertGreaterThan(p, 0.5) }
    func testLowRateIsStable() { var p: Float = 0; _ = level(500, [Double](repeating: 12, count: 10), amp: 0.5, rate: 16000, peak: &p); XCTAssertTrue(p.isFinite) }
    func testPresetsAreComplete() { for p in Equalizer.presets { XCTAssertEqual(p.bands.count, 10); XCTAssertTrue(p.bands.allSatisfy { abs($0) <= Equalizer.range }) } }
}
