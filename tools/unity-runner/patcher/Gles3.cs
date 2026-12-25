using System.Buffers.Binary;
using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using K4os.Compression.LZ4;
using D = System.Collections.Generic.Dictionary<string, object?>;
using L = System.Collections.Generic.List<object?>;

/// <summary>
/// scripts/unity_gles3.py for the device: adds OpenGL ES 3 programs to Unity 2022 shaders that only have Direct3D 11
/// ones (Windows builds). For every Shader object with D3D11 programs (platform 4) and no GLES3 programs (platform 9),
/// each pass's D3D11 vertex and fragment programs are translated to GLSL ES 3.0 with Unity's HLSLcc (shaderxlat) and
/// stored the way Unity's own GLES3 shaders are: one combined program per keyword variant in the vertex program list,
/// and a parameter table with every constant as a plain uniform in "$Globals". Unity strips the reflection chunk
/// (RDEF) from its DXBC; it is rebuilt here from Unity's parameter tables. Files are rewritten in place.
/// Kept in step with the Python script: same variants, same order, same rewrites.
/// </summary>
static partial class Gles3
{
    const int VERSION = 202012090, D3D11 = 4, GLES3 = 9, GLES3_TYPE = 4, MAX_PAIRS = 4096;
    static readonly int[] VS_TYPES = [15, 16], PS_TYPES = [17, 18];   // DX11VertexSM40/50, DX11PixelSM40/50

    sealed class Unsupported(string m) : Exception(m);
    static readonly Dictionary<string, int> Reasons = new();

    /// <summary>Program pairs translated in this run (hash of both stages' bytecode) → their output prefix.</summary>
    static readonly Dictionary<string, string> translated = new();

    /// <summary>
    /// Key of a vertex/fragment pair: both lengths and two FNV-1a 64 hashes with different seeds. Managed on purpose:
    /// System.Security.Cryptography needs OpenSSL, which the NativeAOT build on Android doesn't have.
    /// </summary>
    static string PairKey(byte[] vs, byte[] ps)
    {
        ulong a = 14695981039346656037UL, b = 0x9E3779B97F4A7C15UL;
        foreach (var part in (byte[][])[vs, ps])
        {
            foreach (var x in part) { a = (a ^ x) * 1099511628211UL; b = (b ^ x) * 0x100000001B3UL + 0x632BE5AB; }
            a = (a ^ 0xFF) * 1099511628211UL;
        }
        return $"{vs.Length}:{ps.Length}:{a:x16}{b:x16}";
    }

    /// <summary>
    /// Converts [files]: serialized files (rewritten in place) and asset bundles ("UnityFS"). Files with type trees
    /// (bundles) are read by them; stripped ones by layouts-2021.3.json or layouts-2022.3.json, by the file's Unity
    /// version. Every serialized file in a bundle is also retargeted to Android, which the player checks before
    /// loading a bundle; bundles without shaders or materials to change only get that, in place.
    /// </summary>
    // Debug: print the GLES3 programs of shaders whose name contains `filter` (type, keywords, bindings, code head).
    public static void Dump(string path, string filter, int max)
    {
        var uf = UnityFile.Load(path);
        foreach (var o in uf.Objects.Where(o => o.ClassId == 48))
        {
            var layout = o.Layout ?? StrippedLayout(uf, "Shader") ?? throw new Exception("no Shader layout");
            var t = TypeTree.Read(o.Data, layout);
            var name = (string)Dct(t["m_ParsedForm"])["m_Name"]!;
            if (!name.Contains(filter)) continue;
            var plats = Lst(t["platforms"]).Select(I).ToList();
            Console.WriteLine($"== {name} platforms {string.Join(",", plats)}");
            if (!plats.Contains(GLES3)) continue;
            var es = ReadEntries(t, GLES3);
            for (int i = 0; i < es.Count && i < max; i++)
            {
                Console.WriteLine($"   head {Convert.ToHexString(es[i].AsSpan(0, Math.Min(48, es[i].Length)))}");
                try
                {
                    var (ty, kws, code, tail) = ParseProg(es[i]);
                    Console.WriteLine($"-- entry {i}: prog type {ty} kws [{string.Join(" ", kws)}] code {code.Length} bytes, tail {tail.Length}");
                    var g = Encoding.UTF8.GetString(code);
                    foreach (var l in g.Split('\n').Where(l => l.Contains("uniform") || l.Contains("#version") || l.Contains("layout") || l.Contains("buffer"))) Console.WriteLine("   " + l.Trim());
                }
                catch
                {
                    try
                    {
                        var (groups, binds) = ParseParams(es[i]);
                        Console.WriteLine($"-- entry {i}: params " + string.Join("; ", groups.Select(x => $"{x.Name}[{x.Size}]")) + " | binds " +
                            string.Join("; ", binds.Select(b => $"{b.Name} k{b.Kind} i{b.Index} s{b.Sampler} d{b.Dim}")));
                    }
                    catch (Exception e) { Console.WriteLine($"-- entry {i}: {es[i].Length} bytes ({e.Message})"); }
                }
            }
        }
    }

    public static void Run(string exe, string work, IEnumerable<string> files)
    {
        Directory.CreateDirectory(work);
        var list = files.ToList();
        for (int fi = 0; fi < list.Count; fi++)
        {
            var path = list[fi];
            Console.WriteLine($"file {fi + 1} of {list.Count}: {Path.GetFileName(path)}");
            if (BundleFile.IsBundle(path)) RunBundle(exe, work, path, fi);
            else
            {
                var uf = UnityFile.Load(path);
                var (changed, summary) = ConvertFile(exe, work, uf, $"f{fi}");
                if (changed) File.WriteAllBytes(path, uf.Save());
                Console.WriteLine($"{path} : {summary}");
            }
        }
    }

    static void RunBundle(string exe, string work, string path, int fi)
    {
        var b = new BundleFile(path);
        var contents = new byte[]?[b.Nodes.Count];
        var edits = new Dictionary<long, byte[]>();
        var retarget = new Dictionary<int, (long rel, byte[] bytes)>();   // the same edits by file, for a rebuild
        bool rebuild = false;
        var notes = new List<string>();
        for (int ni = 0; ni < b.Nodes.Count; ni++)
        {
            var n = b.Nodes[ni];
            if (!n.IsSerialized) continue;
            var types = SerializedClasses(b, n);
            if (types.Contains(48) || types.Contains(21))
            {
                var uf = new UnityFile(b.ReadNode(n));
                var (changed, summary) = ConvertFile(exe, work, uf, $"f{fi}_{ni}");
                notes.Add($"{n.Path}: {summary}");
                if (uf.Target != 13) { uf.Target = 13; changed = true; }
                if (changed) { contents[ni] = uf.Save(); rebuild = true; }
            }
            else if (TargetEdit(b, n) is var (off, bytes)) { edits[off] = bytes; retarget[ni] = (off - n.Offset, bytes); }
        }
        if (rebuild)
            foreach (var (ni, (rel, bytes)) in retarget)
            {
                var data = b.ReadNode(b.Nodes[ni]);
                bytes.CopyTo(data, rel);
                contents[ni] = data;
            }
        if (rebuild) b.SaveRebuilt(path, contents);
        else if (edits.Count > 0) b.SavePatched(path, edits);
        else b.Dispose();
        Console.WriteLine($"{path} : bundle, {(rebuild ? "rebuilt" : edits.Count > 0 ? "retargeted" : "unchanged")}" +
            (notes.Count > 0 ? "; " + string.Join("; ", notes) : ""));
    }

    /// <summary>The class ids of a serialized file's types, read from its metadata only.</summary>
    static HashSet<int> SerializedClasses(BundleFile b, BundleFile.Node n)
    {
        var h = b.Read(n.Offset, Math.Min(n.Size, 64));
        uint version = BinaryPrimitives.ReadUInt32BigEndian(h.AsSpan(8));
        long metaEnd = version >= 22 ? BinaryPrimitives.ReadInt64BigEndian(h.AsSpan(32)) : BinaryPrimitives.ReadUInt32BigEndian(h.AsSpan(12));
        // Parsing the whole metadata is cheap and exact: UnityFile reads types before objects.
        var meta = b.Read(n.Offset, Math.Min(n.Size, metaEnd));
        var padded = new byte[meta.Length + 8]; meta.CopyTo(padded, 0);
        try { return UnityFile.ClassesOf(padded); } catch { return [48, 21]; }
    }

    /// <summary>The edit that retargets a serialized file in a bundle to Android, or null if it already is.</summary>
    static (long, byte[])? TargetEdit(BundleFile b, BundleFile.Node n)
    {
        var h = b.Read(n.Offset, Math.Min(n.Size, 256));
        uint version = BinaryPrimitives.ReadUInt32BigEndian(h.AsSpan(8));
        int p = version >= 22 ? 48 : 20;
        while (h[p] != 0) p++;
        p++;
        if (BitConverter.ToInt32(h, p) == 13) return null;
        return (n.Offset + p, BitConverter.GetBytes(13));
    }

    static readonly Dictionary<string, JsonDocument> layoutDocs = new();

    public static JsonElement? StrippedLayout(UnityFile uf, string cls)
    {
        var name = uf.UnityVersion.StartsWith("2019.4") ? "layouts-2019.4.json" : uf.UnityVersion.StartsWith("2020.") ? "layouts-2020.3.json" : uf.UnityVersion.StartsWith("2021.") ? "layouts-2021.3.json" : uf.UnityVersion.StartsWith("2022.") ? "layouts-2022.3.json" : uf.UnityVersion.StartsWith("2023.") ? "layouts-2023.2.json" : null;
        if (name == null) throw new Exception($"no type layouts for Unity {uf.UnityVersion}");
        if (!layoutDocs.TryGetValue(name, out var doc)) layoutDocs[name] = doc = JsonDocument.Parse(Prep.LayoutsText(name));
        return doc.RootElement.TryGetProperty(cls, out var e) ? e : null;
    }

    /// <summary>Adds GLES3 programs to a file's shaders and turns GPU instancing off on its materials.</summary>
    static (bool changed, string summary) ConvertFile(string exe, string work, UnityFile uf, string tag)
    {
        if (uf.UnityVersion.StartsWith("5.")) return ConvertFile53(exe, work, uf, tag);
        var jobs = new List<string>();
        var sj = new List<IShaderJob>();
        int uninstanced = 0;
        for (int oi = 0; oi < uf.Objects.Count; oi++)
        {
            var o = uf.Objects[oi];
            if (o.ClassId == 21)
            {
                // Instanced variants can't be translated (HLSLcc doesn't take Unity's struct parameters), and a
                // material that asks for them gets no GLES3 program at all. Without instancing it uses the plain ones.
                var ml = o.Layout ?? StrippedLayout(uf, "Material");
                if (ml is not { } mle || !HasChild(mle, "m_EnableInstancingVariants")) continue;
                var m = TypeTree.Read(o.Data, mle);
                if (m["m_EnableInstancingVariants"] is true) { m["m_EnableInstancingVariants"] = false; o.Data = TypeTree.Write(m, mle); uninstanced++; }
                continue;
            }
            if (o.ClassId != 48) continue;
            var layout = o.Layout ?? StrippedLayout(uf, "Shader") ?? throw new Exception("no Shader layout");
            var jtag = $"{tag}_{oi}_{o.PathId & 0xffffffff:x}";
            IShaderJob j = uf.UnityVersion.StartsWith("2019.") || uf.UnityVersion.StartsWith("2020.") ? new ShaderJob2020(o, layout, work, jtag) : new ShaderJob(o, layout, work, jtag);
            if (j.Plan(jobs)) sj.Add(j);
        }
        string mats = uninstanced > 0 ? $", {uninstanced} materials without GPU instancing" : "";
        if (sj.Count == 0) return (uninstanced > 0, "no D3D11-only shaders" + mats);
        RunJobs(exe, Path.Combine(work, $"jobs_{tag}"), jobs);
        int tot = 0, bad = 0;
        foreach (var j in sj)
        {
            var (made, failed) = j.Finish();
            tot += made; bad += failed;
            if (failed > 0) Console.WriteLine($"   {j.Name} : {failed} variants failed ({string.Join(", ", Reasons.Select(r => $"{r.Key} x{r.Value}"))})");
            Reasons.Clear();
        }
        return (true, $"{sj.Count} shaders, {tot} GLES3 variants, {bad} failed" + mats);
    }

    static bool HasChild(JsonElement n, string name)
    {
        foreach (var c in n[4].EnumerateArray()) if (c[1].GetString() == name) return true;
        return false;
    }

    // ---- helpers ----------------------------------------------------------------------------------------------
    static D Dct(object? o) => (D)o!;
    static L Lst(object? o) => o is byte[] b ? b.Select(x => (object?)x).ToList() : (L)o!;
    static int I(object? o) => Convert.ToInt32(o);
    static int I32(byte[] b, int p) => BinaryPrimitives.ReadInt32LittleEndian(b.AsSpan(p));
    static uint U32(byte[] b, int p) => BinaryPrimitives.ReadUInt32LittleEndian(b.AsSpan(p));
    static int[] Kw(object? list) => Lst(list).Select(I).ToArray();
    static int Find(byte[] b, string s) => b.AsSpan().IndexOf(Encoding.ASCII.GetBytes(s));

    sealed class Bytes
    {
        readonly MemoryStream ms = new();
        public Bytes I(params int[] v) { foreach (var x in v) ms.Write(BitConverter.GetBytes(x)); return this; }
        public Bytes U(params uint[] v) { foreach (var x in v) ms.Write(BitConverter.GetBytes(x)); return this; }
        public Bytes H(params ushort[] v) { foreach (var x in v) ms.Write(BitConverter.GetBytes(x)); return this; }
        public Bytes B(byte[] b) { ms.Write(b); return this; }
        public Bytes S(string s) { var b = Encoding.UTF8.GetBytes(s); I(b.Length); ms.Write(b); Pad(); return this; }
        public Bytes Pad() { while (ms.Length % 4 != 0) ms.WriteByte(0); return this; }
        public int Length => (int)ms.Length;
        public byte[] Get() => ms.ToArray();
    }

    // ---- blob entries -----------------------------------------------------------------------------------------
    static List<byte[]> ReadEntries(D t, int plat)
    {
        int pi = Lst(t["platforms"]).FindIndex(x => I(x) == plat);
        var blob = (byte[])t["compressedBlob"]!;
        var offs = Lst(Lst(t["offsets"])[pi]); var cl = Lst(Lst(t["compressedLengths"])[pi]); var dl = Lst(Lst(t["decompressedLengths"])[pi]);
        var segs = new List<byte[]>();
        for (int i = 0; i < offs.Count; i++)
        {
            var o = (int)Convert.ToInt64(offs[i]); int c = I(cl[i]), d = I(dl[i]);
            var outb = new byte[d];
            if (LZ4Codec.Decode(blob, o, c, outb, 0, d) != d) throw new Exception("shader blob doesn't decompress");
            segs.Add(outb);
        }
        int n = I32(segs[0], 0);
        var entries = new List<byte[]>(n);
        for (int i = 0; i < n; i++)
        {
            int o = I32(segs[0], 4 + 12 * i), l = I32(segs[0], 8 + 12 * i), s = I32(segs[0], 12 + 12 * i);
            entries.Add(segs[s].AsSpan(o, l).ToArray());
        }
        return entries;
    }

    static List<byte[]> PackEntries(List<byte[]> entries, int segLimit = 8 << 20)
    {
        // entries -> list of segments; segment 0 starts with the index table (offset, length, segment)
        int tableLen = 4 + 12 * entries.Count;
        var segs = new List<MemoryStream> { new() };
        var idx = new List<(int, int, int)>();
        int cur = tableLen, curSeg = 0;
        foreach (var e in entries)
        {
            if (cur > tableLen * (curSeg == 0 ? 1 : 0) && cur + e.Length > segLimit) { segs.Add(new MemoryStream()); curSeg++; cur = 0; }
            idx.Add((cur, e.Length, curSeg)); segs[curSeg].Write(e); cur += e.Length;
        }
        var head = new Bytes().I(entries.Count);
        foreach (var (a, b, c) in idx) head.I(a, b, c);
        var result = segs.Select(s => s.ToArray()).ToList();
        result[0] = [.. head.Get(), .. result[0]];
        return result;
    }

    static (string, int) RStr(byte[] b, int p)
    {
        int n = I32(b, p);
        return (Encoding.UTF8.GetString(b, p + 4, n), (p + 4 + n + 3) & ~3);
    }

    static (int type, List<string> kws, byte[] code, byte[] tail) ParseProg(byte[] b)
    {
        int ptype = I32(b, 4), nkw = I32(b, 24), p = 28;
        var kws = new List<string>();
        for (int i = 0; i < nkw; i++) { var (s, np) = RStr(b, p); kws.Add(s); p = np; }
        int cl = I32(b, p);
        var code = b.AsSpan(p + 4, cl).ToArray();
        p = (p + 4 + cl + 3) & ~3;
        return (ptype, kws, code, b[p..]);
    }

    static byte[] WriteProg(int ptype, IEnumerable<string> kws, byte[] code, byte[] tail)
    {
        var k = kws.ToList();
        var o = new Bytes().I(VERSION, ptype, 0, 0, 0, 0, k.Count);
        foreach (var s in k) o.S(s);
        return o.I(code.Length).B(code).Pad().B(tail).Get();
    }

    // Parameter entry: groups (constant buffers; group 0 has no name) and bindings.
    sealed record Param(string Name, int Type, int Rows, int Cols, int Matrix, int Array, int Offset);
    sealed record Group(string Name, int Size, List<Param> Params);
    sealed record Bind(string Name, int Kind, int Index, int Sampler, int Dim);

    static (List<Group>, List<Bind>) ParseParams(byte[] b)
    {
        int p = 4, ng = I32(b, p); p += 4;
        var groups = new List<Group>();
        for (int g = 0; g < ng; g++)
        {
            string name; (name, p) = RStr(b, p);
            int size = I32(b, p), np = I32(b, p + 4); p += 8;
            var ps = new List<Param>();
            for (int i = 0; i < np; i++)
            {
                string pn; (pn, p) = RStr(b, p);
                ps.Add(new Param(pn, I32(b, p), I32(b, p + 4), I32(b, p + 8), I32(b, p + 12), I32(b, p + 16), I32(b, p + 20)));
                p += 24;
            }
            int ns = I32(b, p); p += 4;
            if (ns != 0) throw new Unsupported("struct params not supported");
            groups.Add(new Group(name, size, ps));
        }
        int nb = I32(b, p); p += 4;
        var binds = new List<Bind>();
        for (int i = 0; i < nb; i++)
        {
            string bn; (bn, p) = RStr(b, p);
            int kind = I32(b, p), index = I32(b, p + 4); p += 8;
            if (kind == 0) { binds.Add(new Bind(bn, kind, index, I32(b, p), I32(b, p + 4))); p += 8; }
            else { binds.Add(new Bind(bn, kind, index, I32(b, p), 0)); p += 4; }
        }
        return (groups, binds);
    }

    static byte[] WriteParams(List<Group> groups, List<Bind> binds)
    {
        var o = new Bytes().I(VERSION, groups.Count);
        foreach (var g in groups)
        {
            o.S(g.Name).I(g.Size, g.Params.Count);
            foreach (var q in g.Params) o.S(q.Name).I(q.Type, q.Rows, q.Cols, q.Matrix, q.Array, q.Offset);
            o.I(0);
        }
        o.I(binds.Count);
        foreach (var d in binds)
        {
            o.S(d.Name).I(d.Kind, d.Index);
            if (d.Kind == 0) o.I(d.Sampler, d.Dim); else o.I(d.Sampler);
        }
        return o.Get();
    }

    // ---- reflection (RDEF) from Unity's parameters --------------------------------------------------------------
    static readonly Dictionary<int, int> SVT = new() { [0] = 3, [1] = 2, [2] = 1, [3] = 3, [4] = 2, [5] = 19 };   // Unity param type -> D3D_SHADER_VARIABLE_TYPE
    static readonly Dictionary<int, int> TEXDIM = new() { [2] = 4, [3] = 8, [4] = 9, [5] = 5, [6] = 10 };       // Unity TextureDimension -> D3D_SRV_DIMENSION

    sealed class Cb { public int Size; public OrderedDictionary<string, Param> Vars = new(); }
    sealed record StageParamsT(OrderedDictionary<string, Cb> Cbs, Dictionary<string, int> CbBind, OrderedDictionary<string, Bind> Tex);

    static StageParamsT StageParams(byte[] entry, D common, Dictionary<int, string> names)
    {
        // Everything a stage's code can reference: its parameter entry plus the pass's common parameters.
        var (groups, binds) = ParseParams(entry);
        var cbs = new OrderedDictionary<string, Cb>();
        foreach (var g in groups.Where(g => g.Name != ""))
        {
            var c = new Cb { Size = g.Size };
            foreach (var q in g.Params) c.Vars[q.Name] = q;
            cbs[g.Name] = c;
        }
        var cbbind = new Dictionary<string, int>();
        foreach (var d in binds.Where(d => d.Kind == 1)) cbbind[d.Name] = d.Index;
        var tex = new OrderedDictionary<string, Bind>();
        foreach (var d in binds.Where(d => d.Kind == 0)) tex[d.Name] = d;
        foreach (var cbo in Lst(common["m_ConstantBuffers"]))
        {
            var cb = Dct(cbo);
            var n = names[I(cb["m_NameIndex"])];
            if (!cbs.TryGetValue(n, out var c)) cbs[n] = c = new Cb { Size = I(cb["m_Size"]) };
            c.Size = Math.Max(c.Size, I(cb["m_Size"]));
            foreach (var vo in Lst(cb["m_VectorParams"]))
            {
                var v = Dct(vo); var vn = names[I(v["m_NameIndex"])];
                c.Vars.TryAdd(vn, new Param(vn, I(v["m_Type"]), 1, I(v["m_Dim"]), 0, I(v["m_ArraySize"]), I(v["m_Index"])));
            }
            foreach (var vo in Lst(cb["m_MatrixParams"]))
            {
                var v = Dct(vo); var vn = names[I(v["m_NameIndex"])];
                c.Vars.TryAdd(vn, new Param(vn, I(v["m_Type"]), I(v["m_RowCount"]), v.TryGetValue("m_ColumnCount", out var cc) ? I(cc) : 4, 1,
                    I(v["m_ArraySize"]), I(v["m_Index"])));
            }
        }
        foreach (var bo in Lst(common["m_ConstantBufferBindings"])) { var b = Dct(bo); cbbind.TryAdd(names[I(b["m_NameIndex"])], I(b["m_Index"])); }
        foreach (var to in Lst(common["m_TextureParams"]))
        {
            var tp = Dct(to); var n = names[I(tp["m_NameIndex"])];
            tex.TryAdd(n, new Bind(n, 0, I(tp["m_Index"]), I(tp["m_SamplerIndex"]), (I(tp["m_Dim"]) << 1) | (Convert.ToBoolean(tp["m_MultiSampled"]) ? 1 : 0)));
        }
        return new StageParamsT(cbs, cbbind, tex);
    }

    static byte[] BuildRdef(StageParamsT sp, int major)
    {
        var cbl = sp.Cbs.Where(kv => sp.CbBind.ContainsKey(kv.Key)).ToList();
        var strings = new MemoryStream(); var soff = new Dictionary<string, int>();
        uint S(string x)
        {
            if (!soff.TryGetValue(x, out var o)) { soff[x] = o = (int)strings.Length; strings.Write(Encoding.UTF8.GetBytes(x)); strings.WriteByte(0); }
            return (uint)o;
        }
        var binds = new List<(string name, uint[] rest)>();
        var used = new HashSet<int>();
        foreach (var (n, d) in sp.Tex.OrderBy(kv => kv.Value.Index))
        {
            int dim = d.Dim >> 1, ms = d.Dim & 1;
            int rd = dim == 2 && ms != 0 ? 6 : TEXDIM.GetValueOrDefault(dim, 4);
            binds.Add((n, [2, 5, (uint)rd, ms == 0 ? 0xFFFFFFFF : 0, (uint)d.Index, 1, 0xC]));
            int si = d.Sampler;
            if (si >= 0 && si < 16 && used.Add(si)) binds.Add(("sampler" + n, [3, 0, 0, 0, (uint)si, 1, 0]));
        }
        foreach (var (n, _) in cbl) binds.Add((n, [0, 0, 0, 0, (uint)sp.CbBind[n], 1, 1]));
        int varWords = major >= 5 ? 10 : 6;
        // layout: header(28) | bindings | cbs | vars | types | strings
        int hdr = 28, boff = hdr, coff = boff + 32 * binds.Count, voff = coff + 24 * cbl.Count;
        int nvars = cbl.Sum(kv => kv.Value.Vars.Count), toff = voff + 4 * varWords * nvars;
        uint stroff = (uint)(toff + 16 * nvars);
        var ob = new Bytes(); var oc = new Bytes(); var ov = new Bytes(); var ot = new Bytes();
        foreach (var (name, rest) in binds) ob.U(stroff + S(name)).U(rest);
        int vi = 0;
        foreach (var (n, c) in cbl)
        {
            var vs = c.Vars.Values.OrderBy(q => q.Offset).ToList();
            oc.U(stroff + S(n), (uint)vs.Count, (uint)(voff + 4 * varWords * vi), (uint)c.Size, 0, 0);
            foreach (var q in vs)
            {
                int elems = Math.Max(q.Array, 0), cls, size;
                if (q.Matrix != 0) { cls = 3; size = 16 * q.Cols * Math.Max(elems, 1); }
                else { cls = q.Cols > 1 ? 1 : 0; size = 16 * (Math.Max(elems, 1) - 1) + 4 * q.Cols; }
                uint ti = (uint)(toff + 16 * vi);
                ov.U(stroff + S(q.Name), (uint)q.Offset, (uint)size, 2, ti, 0);
                if (varWords == 10) ov.U(0xFFFFFFFF, 0, 0xFFFFFFFF, 0);
                ot.H((ushort)cls, (ushort)SVT.GetValueOrDefault(q.Type, 3), (ushort)q.Rows, (ushort)q.Cols, (ushort)elems, 0).U(0);
                vi++;
            }
        }
        var body = new Bytes().U((uint)cbl.Count, cbl.Count > 0 ? (uint)coff : 0, (uint)binds.Count, (uint)boff, 0, 0x100, stroff + S("shaderxlat"));
        body.B(ob.Get()).B(oc.Get()).B(ov.Get()).B(ot.Get()).B(strings.ToArray()).Pad();
        return body.Get();
    }

    static byte[] DxbcWithRdef(byte[] code, byte[] rdef)
    {
        int i = Find(code, "DXBC"); int size = (int)U32(code, i + 24);
        var d = code.AsSpan(i, size).ToArray();
        int n = (int)U32(d, 28);
        var chunks = new List<(byte[] tag, byte[] body)>();
        for (int k = 0; k < n; k++)
        {
            int o = (int)U32(d, 32 + 4 * k), ln = (int)U32(d, o + 4);
            var tag = d.AsSpan(o, 4).ToArray();
            if (Encoding.ASCII.GetString(tag) != "RDEF") chunks.Add((tag, d.AsSpan(o + 8, ln).ToArray()));
        }
        chunks.Insert(0, (Encoding.ASCII.GetBytes("RDEF"), rdef));
        int head = 32 + 4 * chunks.Count;
        var outb = new Bytes(); var offs = new List<uint>();
        foreach (var (tag, body) in chunks) { offs.Add((uint)(head + outb.Length)); outb.B(tag).U((uint)body.Length).B(body); }
        int total = head + outb.Length;
        return new Bytes().B(d[..20]).U(1, (uint)total, (uint)chunks.Count).U([.. offs]).B(outb.Get()).Get();
    }

    static readonly HashSet<uint> UNSUPPORTED_OPS = [0x9C, 0x9D, 0x9E, 0x9F, 0xA0, 0xA1, 0xA2];   // UAVs, raw/structured buffers, TGSM

    static void CheckSupported(byte[] code)
    {
        // Structured/raw buffers and UAVs need GLES 3.1 storage buffers; HLSLcc also needs reflection Unity does not
        // keep for them. Such variants are left out.
        var d = code[Find(code, "DXBC")..];
        int n = (int)U32(d, 28);
        for (int k = 0; k < n; k++)
        {
            int o = (int)U32(d, 32 + 4 * k);
            var tag = Encoding.ASCII.GetString(d, o, 4);
            if (tag != "SHDR" && tag != "SHEX") continue;
            int ln = (int)U32(d, o + 4), count = ln / 4;
            uint Tok(int x) => U32(d, o + 8 + 4 * x);
            int p = 2;
            while (p < Math.Min(count, (int)Tok(1)))
            {
                uint t = Tok(p), op = t & 0x7FF;
                if (UNSUPPORTED_OPS.Contains(op)) throw new Unsupported($"unsupported declaration 0x{op:x}");
                int size = op == 0x35 ? (int)Tok(p + 1) : (int)((t >> 24) & 0x7F);
                if (size == 0) break;
                p += size;
            }
        }
    }

    static int ShaderMajor(byte[] code)
    {
        var d = code[Find(code, "DXBC")..];
        int n = (int)U32(d, 28);
        for (int k = 0; k < n; k++)
        {
            int o = (int)U32(d, 32 + 4 * k);
            var tag = Encoding.ASCII.GetString(d, o, 4);
            if (tag == "SHDR" || tag == "SHEX") return (int)((U32(d, o + 8) >> 4) & 0xF);
        }
        return 4;
    }

    // ---- per shader -------------------------------------------------------------------------------------------
    static D? Choose(List<D> variants, HashSet<int> state)
    {
        // variant whose keyword set is the largest subset of the state (Unity picks the closest match)
        D? best = null; int bestN = -1;
        foreach (var v in variants)
        {
            var k = Kw(v["m_KeywordIndices"]).ToHashSet();
            if (k.IsSubsetOf(state) && (best == null || k.Count > bestN)) { best = v; bestN = k.Count; }
        }
        return best;
    }

    sealed record Combo(int[] Eff, D V, D F, (int, int, long, long) Key);

    sealed class ShaderJob(UnityFile.Obj obj, JsonElement layout, string work, string tag) : IShaderJob
    {
        readonly D t = TypeTree.Read(obj.Data, layout);
        readonly Dictionary<(int, int, long, long), string> pairs = new();   // (vs blob, ps blob, pass key) -> job prefix
        readonly List<(D pass, List<Combo> combos)> passes = new();
        List<byte[]> e4 = new();
        public string Name => (string)Dct(t["m_ParsedForm"])["m_Name"]!;

        static List<D> Sub3(D prog) { var l = Lst(prog["m_PlayerSubPrograms"]); return l.Count > 0 ? Lst(l[3]).Select(Dct).ToList() : new(); }

        public bool Plan(List<string> jobs)
        {
            var plats = Lst(t["platforms"]).Select(I).ToList();
            if (!plats.Contains(D3D11) || plats.Contains(GLES3)) return false;
            e4 = ReadEntries(t, D3D11);
            var pf = Dct(t["m_ParsedForm"]);
            foreach (var ss in Lst(pf["m_SubShaders"]).Select(Dct))
                foreach (var p in Lst(ss["m_Passes"]).Select(Dct))
                {
                    D pv = Dct(p["progVertex"]), pfr = Dct(p["progFragment"]);
                    if (new[] { "progGeometry", "progHull", "progDomain" }.Any(k =>
                        { var l = Lst(Dct(p[k])["m_PlayerSubPrograms"]); return l.Count > 0 && l.Any(x => Lst(x).Count > 0); }))
                        continue;
                    var vsub = Sub3(pv); var psub = Sub3(pfr);
                    var vlist = vsub.Select((s, i) => (i, s)).Where(x => VS_TYPES.Contains(I(x.s["m_GpuProgramType"]))).ToList();
                    var plist = psub.Select((s, i) => (i, s)).Where(x => PS_TYPES.Contains(I(x.s["m_GpuProgramType"]))).ToList();
                    if (vlist.Count == 0 || plist.Count == 0) continue;
                    var vsVars = vlist.Select(x => x.s).ToList(); var psVars = plist.Select(x => x.s).ToList();
                    var states = new Dictionary<string, int[]>();
                    void AddState(IEnumerable<int> kw) { var a = kw.Distinct().Order().ToArray(); states.TryAdd(string.Join(",", a), a); }
                    foreach (var s in vsVars) AddState(Kw(s["m_KeywordIndices"]));
                    foreach (var s in psVars) AddState(Kw(s["m_KeywordIndices"]));
                    if (vsVars.Count * psVars.Count <= MAX_PAIRS)
                        foreach (var a in vsVars) foreach (var b in psVars) AddState(Kw(a["m_KeywordIndices"]).Concat(Kw(b["m_KeywordIndices"])));
                    var vpbi = Lst(Lst(pv["m_ParameterBlobIndices"])[3]).Select(x => Convert.ToInt64(x)).ToList();
                    var ppbi = Lst(Lst(pfr["m_ParameterBlobIndices"])[3]).Select(x => Convert.ToInt64(x)).ToList();
                    var vidx = vlist.ToDictionary(x => x.s, x => x.i, ReferenceEqualityComparer.Instance);
                    var pidx = plist.ToDictionary(x => x.s, x => x.i, ReferenceEqualityComparer.Instance);
                    var combos = new List<Combo>(); var seen = new HashSet<string>();
                    foreach (var st in states.Values.OrderBy(x => x.Length).ThenBy(x => x, Lexi.Instance))
                    {
                        var set = st.ToHashSet();
                        var v = Choose(vsVars, set); var f = Choose(psVars, set);
                        if (v == null || f == null) continue;
                        var key = (I(v["m_BlobIndex"]), I(f["m_BlobIndex"]), vpbi[vidx[v]], ppbi[pidx[f]]);
                        var eff = Kw(v["m_KeywordIndices"]).Concat(Kw(f["m_KeywordIndices"])).Distinct().Order().ToArray();
                        if (!seen.Add(string.Join(",", eff) + "|" + key)) continue;
                        combos.Add(new Combo(eff, v, f, key));
                    }
                    var names = new Dictionary<int, string>();
                    foreach (var kv in Lst(p["m_NameIndices"]).Select(Dct)) names[I(kv["second"])] = (string)kv["first"]!;
                    foreach (var c in combos)
                    {
                        if (pairs.ContainsKey(c.Key)) continue;
                        var pre = Path.Combine(work, $"{tag}_{pairs.Count}");
                        pairs[c.Key] = pre;
                        if (GlesOverrides.For(Name) is { } ov)
                        {
                            File.WriteAllText(pre + ".glsl", ov.glsl.Replace("\r\n", "\n"));
                            File.WriteAllText(pre + ".json", ov.json);
                            continue;
                        }
                        var vcode = ParseProg(e4[c.Key.Item1]).code; var fcode = ParseProg(e4[c.Key.Item2]).code;
                        try
                        {
                            foreach (var (code, entry, common, suffix) in new[] {
                                         (vcode, e4[(int)c.Key.Item3], Dct(pv["m_CommonParameters"]), ".vs"),
                                         (fcode, e4[(int)c.Key.Item4], Dct(pfr["m_CommonParameters"]), ".ps") })
                            {
                                if (Environment.GetEnvironmentVariable("GLES3_DXBC") is { } dx && Name.Contains(dx))   // debug: keep the bytecode, skip translation
                                    { File.WriteAllBytes(pre + suffix + ".dxbc", code); continue; }
                                CheckSupported(code);
                                var sp = StageParams(entry, common, names);
                                File.WriteAllBytes(pre + suffix, DxbcWithRdef(code, BuildRdef(sp, ShaderMajor(code))));
                            }
                        }
                        catch (Unsupported ux)
                        {
                            Reasons[ux.Message] = Reasons.GetValueOrDefault(ux.Message) + 1;
                            if (Environment.GetEnvironmentVariable("GLES3_KW") != null)
                            {
                                var kn = Lst(Dct(t["m_ParsedForm"])["m_KeywordNames"]).Select(x => (string)x!).ToList();
                                foreach (var k in c.Eff) { var nm = k < kn.Count ? kn[k] : k.ToString(); Reasons["kw " + nm] = Reasons.GetValueOrDefault("kw " + nm) + 1; }
                            }
                            // struct parameters (GPU instancing) or storage buffers: left out, counted as failed
                            continue;
                        }
                        // Bundles share shaders: the same pair of programs is translated once per run.
                        var hash = PairKey(File.ReadAllBytes(pre + ".vs"), File.ReadAllBytes(pre + ".ps"));
                        if (translated.TryGetValue(hash, out var earlier)) { pairs[c.Key] = earlier; File.Delete(pre + ".vs"); File.Delete(pre + ".ps"); continue; }
                        translated[hash] = pre;
                        jobs.Add($"{pre}.vs\t{pre}.ps\t{pre}");
                    }
                    passes.Add((p, combos));
                }
            return passes.Count > 0;
        }

        public (int made, int failed) Finish()
        {
            var pf = Dct(t["m_ParsedForm"]);
            var kwnames = Lst(pf["m_KeywordNames"]).Select(x => (string)x!).ToList();
            var name = (string)pf["m_Name"]!;
            var entries = new List<byte[]>(); var paramIx = new Dictionary<string, int>();
            int failed = 0, made = 0;
            var subLayout = TypeTree.Element(TypeTree.Element(Find(layout, "m_PlayerSubPrograms")));
            var hashNode = Find(layout, "m_EditorDataHash");
            JsonElement? hashLayout = hashNode.ValueKind == JsonValueKind.Undefined ? null : TypeTree.Element(hashNode);   // gone in Unity 2023
            foreach (var (p, combos) in passes)
            {
                D pv = Dct(p["progVertex"]), pfr = Dct(p["progFragment"]);
                var subs = new List<(D sub, int pix)>();
                foreach (var c in combos)
                {
                    var pre = pairs[c.Key];
                    if (!File.Exists(pre + ".glsl")) { failed++; continue; }
                    var glsl = File.ReadAllBytes(pre + ".glsl");
                    if (FlipY.IsMatch(name)) glsl = FlipYFix(glsl);
                    glsl = FixShadowCaster(glsl);
                    glsl = MatchInterpolation(glsl);
                    if (name == COLLECTOR) glsl = FixShadowCollector(glsl);
                    glsl = FixGrabUv(glsl);
                    using var refl = JsonDocument.Parse(File.ReadAllBytes(pre + ".json"));
                    var prm = GlesParams(refl.RootElement, Encoding.UTF8.GetString(glsl));
                    var pk = Convert.ToBase64String(prm);
                    if (!paramIx.ContainsKey(pk)) { paramIx[pk] = entries.Count; entries.Add(prm); }
                    var tail = ParseProg(e4[c.Key.Item1]).tail;
                    int mask = tail.Length >= 4 ? I32(tail, 0) : 0;
                    entries.Add(WriteProg(GLES3_TYPE, c.Eff.Select(k => kwnames[k]), glsl, new Bytes().I(mask, 0).Get()));
                    var sub = Dct(TypeTree.Default(subLayout));
                    sub["m_BlobIndex"] = (uint)(entries.Count - 1);
                    sub["m_KeywordIndices"] = c.Eff.Select(k => (object?)(ushort)k).ToList();
                    // A shader built with "#pragma target 5.0" claims geometry, tessellation and compute even in programs
                    // that use none; GLES 3.0 has none of them, so Unity would reject the subshader and use the fallback.
                    // The translated programs only ever need the basic set (base, derivatives, interpolators, 2D arrays,
                    // instance ID); variants that need storage buffers were left out above.
                    sub["m_ShaderRequirements"] = (Convert.ToInt64(c.V["m_ShaderRequirements"]) | Convert.ToInt64(c.F["m_ShaderRequirements"])) & 0x3F;
                    sub["m_GpuProgramType"] = (sbyte)GLES3_TYPE;
                    subs.Add((sub, paramIx[pk]));
                    made++;
                }
                var vSubs = Lst(Lst(pv["m_PlayerSubPrograms"])[3]); var vPbi = Lst(Lst(pv["m_ParameterBlobIndices"])[3]);
                foreach (var (sub, pix) in subs) { vSubs.Add(sub); vPbi.Add((uint)pix); }
                if (subs.Count > 0)
                {
                    // The program's common parameters are merged into every subprogram, GLES3 ones included, and hold
                    // D3D11 constant buffers, which make the player reject the GLES3 parameters. Unity's own
                    // multi-platform shaders keep them empty. Clearing them leaves the D3D11 programs incomplete,
                    // which does not matter on Android.
                    var common = Dct(pv["m_CommonParameters"]);
                    foreach (var k in common.Keys.ToList()) common[k] = new L();
                    // Unity 2022 keeps a keyword mask per stage, merged here; 2021 has one per pass (nothing to do).
                    if (pv.ContainsKey("m_SerializedKeywordStateMask"))
                        pv["m_SerializedKeywordStateMask"] = Kw(pv["m_SerializedKeywordStateMask"]).Concat(Kw(pfr["m_SerializedKeywordStateMask"]))
                            .Distinct().Order().Select(x => (object?)(ushort)x).ToList();
                    var pp = p.ContainsKey("m_Platforms") ? Lst(p["m_Platforms"]) : null;   // per-pass list gone in Unity 2023
                    if (pp != null && !pp.Any(x => I(x) == GLES3))
                    {
                        p["m_Platforms"] = p["m_Platforms"] is byte[] pb ? [.. pb, (byte)GLES3] : pp.Append((object?)GLES3).ToList();
                        if (hashLayout is JsonElement hl) Lst(p["m_EditorDataHash"]).Add(TypeTree.Default(hl));
                    }
                }
            }
            if (made == 0) return (0, failed);
            var segs = PackEntries(entries);
            var blob = new MemoryStream(); blob.Write((byte[])t["compressedBlob"]!);
            var offs = new L(); var cls = new L(); var dls = new L();
            foreach (var sg in segs)
            {
                var c = new byte[LZ4Codec.MaximumOutputSize(sg.Length)];
                int n = LZ4Codec.Encode(sg, 0, sg.Length, c, 0, c.Length, LZ4Level.L09_HC);
                offs.Add((uint)blob.Length); cls.Add((uint)n); dls.Add((uint)sg.Length);
                blob.Write(c, 0, n);
            }
            Lst(t["platforms"]).Add((uint)GLES3); Lst(t["offsets"]).Add(offs); Lst(t["compressedLengths"]).Add(cls);
            Lst(t["decompressedLengths"]).Add(dls); t["compressedBlob"] = blob.ToArray();
            Lst(t["stageCounts"]).Add((uint)1);
            obj.Data = TypeTree.Write(t, layout);
            return (made, failed);
        }

        static JsonElement Find(JsonElement n, string name)
        {
            foreach (var c in n[4].EnumerateArray())
            {
                if (c[1].GetString() == name) return c;
                var r = Find(c, name);
                if (r.ValueKind != JsonValueKind.Undefined) return r;
            }
            return default;
        }
    }

    sealed class Lexi : IComparer<int[]>
    {
        public static readonly Lexi Instance = new();
        public int Compare(int[]? a, int[]? b)
        {
            for (int i = 0; i < Math.Min(a!.Length, b!.Length); i++) if (a[i] != b[i]) return a[i].CompareTo(b[i]);
            return a.Length.CompareTo(b.Length);
        }
    }

    // ---- GLSL rewrites (bytes as Latin-1 text, so they round-trip exactly) ---------------------------------------
    static string Txt(byte[] b) => Encoding.Latin1.GetString(b);
    static byte[] Bin(string s) => Encoding.Latin1.GetBytes(s);

    // Unity's Post Processing package flips texture coordinates in its full-screen passes when compiled for D3D
    // (UNITY_UV_STARTS_AT_TOP), which turns the picture upside down on GL. Flipping the output position in the
    // vertex stage as well makes every pass consistent again. Effects games add to it (RoR2's
    // Hidden/PostProcess/RampFog) share that vertex code. FLIP_Y_SHADERS (a regex) overrides which shaders.
    // Passes that take their flip from _UVTransform (Uber, FinalPass) get it from the running player.
    static readonly Regex FlipY = new(Environment.GetEnvironmentVariable("FLIP_Y_SHADERS") ?? "^Hidden/PostProcess(ing)?/");

    static byte[] FlipYFix(byte[] glsl)
    {
        var s = Txt(glsl);
        int v0 = s.IndexOf("#ifdef VERTEX", StringComparison.Ordinal), v1 = s.IndexOf("#endif\n#ifdef FRAGMENT", StringComparison.Ordinal);
        var vs = s[v0..v1];
        if (vs.Contains("_UVTransform")) return glsl;
        int at = vs.IndexOf("void main()", StringComparison.Ordinal);
        if (at >= 0) vs = vs[..at] + "void xlat_main()" + vs[(at + "void main()".Length)..];
        vs += "void main()\n{\n    xlat_main();\n    gl_Position.y = -gl_Position.y;\n}\n";
        return Bin(s[..v0] + vs + s[v1..]);
    }

    // Shadow casters compiled for D3D (reversed depth) keep the depth bias only when it is negative and clamp depth
    // towards +w. The GL player sends a positive bias and its near plane is -w; rewritten to clamp(bias / w, 0, 1)
    // and max(-w, z).
    static readonly Regex ShadowBias = new(@"(= unity_LightShadowBias\.x / \w+\.w;\s*(\w+)\.x = )min\(\2\.x, 0\.0\);\s*\2\.x = max\(\2\.x, -1\.0\);");
    static readonly Regex ShadowPancake = new(@"= min\((\w+)\.w, (\w+(?:\.z)?)\);");

    static byte[] FixShadowCaster(byte[] glsl)
    {
        var s = Txt(glsl);
        int v0 = s.IndexOf("#ifdef VERTEX", StringComparison.Ordinal), v1 = s.IndexOf("#endif\n#ifdef FRAGMENT", StringComparison.Ordinal);
        var vs = s[v0..v1];
        if (!vs.Contains("gl_Position.z = unity_LightShadowBias.y")) return glsl;
        vs = ShadowBias.Replace(vs, "${1}clamp(${2}.x, 0.0, 1.0);");
        int n = ShadowPancake.Matches(vs).Count;
        vs = ShadowPancake.Replace(vs, "= max(-${1}.w, ${2});");
        if (n != 1) Console.WriteLine($"  warning: shadow caster depth clamp not found once ({n})");
        return Bin(s[..v0] + vs + s[v1..]);
    }

    // HLSLcc writes flat/centroid on the fragment inputs only; GLSL ES needs the vertex outputs to match or the
    // program doesn't link (Hidden/UIElements/EditorUIE). The fragment stage's qualifiers are copied to the outputs.
    static readonly Regex InterpIn = new(@"^((?:flat|centroid)(?: (?:flat|centroid))*) in ((?:\w+ )*?)(\w+);", RegexOptions.Multiline);

    static byte[] MatchInterpolation(byte[] glsl)
    {
        var s = Txt(glsl);
        int v0 = s.IndexOf("#ifdef VERTEX", StringComparison.Ordinal), f0 = s.IndexOf("#ifdef FRAGMENT", StringComparison.Ordinal);
        if (v0 < 0 || f0 < v0) return glsl;
        string vs = s[v0..f0], fs = s[f0..];
        bool any = false;
        foreach (Match m in InterpIn.Matches(fs))
        {
            string qual = m.Groups[1].Value, name = m.Groups[3].Value;
            vs = Regex.Replace(vs, @"^(?!" + Regex.Escape(qual) + @" )out ((?:\w+ )*?" + Regex.Escape(name) + ";)", qual + " out $1", RegexOptions.Multiline);
            any = true;
        }
        return any ? Bin(s[..v0] + vs + fs) : glsl;
    }

    // GrabPass/screen UVs compiled for D3D use ComputeGrabScreenPos, which scales Y by -1 when
    // UNITY_UV_STARTS_AT_TOP is set (baked at compile time). On GL that samples the grabbed picture upside down:
    // BlendModes' Grab/UnifiedGrab shaders compute it in the fragment (ndc.y = (clip.y/w + 1) * 0.5, then
    // 1 - ndc.y), Sprite Color FX and BlendModes' Extra shaders in the vertex (clip.xy * (1, -1) + w), and the
    // glass/refraction variants flip a ComputeScreenPos result with (1, -1) + (0, 1). Only shaders that sample
    // the grab texture (_GrabTexture, or BlendModes' shared _BmSharedGT) are touched.
    static readonly Regex GrabFlipFrag = new(@"(\w+)\.z = \(-\1\.y\) \* 0\.5 \+ 1\.0;");
    static readonly Regex GrabFlipVert = new(@"(\w+)\.xy = (\w+)\.xy \* vec2\(1\.0, -1\.0\) \+ \2\.ww;");
    static readonly Regex GrabFlipScreen = new(@"(\w+)\.xy = (vs_TEXCOORD\d+)\.xy \* vec2\(1\.0, -1\.0\) \+ vec2\(0\.0, 1\.0\);");

    static byte[] FixGrabUv(byte[] glsl)
    {
        var s = Txt(glsl);
        if (!s.Contains("_GrabTexture") && !s.Contains("_BmSharedGT")) return glsl;
        s = GrabFlipFrag.Replace(s, "${1}.z = ${1}.y * 0.5;");
        s = GrabFlipVert.Replace(s, "${1}.xy = ${2}.xy * vec2(1.0, 1.0) + ${2}.ww;");
        s = GrabFlipScreen.Replace(s, "${1}.xy = ${2}.xy;");
        return Bin(s);
    }

    // The screen-space shadow pass compiled for D3D also assumes reversed depth: an orthographic camera's depth is
    // read as 1 - depth, and a point outside every cascade is pushed to z + 1. Both switched to the GL form.
    const string COLLECTOR = "Hidden/Internal-ScreenSpaceShadows";
    static readonly Regex NoCascade = new(@"(\w+) = \(-\w+(?:\.x)?\) \+ (\w+\.z);\s*\1 = \1 \+ 1\.0;");

    static byte[] FixShadowCollector(byte[] glsl)
    {
        var s = Txt(glsl);
        int f0 = s.IndexOf("#ifdef FRAGMENT", StringComparison.Ordinal);
        var fs = s[f0..];
        var m = Regex.Match(fs, @"(\w+) = texture(?:Lod)?\(_CameraDepthTexture,");
        if (!m.Success) return glsl;
        var d = Regex.Escape(m.Groups[1].Value);
        fs = Regex.Replace(fs, @"= \(-" + d + @"\.x\) \+ 1\.0;", "= " + m.Groups[1].Value.Replace("$", "$$") + ".x;");
        fs = NoCascade.Replace(fs, "${1} = ${2};");
        return Bin(s[..f0] + fs);
    }

    static byte[] GlesParams(JsonElement refl, string glsl)
    {
        // One "$Globals" group with every constant the GLSL declares as a uniform; textures by UNITY_LOCATION.
        var consts = new OrderedDictionary<string, JsonElement>(); var texs = new OrderedDictionary<string, JsonElement>();
        foreach (var r in refl.EnumerateArray())
        {
            var k = r.GetProperty("k").GetString();
            var n = r.GetProperty("name").GetString()!;
            if (k == "const")
            {
                if (consts.ContainsKey(n)) continue;
                if (!Regex.IsMatch(glsl, @"uniform\s+(?:\w+\s+)*(?:hlslcc_mtx\d+x\d+)?" + Regex.Escape(n) + @"\b")) continue;
                consts[n] = r;
            }
            else if (k == "tex") texs.TryAdd(n, r);
        }
        int G(JsonElement r, string f) => r.GetProperty(f).GetInt32();
        var ps = new List<Param>(); int off = 0;
        foreach (var r in consts.Values.OrderBy(r => G(r, "matrix") == 0).ThenBy(r => r.GetProperty("name").GetString(), StringComparer.Ordinal))
        {
            int arr = G(r, "array"), nEl = Math.Max(arr, 1);
            int ty = G(r, "type") switch { 3 => 0, 2 => 5, 19 => 5, 1 => 2, _ => 0 };
            ps.Add(new Param(r.GetProperty("name").GetString()!, ty, G(r, "rows"), G(r, "cols"), G(r, "matrix"), arr, off));
            off += (G(r, "matrix") != 0 ? 16 * Math.Max(G(r, "rows"), G(r, "cols")) : 16) * nEl;
        }
        var groups = new List<Group> { new("", 0, new()), new("$Globals", off, ps) };
        var binds = texs.OrderBy(kv => G(kv.Value, "index"))
            .Select(kv => new Bind(kv.Key, 0, G(kv.Value, "index"), G(kv.Value, "index"), TexdimUnity(G(kv.Value, "dim"), G(kv.Value, "ms")))).ToList();
        binds.Add(new Bind("$Globals", 1, 0, 0, 0));
        return WriteParams(groups, binds);
    }

    static int TexdimUnity(int hdim, int ms)
    {
        // HLSLCC_TEX_DIMENSION -> Unity TextureDimension
        int d = hdim switch { 2 => 2, 3 => 3, 4 => 4, 5 => 2, 6 => 5, 7 => 6, _ => 2 };
        return (d << 1) | ms;
    }

    static void RunJobs(string exe, string jf, List<string> jobs)
    {
        // Batches of 100 in parallel (one translator process each), each followed by a "translated N of M" line
        // (progress on the device, which also stops a silent run from looking stuck). GLES3_JOBS sets how many run
        // at once (default: the processor count less one, up to 6).
        int par = int.TryParse(Environment.GetEnvironmentVariable("GLES3_JOBS"), out var pj) && pj > 0 ? pj : Math.Clamp(Environment.ProcessorCount - 1, 1, 6);
        var batches = new List<List<string>>();
        for (int i = 0; i < jobs.Count; i += 100) batches.Add(jobs.GetRange(i, Math.Min(100, jobs.Count - i)));
        int done = 0;
        var gate = new object();
        Parallel.ForEach(Enumerable.Range(0, batches.Count), new ParallelOptions { MaxDegreeOfParallelism = par }, bi =>
        {
            RunBatch(exe, $"{jf}_{bi}.txt", batches[bi]);
            lock (gate) { done += batches[bi].Count; Console.WriteLine($"  translated {done} of {jobs.Count}"); }
        });
        foreach (var j in jobs) { var pre = j.Split('\t')[2]; File.Delete(pre + ".vs"); File.Delete(pre + ".ps"); }
    }

    static void RunBatch(string exe, string jf, List<string> jobs)
    {
        // HLSLcc can crash on bytecode it does not expect; the job it died on is skipped and the rest run again.
        static string Out(string j) => j.Split('\t')[2];
        while (jobs.Count > 0)
        {
            File.WriteAllText(jf, string.Join("\n", jobs) + "\n");
            var psi = new ProcessStartInfo(exe) { RedirectStandardOutput = true, UseShellExecute = false };
            psi.ArgumentList.Add(jf);
            using var pr = Process.Start(psi)!;
            var stdout = pr.StandardOutput.ReadToEnd();
            pr.WaitForExit();
            if (stdout.Trim().Length > 0) { Console.WriteLine(stdout.Trim()); return; }
            int k = jobs.FindIndex(j => !File.Exists(Out(j) + ".glsl") && !File.Exists(Out(j) + ".err"));
            if (k < 0) return;
            Console.WriteLine($"  translator crashed on {Path.GetFileName(Out(jobs[k]))}");
            File.WriteAllText(Out(jobs[k]) + ".err", "translator crashed\n");
            jobs = jobs.GetRange(k + 1, jobs.Count - k - 1);
        }
    }
}
