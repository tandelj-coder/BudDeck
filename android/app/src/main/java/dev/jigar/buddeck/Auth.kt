package dev.jigar.buddeck

/**
 * The challenge/answer cipher the earbuds use (a SAFER+ variant).
 * Ported from XiaomayEarbudsWin (MIT, Copyright (c) 2026 Apechi). See THIRD_PARTY.md.
 */
object Auth {
    private val SEQ = intArrayOf(0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33)

    // Each row is 16 powers of two, stored as their exponents.
    private val MIX = arrayOf(
        "1000210011212243", "1000210000101132", "0021112143221000", "0021001032111000",
        "4311212200210010", "3200101100210010", "1121224310002100", "0010113210002100",
        "2122431100100021", "1011320000100021", "2243001021002111", "1132001021001000",
        "0010002122431121", "0010002111320010", "2100100021114322", "2100100010003211",
    ).map { row -> IntArray(16) { 1 shl (row[it] - '0') } }

    private fun pow45(e: Int): Int { var r = 1; repeat(e) { r = r * 45 % 257 }; return r }
    private val exp = IntArray(256) { pow45(it) and 255 }
    private val log = IntArray(256).also { t -> t[0] = 128; for (i in 0..255) { val p = pow45(i); if (p != 256) t[p] = i } }
    private val bias = Array(16) { i -> IntArray(16) { j -> pow45(pow45(17 * (i + 2) + j + 1)) and 255 } }

    private fun xorSlot(i: Int) = (0x9999 shr i) and 1 == 1
    private fun mixIn(a: Int, b: Int, xor: Boolean) = if (xor) a xor b else (a + b) and 255

    private fun roundKeys(key: ByteArray): Array<IntArray> {
        val first = IntArray(16) { key[it].toInt() and 255 }
        first[15] = first[15] xor 6
        val reg = IntArray(17)
        for (i in 0..15) { reg[i] = first[i]; reg[16] = reg[16] xor first[i] }
        val keys = Array(17) { IntArray(16) }
        keys[0] = first
        for (k in 1..16) {
            for (i in 0..16) reg[i] = ((reg[i] ushr 5) or (reg[i] shl 3)) and 255
            for (i in 0..15) keys[k][i] = (reg[(k + i) % 17] + bias[k - 1][i]) and 255
        }
        return keys
    }

    fun answer(challenge: ByteArray): ByteArray {
        require(challenge.size == 16)
        val keys = roundKeys(challenge)
        var c = SEQ.copyOf()
        for (r in 0..7) {
            if (r == 2) for (i in 0..15) c[i] = mixIn(c[i], SEQ[i], xorSlot(i))
            for (i in 0..15) {
                val v = mixIn(c[i], keys[r * 2][i], xorSlot(i))
                c[i] = mixIn(if (xorSlot(i)) exp[v] else log[v], keys[r * 2 + 1][i], !xorSlot(i))
            }
            val p = c
            c = IntArray(16) { i -> var s = 0; for (j in 0..15) s += MIX[i][j] * p[j]; s and 255 }
        }
        return ByteArray(16) { mixIn(c[it], keys[16][it], xorSlot(it)).toByte() }
    }
}
