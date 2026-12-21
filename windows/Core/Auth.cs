namespace BudsCore;

/// <summary>The challenge/answer cipher the earbuds use (a SAFER+ variant).
/// Ported from XiaomayEarbudsWin (MIT, Copyright (c) 2026 Apechi). See THIRD_PARTY.md.</summary>
public static class Auth
{
    static readonly int[] Plain = { 0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33, 0x22, 0x11, 0x11, 0x22, 0x33, 0x33 };

    // Each row is 16 powers of two, stored as their exponents.
    static readonly int[][] Mix = new[]
    {
        "1000210011212243", "1000210000101132", "0021112143221000", "0021001032111000",
        "4311212200210010", "3200101100210010", "1121224310002100", "0010113210002100",
        "2122431100100021", "1011320000100021", "2243001021002111", "1132001021001000",
        "0010002122431121", "0010002111320010", "2100100021114322", "2100100010003211",
    }.Select(r => r.Select(c => 1 << (c - '0')).ToArray()).ToArray();

    static int Pow45(int e) { int r = 1; while (e-- > 0) r = r * 45 % 257; return r; }
    static readonly int[] Exp = Enumerable.Range(0, 256).Select(i => Pow45(i) & 255).ToArray();
    static readonly int[] Log = MakeLog();
    static readonly int[][] Bias = Enumerable.Range(0, 16).Select(i => Enumerable.Range(0, 16).Select(j => Pow45(Pow45(17 * (i + 2) + j + 1)) & 255).ToArray()).ToArray();
    static int[] MakeLog() { var t = new int[256]; t[0] = 128; for (int i = 0; i < 256; i++) { int p = Pow45(i); if (p != 256) t[p] = i; } return t; }

    static bool Xor(int i) => ((0x9999 >> i) & 1) == 1;
    static int Join(int a, int b, bool xor) => xor ? a ^ b : (a + b) & 255;

    static int[][] RoundKeys(byte[] key)
    {
        var first = key.Select(b => (int)b).ToArray();
        first[15] ^= 6;
        var reg = first.Append(first.Aggregate(0, (a, b) => a ^ b)).ToArray();
        var keys = new int[17][];
        keys[0] = first;
        for (int k = 1; k <= 16; k++)
        {
            for (int i = 0; i < 17; i++) reg[i] = ((reg[i] >> 5) | (reg[i] << 3)) & 255;
            int n = k;
            keys[k] = Enumerable.Range(0, 16).Select(i => (reg[(n + i) % 17] + Bias[n - 1][i]) & 255).ToArray();
        }
        return keys;
    }

    public static byte[] Answer(byte[] challenge)
    {
        if (challenge.Length != 16) throw new ArgumentException("16 bytes expected");
        var keys = RoundKeys(challenge);
        var c = (int[])Plain.Clone();
        for (int r = 0; r < 8; r++)
        {
            if (r == 2) for (int i = 0; i < 16; i++) c[i] = Join(c[i], Plain[i], Xor(i));
            for (int i = 0; i < 16; i++)
            {
                int v = Join(c[i], keys[r * 2][i], Xor(i));
                c[i] = Join(Xor(i) ? Exp[v] : Log[v], keys[r * 2 + 1][i], !Xor(i));
            }
            var p = c;
            c = Mix.Select(row => row.Zip(p, (m, x) => m * x).Sum() & 255).ToArray();
        }
        return c.Select((v, i) => (byte)Join(v, keys[16][i], Xor(i))).ToArray();
    }
}
