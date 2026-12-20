using Mono.Cecil;

// On Android, .NET's SHA-1 calls into OpenSSL, which Android doesn't have (its libssl is BoringSSL and lacks the
// symbols), so the process aborts. Cecil hashes to work out a strong-named assembly's public key token when a
// reference to it is imported, or when reading an assembly's security declarations in ReadingMode.Immediate (their
// type names are parsed before the caller gets the assembly). Filling in every token up front, and reading deferred
// so Fix runs before those declarations are touched, means Cecil never hashes.
static class Tokens
{
    public static AssemblyDefinition Fix(AssemblyDefinition a)
    {
        Fix(a.Name);
        foreach (var r in a.MainModule.AssemblyReferences) Fix(r);
        return a;
    }

    static void Fix(AssemblyNameReference n)
    {
        if (n.HasPublicKey && n.PublicKey is { Length: > 0 } key)
        {
            var h = Sha1(key);
            var token = new byte[8];
            for (int i = 0; i < 8; i++) token[i] = h[h.Length - 1 - i];
            n.PublicKeyToken = token;
        }
    }

    public static byte[] Sha1(byte[] data)
    {
        uint h0 = 0x67452301, h1 = 0xEFCDAB89, h2 = 0x98BADCFE, h3 = 0x10325476, h4 = 0xC3D2E1F0;
        long bits = (long)data.Length * 8;
        int len = ((data.Length + 8) / 64 + 1) * 64;
        var msg = new byte[len];
        Array.Copy(data, msg, data.Length);
        msg[data.Length] = 0x80;
        for (int i = 0; i < 8; i++) msg[len - 1 - i] = (byte)(bits >> (8 * i));
        var w = new uint[80];
        for (int c = 0; c < len; c += 64)
        {
            for (int i = 0; i < 16; i++)
                w[i] = (uint)(msg[c + 4 * i] << 24 | msg[c + 4 * i + 1] << 16 | msg[c + 4 * i + 2] << 8 | msg[c + 4 * i + 3]);
            for (int i = 16; i < 80; i++) w[i] = Rol(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
            uint a = h0, b = h1, cc = h2, d = h3, e = h4;
            for (int i = 0; i < 80; i++)
            {
                uint f, k;
                if (i < 20) { f = (b & cc) | (~b & d); k = 0x5A827999; }
                else if (i < 40) { f = b ^ cc ^ d; k = 0x6ED9EBA1; }
                else if (i < 60) { f = (b & cc) | (b & d) | (cc & d); k = 0x8F1BBCDC; }
                else { f = b ^ cc ^ d; k = 0xCA62C1D6; }
                uint t = Rol(a, 5) + f + e + k + w[i];
                e = d; d = cc; cc = Rol(b, 30); b = a; a = t;
            }
            h0 += a; h1 += b; h2 += cc; h3 += d; h4 += e;
        }
        var o = new byte[20];
        uint[] hs = { h0, h1, h2, h3, h4 };
        for (int i = 0; i < 5; i++)
            for (int j = 0; j < 4; j++) o[4 * i + j] = (byte)(hs[i] >> (24 - 8 * j));
        return o;
    }

    static uint Rol(uint x, int n) => (x << n) | (x >> (32 - n));
}

/// <summary>Cecil's resolver, with each resolved assembly's public key token filled in (see <see cref="Tokens"/>).</summary>
sealed class TokenResolver : DefaultAssemblyResolver
{
    public override AssemblyDefinition Resolve(AssemblyNameReference name, ReaderParameters parameters) =>
        Tokens.Fix(base.Resolve(name, parameters));
}
