/// The challenge/answer cipher the earbuds use (a SAFER+ variant).
/// Ported from XiaomayEarbudsWin (MIT, Copyright (c) 2026 Apechi). See THIRD_PARTY.md.
public enum Auth {
    private static let plain = [0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33]

    // Each row is 16 powers of two, stored as their exponents.
    private static let mix: [[Int]] = [
        "1000210011212243", "1000210000101132", "0021112143221000", "0021001032111000",
        "4311212200210010", "3200101100210010", "1121224310002100", "0010113210002100",
        "2122431100100021", "1011320000100021", "2243001021002111", "1132001021001000",
        "0010002122431121", "0010002111320010", "2100100021114322", "2100100010003211",
    ].map { row in row.map { 1 << $0.wholeNumberValue! } }

    private static func pow45(_ e: Int) -> Int { var r = 1; for _ in 0..<e { r = r * 45 % 257 }; return r }
    private static let exp: [Int] = (0..<256).map { pow45($0) & 255 }
    private static let log: [Int] = {
        var t = [Int](repeating: 0, count: 256); t[0] = 128
        for i in 0..<256 { let p = pow45(i); if p != 256 { t[p] = i } }
        return t
    }()
    private static let bias: [[Int]] = (0..<16).map { i in (0..<16).map { j in pow45(pow45(17 * (i + 2) + j + 1)) & 255 } }

    private static func xorSlot(_ i: Int) -> Bool { (0x9999 >> i) & 1 == 1 }
    private static func join(_ a: Int, _ b: Int, _ xor: Bool) -> Int { xor ? a ^ b : (a + b) & 255 }

    private static func roundKeys(_ key: [UInt8]) -> [[Int]] {
        var first = key.map(Int.init)
        first[15] ^= 6
        var reg = first + [first.reduce(0, ^)]
        var keys = [first]
        for k in 1...16 {
            reg = reg.map { (($0 >> 5) | ($0 << 3)) & 255 }
            keys.append((0..<16).map { (reg[(k + $0) % 17] + bias[k - 1][$0]) & 255 })
        }
        return keys
    }

    public static func answer(_ challenge: [UInt8]) -> [UInt8] {
        precondition(challenge.count == 16)
        let keys = roundKeys(challenge)
        var c = plain
        for r in 0..<8 {
            if r == 2 { for i in 0..<16 { c[i] = join(c[i], plain[i], xorSlot(i)) } }
            for i in 0..<16 {
                let v = join(c[i], keys[r * 2][i], xorSlot(i))
                c[i] = join(xorSlot(i) ? exp[v] : log[v], keys[r * 2 + 1][i], !xorSlot(i))
            }
            let p = c
            for i in 0..<16 { var s = 0; for j in 0..<16 { s += mix[i][j] * p[j] }; c[i] = s & 255 }
        }
        return (0..<16).map { UInt8(join(c[$0], keys[16][$0], xorSlot($0))) }
    }
}
