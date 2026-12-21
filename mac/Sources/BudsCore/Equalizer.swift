import Foundation

/// Ten bands, a bass shelf and a limiter. No memory is allocated while audio runs.
public final class Equalizer {
    public static let freqs: [Double] = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
    public static let range = 12.0
    public static let presets: [EqPreset] = [
        EqPreset("Flat", [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
        EqPreset("Deep bass", [7, 6, 4, 1, -1, -1, 0, 1, 2, 2]),
        EqPreset("Punch", [2, 5, 5, 1, -2, 0, 2, 3, 1, 0]),
        EqPreset("Vocals", [-4, -3, -1, 1, 3, 4, 4, 2, 0, -1]),
        EqPreset("Podcast", [-8, -6, -2, 1, 3, 4, 3, 1, -2, -4]),
        EqPreset("Bright", [0, 0, -1, -1, 0, 1, 3, 5, 5, 4]),
        EqPreset("Footsteps", [-6, -5, -2, 1, 2, 2, 5, 6, 3, 0]),
        EqPreset("Night", [-3, -2, 0, 1, 2, 2, 1, 0, -2, -3]),
        EqPreset("Rock", [4, 3, 1, -1, -1, 0, 2, 3, 3, 3]),
    ]

    /// Evens out the JBL Tune 770NC, from AutoEq's measurement with noise cancelling on (MIT), rounded.
    public static let jbl = EqPreset("770NC natural", [-5, -2, 2, 1, -2, 1, 1, -2, 1, -12])

    private static let count = 11 // ten bands plus the bass shelf
    private let rate: Double
    private let coef = UnsafeMutablePointer<Double>.allocate(capacity: 55)
    private let mem = UnsafeMutablePointer<Double>.allocate(capacity: 44)
    private var pre = 1.0
    private var peak = 0.0
    private let release: Double
    private let lock = NSLock()
    private var next: ([Double], Double)?

    public init(rate: Double) {
        self.rate = rate
        release = exp(-1 / (0.08 * rate))
        coef.initialize(repeating: 0, count: 55); mem.initialize(repeating: 0, count: 44)
        design(Array(repeating: 0, count: 10), 0)
    }
    deinit { coef.deallocate(); mem.deallocate() }

    /// Safe to call while audio runs; picked up at the start of the next block.
    public func set(bands: [Double], bass: Double) {
        let wanted = Self.coefficients(bands, bass, rate)
        lock.lock(); next = wanted; lock.unlock()
    }
    private func design(_ bands: [Double], _ bass: Double) { use(Self.coefficients(bands, bass, rate)) }
    private func use(_ c: ([Double], Double)) { for i in 0..<55 { coef[i] = c.0[i] }; pre = c.1 }

    private static func coefficients(_ bands: [Double], _ bass: Double, _ rate: Double) -> ([Double], Double) {
        var out: [Double] = []
        func add(_ b0: Double, _ b1: Double, _ b2: Double, _ a0: Double, _ a1: Double, _ a2: Double) { out += [b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0] }
        for (f, g) in zip(freqs, bands) {
            guard g != 0, f < rate * 0.45 else { out += [1, 0, 0, 0, 0]; continue }
            let a = pow(10, g / 40), w = 2 * Double.pi * f / rate, al = sin(w) / (2 * 1.41), c = cos(w)
            add(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }
        if bass == 0 { out += [1, 0, 0, 0, 0] } else {
            let a = pow(10, bass / 40), w = 2 * Double.pi * 110 / rate, c = cos(w), s = 2 * a.squareRoot() * sin(w) / 2 * 2.0.squareRoot()
            add(a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s),
                (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s)
        }
        // Turned down by half of the biggest boost; the limiter catches the rest.
        let boost = max(0, max((bands.max() ?? 0), (bands.prefix(2).max() ?? 0) + bass))
        return (out, pow(10, -boost / 2 / 20))
    }

    /// Left and right may be in one interleaved buffer (stride 2) or in two.
    public func process(_ inL: UnsafePointer<Float>, _ inR: UnsafePointer<Float>, inStride: Int,
                        _ outL: UnsafeMutablePointer<Float>, _ outR: UnsafeMutablePointer<Float>, outStride: Int, frames: Int) {
        if lock.try() { if let n = next { use(n); next = nil }; lock.unlock() }
        for i in 0..<frames {
            let l = run(Double(inL[i * inStride]) * pre, 0), r = run(Double(inR[i * inStride]) * pre, 22)
            peak = max(abs(l), abs(r), peak * release)
            let g = peak > 0.97 ? 0.97 / peak : 1
            outL[i * outStride] = Float(l * g); outR[i * outStride] = Float(r * g)
        }
    }
    @inline(__always) private func run(_ input: Double, _ base: Int) -> Double {
        var x = input
        for k in 0..<Self.count {
            let c = coef + k * 5, z = mem + base + k * 2
            let y = c[0] * x + z[0]
            z[0] = c[1] * x - c[3] * y + z[1]
            z[1] = c[2] * x - c[4] * y
            x = y
        }
        return x
    }
}

public struct EqPreset: Identifiable, Equatable {
    public let name: String, bands: [Double]
    public var id: String { name }
    public init(_ name: String, _ bands: [Double]) { self.name = name; self.bands = bands }
}

/// One line of text that carries an EQ between the Mac and the phone.
public extension EqPreset {
    var shared: String { "buddeck-eq|\(name.replacingOccurrences(of: "|", with: " "))|\(bands.map { String(Int($0)) }.joined(separator: ","))" }
    init?(shared text: String) {
        let p = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: "|", omittingEmptySubsequences: false).map(String.init)
        guard p.count == 3, p[0] == "buddeck-eq" else { return nil }
        let name = p[1].trimmingCharacters(in: .whitespaces), bands = p[2].split(separator: ",").compactMap { Double($0) }
        guard !name.isEmpty, name.count <= 40, bands.count == Equalizer.freqs.count, bands.allSatisfy({ abs($0) <= Equalizer.range }) else { return nil }
        self.init(name, bands)
    }
}
