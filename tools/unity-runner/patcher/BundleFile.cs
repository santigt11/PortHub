using System.Buffers.Binary;
using System.Text;
using K4os.Compression.LZ4;

/// <summary>
/// A Unity asset bundle ("UnityFS", format 6–8) with uncompressed, LZ4 or LZ4HC blocks: its files (serialized files,
/// .resS resources) can be read, and the bundle written back either with a few bytes changed in place (only the blocks
/// holding them are compressed again; the rest are copied as they are) or with new contents for its files.
/// </summary>
sealed class BundleFile : IDisposable
{
    public sealed record Node(long Offset, long Size, uint Flags, string Path)
    {
        /// <summary>The node is a serialized file (as opposed to a .resS or .resource stream).</summary>
        public bool IsSerialized => (Flags & 4) != 0;
    }

    sealed record Block(uint USize, uint CSize, ushort Flags, long UOffset, long COffset);

    const int CHUNK = 128 << 10;
    readonly FileStream fs;
    readonly uint format;
    readonly string engineVersion, revision;
    readonly uint flags;
    readonly List<Block> blocks = new();
    public readonly List<Node> Nodes = new();
    readonly Dictionary<int, byte[]> cache = new();

    public static bool IsBundle(string path)
    {
        using var f = File.OpenRead(path);
        var b = new byte[8];
        return f.Read(b) == 8 && Encoding.ASCII.GetString(b) == "UnityFS\0";
    }

    public BundleFile(string path)
    {
        fs = File.OpenRead(path);
        var r = new BinaryReader(fs);
        if (Encoding.ASCII.GetString(r.ReadBytes(8)) != "UnityFS\0") throw new Exception("not a UnityFS bundle");
        format = BE32(r);
        CStr(r);                       // "5.x.x"
        engineVersion = CStr(r);
        revision = engineVersion;      // kept as written
        long size = BE64(r);
        uint infoC = BE32(r), infoU = BE32(r);
        flags = BE32(r);
        if (format >= 7) Align(fs, 16);
        if ((flags & 0x80) != 0) throw new Exception("bundle keeps its directory at the end: not handled");
        var info = Decompress(r.ReadBytes((int)infoC), (int)infoU, (int)(flags & 0x3F));
        if ((flags & 0x200) != 0) Align(fs, 16);
        long dataStart = fs.Position;
        var ir = new BinaryReader(new MemoryStream(info));
        ir.ReadBytes(16);              // hash
        int nb = BE32I(ir);
        long u = 0, c = dataStart;
        for (int i = 0; i < nb; i++)
        {
            uint us = BE32(ir), cs = BE32(ir); ushort fl = BE16(ir);
            blocks.Add(new Block(us, cs, fl, u, c)); u += us; c += cs;
        }
        int nn = BE32I(ir);
        for (int i = 0; i < nn; i++) Nodes.Add(new Node(BE64(ir), BE64(ir), BE32(ir), CStr(ir)));
        _ = size;
    }

    public string EngineVersion => engineVersion;

    public void Dispose() => fs.Dispose();

    byte[] BlockData(int i)
    {
        if (cache.TryGetValue(i, out var d)) return d;
        var b = blocks[i];
        fs.Position = b.COffset;
        var raw = new byte[b.CSize];
        fs.ReadExactly(raw);
        d = Decompress(raw, (int)b.USize, b.Flags & 0x3F);
        if (cache.Count > 64) cache.Clear();
        cache[i] = d;
        return d;
    }

    /// <summary>[length] bytes at [offset] of the bundle's uncompressed contents.</summary>
    public byte[] Read(long offset, long length)
    {
        var res = new byte[length];
        long done = 0;
        int i = FirstBlock(offset);
        while (done < length)
        {
            var b = blocks[i]; var d = BlockData(i);
            long from = offset + done - b.UOffset;
            int n = (int)Math.Min(b.USize - from, length - done);
            Array.Copy(d, from, res, done, n);
            done += n; i++;
        }
        return res;
    }

    public byte[] ReadNode(Node n) => Read(n.Offset, n.Size);

    int FirstBlock(long offset)
    {
        int lo = 0, hi = blocks.Count - 1;
        while (lo < hi) { int m = (lo + hi + 1) / 2; if (blocks[m].UOffset <= offset) lo = m; else hi = m - 1; }
        return lo;
    }

    /// <summary>
    /// Writes the bundle to [path] with [edits] (offset in the uncompressed contents → new bytes, same length) applied.
    /// Blocks without edits are copied as they are.
    /// </summary>
    public void SavePatched(string path, IReadOnlyDictionary<long, byte[]> edits)
    {
        var changed = new Dictionary<int, byte[]>();
        foreach (var (off, bytes) in edits)
        {
            long done = 0;
            int i = FirstBlock(off);
            while (done < bytes.Length)
            {
                var b = blocks[i];
                if (!changed.TryGetValue(i, out var d)) changed[i] = d = (byte[])BlockData(i).Clone();
                long from = off + done - b.UOffset;
                int n = (int)Math.Min(b.USize - from, bytes.Length - done);
                Array.Copy(bytes, done, d, from, n);
                done += n; i++;
            }
        }
        var outBlocks = new List<(uint us, byte[] data, ushort fl)>();
        for (int i = 0; i < blocks.Count; i++)
        {
            if (changed.TryGetValue(i, out var d)) { var (c, fl) = Compress(d); outBlocks.Add(((uint)d.Length, c, fl)); }
            else
            {
                var b = blocks[i]; fs.Position = b.COffset;
                var raw = new byte[b.CSize]; fs.ReadExactly(raw);
                outBlocks.Add((b.USize, raw, b.Flags));
            }
        }
        Write(path, outBlocks, Nodes);
    }

    /// <summary>Writes the bundle to [path] with new contents for its files (null keeps a file's current contents).</summary>
    public void SaveRebuilt(string path, IReadOnlyList<byte[]?> contents)
    {
        var nodes = new List<Node>();
        var stream = new MemoryStream();
        for (int i = 0; i < Nodes.Count; i++)
        {
            var data = contents[i] ?? ReadNode(Nodes[i]);
            nodes.Add(Nodes[i] with { Offset = stream.Length, Size = data.Length });
            stream.Write(data);
        }
        var all = stream.GetBuffer(); long len = stream.Length;
        var outBlocks = new List<(uint, byte[], ushort)>();
        for (long o = 0; o < len; o += CHUNK)
        {
            int n = (int)Math.Min(CHUNK, len - o);
            var chunk = all.AsSpan((int)o, n).ToArray();
            var (c, fl) = Compress(chunk);
            outBlocks.Add(((uint)n, c, fl));
        }
        Write(path, outBlocks, nodes);
    }

    void Write(string path, List<(uint us, byte[] data, ushort fl)> outBlocks, List<Node> nodes)
    {
        var info = new MemoryStream();
        var iw = new BinaryWriter(info);
        iw.Write(new byte[16]);
        WBE(iw, outBlocks.Count);
        foreach (var (us, data, fl) in outBlocks) { WBE(iw, us); WBE(iw, (uint)data.Length); WBE(iw, fl); }
        WBE(iw, nodes.Count);
        foreach (var n in nodes) { WBE(iw, n.Offset); WBE(iw, n.Size); WBE(iw, n.Flags); iw.Write(Encoding.UTF8.GetBytes(n.Path)); iw.Write((byte)0); }
        var infoU = info.ToArray();
        var (infoC, infoFl) = Compress(infoU);
        uint outFlags = (flags & ~0x3Fu & ~0x80u) | infoFl;

        var tmp = path + ".tmp";
        using (var o = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20))
        {
            var w = new BinaryWriter(o);
            w.Write(Encoding.ASCII.GetBytes("UnityFS\0"));
            WBE(w, format);
            w.Write(Encoding.ASCII.GetBytes("5.x.x\0"));
            w.Write(Encoding.ASCII.GetBytes(revision + "\0"));
            long sizeAt = o.Position; WBE(w, 0L);
            WBE(w, (uint)infoC.Length); WBE(w, (uint)infoU.Length); WBE(w, outFlags);
            if (format >= 7) Pad(o, 16);
            w.Write(infoC);
            if ((outFlags & 0x200) != 0) Pad(o, 16);
            foreach (var (_, data, _) in outBlocks) w.Write(data);
            w.Flush();
            long total = o.Position;
            o.Position = sizeAt; WBE(w, total); w.Flush();
        }
        fs.Dispose();   // the bundle may be written over itself
        File.Move(tmp, path, overwrite: true);
    }

    static (byte[] data, ushort flags) Compress(byte[] d)
    {
        var c = new byte[LZ4Codec.MaximumOutputSize(d.Length)];
        int n = LZ4Codec.Encode(d, 0, d.Length, c, 0, c.Length, LZ4Level.L00_FAST);
        return n > 0 && n < d.Length ? (c[..n], (ushort)2) : (d, (ushort)0);
    }

    static byte[] Decompress(byte[] c, int usize, int kind)
    {
        if (kind == 0) return c;
        if (kind == 1) return Lzma.Decode(c, usize);
        if (kind != 2 && kind != 3) throw new Exception($"bundle compression {kind} not handled");
        var d = new byte[usize];
        if (LZ4Codec.Decode(c, 0, c.Length, d, 0, usize) != usize) throw new Exception("bundle block doesn't decompress");
        return d;
    }

    static void Align(Stream s, int n) { long p = s.Position; s.Position = (p + n - 1) / n * n; }
    static void Pad(Stream s, int n) { while (s.Position % n != 0) s.WriteByte(0); }
    static string CStr(BinaryReader r) { var b = new List<byte>(); byte x; while ((x = r.ReadByte()) != 0) b.Add(x); return Encoding.UTF8.GetString(b.ToArray()); }
    static uint BE32(BinaryReader r) => BinaryPrimitives.ReadUInt32BigEndian(r.ReadBytes(4));
    static int BE32I(BinaryReader r) => BinaryPrimitives.ReadInt32BigEndian(r.ReadBytes(4));
    static ushort BE16(BinaryReader r) => BinaryPrimitives.ReadUInt16BigEndian(r.ReadBytes(2));
    static long BE64(BinaryReader r) => BinaryPrimitives.ReadInt64BigEndian(r.ReadBytes(8));
    static void WBE(BinaryWriter w, uint v) { Span<byte> b = stackalloc byte[4]; BinaryPrimitives.WriteUInt32BigEndian(b, v); w.Write(b); }
    static void WBE(BinaryWriter w, int v) => WBE(w, (uint)v);
    static void WBE(BinaryWriter w, ushort v) { Span<byte> b = stackalloc byte[2]; BinaryPrimitives.WriteUInt16BigEndian(b, v); w.Write(b); }
    static void WBE(BinaryWriter w, long v) { Span<byte> b = stackalloc byte[8]; BinaryPrimitives.WriteInt64BigEndian(b, v); w.Write(b); }
}
