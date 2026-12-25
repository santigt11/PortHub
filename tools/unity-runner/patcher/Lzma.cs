/// <summary>
/// Decodes one LZMA block of an asset bundle: the 5-byte properties header, then the stream, without a size or an end
/// mark. Unity's default bundle compression; the patcher writes bundles back as LZ4, so there is no encoder.
/// </summary>
static class Lzma
{
    public static byte[] Decode(byte[] src, int size)
    {
        if (src.Length < 10 || src[0] >= 9 * 5 * 5) throw new Exception("not an LZMA block");
        return new Decoder(src).Run(size);
    }

    sealed class Decoder(byte[] src)
    {
        int at = 5;
        uint range = 0xFFFFFFFF, code;
        readonly int lc = src[0] % 9, lp = src[0] / 9 % 5, pb = src[0] / 45;

        static ushort[] Probs(int n) { var p = new ushort[n]; Array.Fill(p, (ushort)1024); return p; }

        byte Next() => at < src.Length ? src[at++] : throw new Exception("LZMA block ends early");

        void Normalize() { if (range < 1u << 24) { range <<= 8; code = code << 8 | Next(); } }

        int Bit(ushort[] p, int i)
        {
            Normalize();
            uint bound = (range >> 11) * p[i];
            if (code < bound) { range = bound; p[i] += (ushort)((2048 - p[i]) >> 5); return 0; }
            range -= bound; code -= bound; p[i] -= (ushort)(p[i] >> 5); return 1;
        }

        int Direct(int n)
        {
            int v = 0;
            while (n-- > 0)
            {
                Normalize();
                range >>= 1;
                if (code >= range) { code -= range; v = v << 1 | 1; } else v <<= 1;
            }
            return v;
        }

        int Tree(ushort[] p, int from, int bits)
        {
            int m = 1;
            for (int i = 0; i < bits; i++) m = m << 1 | Bit(p, from + m);
            return m - (1 << bits);
        }

        int ReverseTree(ushort[] p, int from, int bits)
        {
            int m = 1, v = 0;
            for (int i = 0; i < bits; i++) { int b = Bit(p, from + m); m = m << 1 | b; v |= b << i; }
            return v;
        }

        /// <summary>Match lengths: choice bits, then a tree of 8 short, 8 middle (both per position state) or 256 long ones.</summary>
        sealed class Lengths { public readonly ushort[] Choice = Probs(2), Low = Probs(16 << 3), Mid = Probs(16 << 3), High = Probs(256); }

        int Length(Lengths l, int posState) =>
            Bit(l.Choice, 0) == 0 ? 2 + Tree(l.Low, posState << 3, 3)
            : Bit(l.Choice, 1) == 0 ? 10 + Tree(l.Mid, posState << 3, 3)
            : 18 + Tree(l.High, 0, 8);

        public byte[] Run(int size)
        {
            var o = new byte[size];
            Next();
            for (int i = 0; i < 4; i++) code = code << 8 | Next();
            ushort[] literal = Probs(0x300 << (lc + lp)), isMatch = Probs(12 << 4), isRep = Probs(12), isRepG0 = Probs(12), isRepG1 = Probs(12),
                isRepG2 = Probs(12), isRep0Long = Probs(12 << 4), posSlot = Probs(4 << 6), posSpec = Probs(128), align = Probs(16);
            Lengths lenNew = new(), lenRep = new();
            int state = 0, pos = 0, r0 = 0, r1 = 0, r2 = 0, r3 = 0;
            while (pos < size)
            {
                int ps = pos & ((1 << pb) - 1), len;
                if (Bit(isMatch, (state << 4) + ps) == 0)
                {
                    int prev = pos > 0 ? o[pos - 1] : 0;
                    int lit = 0x300 * (((pos & ((1 << lp) - 1)) << lc) + (prev >> (8 - lc)));
                    int sym = 1;
                    if (state >= 7)
                    {
                        int match = o[pos - r0 - 1];
                        while (sym < 0x100)
                        {
                            int mb = match >> 7 & 1; match <<= 1;
                            int b = Bit(literal, lit + ((1 + mb) << 8) + sym);
                            sym = sym << 1 | b;
                            if (mb != b) break;
                        }
                    }
                    while (sym < 0x100) sym = sym << 1 | Bit(literal, lit + sym);
                    o[pos++] = (byte)sym;
                    state = state < 4 ? 0 : state < 10 ? state - 3 : state - 6;
                    continue;
                }
                if (Bit(isRep, state) == 0)
                {
                    r3 = r2; r2 = r1; r1 = r0;
                    len = Length(lenNew, ps);
                    state = state < 7 ? 7 : 10;
                    int slot = Tree(posSlot, Math.Min(len - 2, 3) << 6, 6);
                    if (slot < 4) r0 = slot;
                    else
                    {
                        int bits = (slot >> 1) - 1;
                        r0 = (2 | slot & 1) << bits;
                        if (slot < 14) r0 += ReverseTree(posSpec, r0 - slot, bits);
                        else r0 += (Direct(bits - 4) << 4) + ReverseTree(align, 0, 4);
                    }
                    if (r0 == -1) throw new Exception("LZMA block ends early");
                }
                else
                {
                    if (Bit(isRepG0, state) == 0)
                    {
                        if (Bit(isRep0Long, (state << 4) + ps) == 0)
                        {
                            state = state < 7 ? 9 : 11;
                            if (pos <= r0) throw new Exception("bad LZMA block");
                            o[pos] = o[pos - r0 - 1]; pos++;
                            continue;
                        }
                    }
                    else
                    {
                        int d;
                        if (Bit(isRepG1, state) == 0) d = r1;
                        else
                        {
                            if (Bit(isRepG2, state) == 0) d = r2;
                            else { d = r3; r3 = r2; }
                            r2 = r1;
                        }
                        r1 = r0; r0 = d;
                    }
                    len = Length(lenRep, ps);
                    state = state < 7 ? 8 : 11;
                }
                if (r0 < 0 || r0 >= pos || len > size - pos) throw new Exception("bad LZMA block");
                for (int from = pos - r0 - 1; len > 0; len--) o[pos++] = o[from++];
            }
            return o;
        }
    }
}
