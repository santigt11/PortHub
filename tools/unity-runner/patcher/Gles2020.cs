using System.Text;
using System.Text.Json;
using K4os.Compression.LZ4;
using D = System.Collections.Generic.Dictionary<string, object?>;
using L = System.Collections.Generic.List<object?>;

/// <summary>
/// The gles3 command for Unity 2019.4 and 2020.3 shaders (layouts-2019.4.json, layouts-2020.3.json). Same approach as the 2021/2022 path, whose
/// reflection, translation and GLSL fix-ups it uses; what differs is 2020.3's layout:
///  - blob entries (version 201806140): header (6 ints) | global keywords | local keywords | code | bind channels |
///    parameters (the 2021 parameter table without its leading version word);
///  - subprograms: m_SubPrograms with m_GlobalKeywordIndices and m_LocalKeywordIndices and a hardware tier, and no
///    separate parameter blobs.
/// 2019.4 has the same blob entries, but no parameters shared by a pass (each subprogram lists its own) and no
/// per-pass platform list. Its player also wants a fragment program next to each GLES3 vertex program (which holds
/// both stages), as Unity's own shaders have: an empty entry with the same keywords. Without one it rejects the shader.
/// </summary>
static partial class Gles3
{
    const int VERSION_2020 = 201806140;

    interface IShaderJob
    {
        string Name { get; }
        bool Plan(List<string> jobs);
        (int made, int failed) Finish();
    }

    sealed record Prog2020(int Type, List<string> Global, List<string> Local, byte[] Code, byte[] Channels, byte[] Params);

    static Prog2020 ParseProg2020(byte[] b)
    {
        int ptype = I32(b, 4), p = 24;
        var gk = new List<string>(); var lk = new List<string>();
        foreach (var list in new[] { gk, lk })
        {
            int n = I32(b, p); p += 4;
            for (int i = 0; i < n; i++) { var (s, np) = RStr(b, p); list.Add(s); p = np; }
        }
        int cl = I32(b, p);
        var code = b.AsSpan(p + 4, cl).ToArray();
        p = (p + 4 + cl + 3) & ~3;
        int nch = I32(b, p + 4);               // bind channels: two ints, then pairs
        int chEnd = p + 8 + 8 * nch;
        return new Prog2020(ptype, gk, lk, code, b[p..chEnd], b[chEnd..]);
    }

    static readonly byte[] NoChannels = new byte[8], NoParams = [1, .. new byte[23]];

    static byte[] WriteProg2020(int ptype, IEnumerable<string> gk, IEnumerable<string> lk, byte[] code, byte[] channels, byte[] prm)
    {
        var o = new Bytes().I(VERSION_2020, ptype, 0, 0, 0, 0);
        foreach (var list in new[] { gk.ToList(), lk.ToList() }) { o.I(list.Count); foreach (var s in list) o.S(s); }
        return o.I(code.Length).B(code).Pad().B(channels).B(prm).Get();
    }

    /// <summary>A subprogram's keywords as one set: global indices as they are, local ones offset by 65536.</summary>
    static HashSet<int> KwSet(D s) => Kw(s["m_GlobalKeywordIndices"]).Concat(Kw(s["m_LocalKeywordIndices"]).Select(i => i + 65536)).ToHashSet();

    static D? Choose2020(List<D> variants, HashSet<int> state)
    {
        D? best = null; int bestN = -1;
        foreach (var v in variants)
        {
            var k = KwSet(v);
            if (k.IsSubsetOf(state) && k.Count > bestN) { best = v; bestN = k.Count; }
        }
        return best;
    }

    sealed record Combo2020(int[] Eff, D V, D F, (int, int) Key);

    sealed class ShaderJob2020(UnityFile.Obj obj, JsonElement layout, string work, string tag) : IShaderJob
    {
        readonly D t = TypeTree.Read(obj.Data, layout);
        readonly Dictionary<(int, int), string> pairs = new();
        readonly List<(D pass, List<Combo2020> combos, Dictionary<int, string> names)> passes = new();
        List<byte[]> e4 = new();
        public string Name => (string)Dct(t["m_ParsedForm"])["m_Name"]!;

        static readonly string[] CommonLists = ["m_ConstantBuffers", "m_ConstantBufferBindings", "m_TextureParams"];
        static D Common(D prog) => prog.TryGetValue("m_CommonParameters", out var c) ? Dct(c) : CommonLists.ToDictionary(k => k, _ => (object?)new L());

        static List<D> Subs(D prog) => Lst(prog["m_SubPrograms"]).Select(Dct).ToList();

        public bool Plan(List<string> jobs)
        {
            var plats = Lst(t["platforms"]).Select(I).ToList();
            if (!plats.Contains(D3D11) || plats.Contains(GLES3)) return false;
            e4 = ReadEntries(t, D3D11);
            var pf = Dct(t["m_ParsedForm"]);
            foreach (var ss in Lst(pf["m_SubShaders"]).Select(Dct))
                foreach (var p in Lst(ss["m_Passes"]).Select(Dct))
                {
                    if (new[] { "progGeometry", "progHull", "progDomain" }.Any(k => Lst(Dct(p[k])["m_SubPrograms"]).Count > 0)) continue;
                    D pv = Dct(p["progVertex"]), pfr = Dct(p["progFragment"]);
                    var names = new Dictionary<int, string>();
                    foreach (var kv in Lst(p["m_NameIndices"]).Select(Dct)) names[I(kv["second"])] = (string)kv["first"]!;
                    var combos = new List<Combo2020>(); var seen = new HashSet<string>();
                    foreach (var tier in Subs(pv).Select(s => I(s["m_ShaderHardwareTier"])).Distinct().Order())
                    {
                        var vsVars = Subs(pv).Where(s => VS_TYPES.Contains(I(s["m_GpuProgramType"])) && I(s["m_ShaderHardwareTier"]) == tier).ToList();
                        var psVars = Subs(pfr).Where(s => PS_TYPES.Contains(I(s["m_GpuProgramType"])) && I(s["m_ShaderHardwareTier"]) == tier).ToList();
                        if (vsVars.Count == 0 || psVars.Count == 0) continue;
                        var states = new Dictionary<string, int[]>();
                        void AddState(IEnumerable<int> kw) { var a = kw.Distinct().Order().ToArray(); states.TryAdd(string.Join(",", a), a); }
                        foreach (var s in vsVars) AddState(KwSet(s));
                        foreach (var s in psVars) AddState(KwSet(s));
                        if (vsVars.Count * psVars.Count <= MAX_PAIRS)
                            foreach (var a in vsVars) foreach (var b in psVars) AddState(KwSet(a).Concat(KwSet(b)));
                        foreach (var st in states.Values.OrderBy(x => x.Length).ThenBy(x => x, Lexi.Instance))
                        {
                            var set = st.ToHashSet();
                            var v = Choose2020(vsVars, set); var f = Choose2020(psVars, set);
                            if (v == null || f == null) continue;
                            var key = (I(v["m_BlobIndex"]), I(f["m_BlobIndex"]));
                            var eff = KwSet(v).Concat(KwSet(f)).Distinct().Order().ToArray();
                            if (!seen.Add(string.Join(",", eff) + "|" + key + "|" + tier)) continue;
                            combos.Add(new Combo2020(eff, v, f, key));
                        }
                    }
                    foreach (var c in combos)
                    {
                        if (pairs.ContainsKey(c.Key)) continue;
                        var pre = Path.Combine(work, $"{tag}_{pairs.Count}");
                        pairs[c.Key] = pre;
                        try
                        {
                            foreach (var (blob, common, suffix) in new[] {
                                         (e4[c.Key.Item1], Common(pv), ".vs"),
                                         (e4[c.Key.Item2], Common(pfr), ".ps") })
                            {
                                var pr = ParseProg2020(blob);
                                CheckSupported(pr.Code);
                                var sp = StageParams([0, 0, 0, 0, .. pr.Params], common, names);
                                File.WriteAllBytes(pre + suffix, DxbcWithRdef(pr.Code, BuildRdef(sp, ShaderMajor(pr.Code))));
                            }
                        }
                        catch (Exception e) when (e is Unsupported or ArgumentException or IndexOutOfRangeException or KeyNotFoundException)
                        {
                            var why = e is Unsupported ? e.Message : e.GetType().Name;
                            Reasons[why] = Reasons.GetValueOrDefault(why) + 1;
                            continue;   // struct parameters (GPU instancing), storage buffers, unreadable tables: counted as failed
                        }
                        var hash = PairKey(File.ReadAllBytes(pre + ".vs"), File.ReadAllBytes(pre + ".ps"));
                        if (translated.TryGetValue(hash, out var earlier)) { pairs[c.Key] = earlier; File.Delete(pre + ".vs"); File.Delete(pre + ".ps"); continue; }
                        translated[hash] = pre;
                        jobs.Add($"{pre}.vs\t{pre}.ps\t{pre}");
                    }
                    passes.Add((p, combos, names));
                }
            return passes.Count > 0;
        }

        public (int made, int failed) Finish()
        {
            var pf = Dct(t["m_ParsedForm"]);
            var name = (string)pf["m_Name"]!;
            var entries = new List<byte[]>();
            int failed = 0, made = 0;
            var hashNode = ShaderJobFind(layout, "m_EditorDataHash");
            foreach (var (p, combos, names) in passes)
            {
                D pv = Dct(p["progVertex"]), pfr = Dct(p["progFragment"]);
                // local keyword index -> name, from the D3D11 programs that carry them
                var localNames = new Dictionary<int, string>();
                foreach (var s in Subs(pv).Concat(Subs(pfr)))
                {
                    var li = Kw(s["m_LocalKeywordIndices"]);
                    if (li.Length == 0) continue;
                    var lk = ParseProg2020(e4[I(s["m_BlobIndex"])]).Local;
                    for (int i = 0; i < Math.Min(li.Length, lk.Count); i++) localNames[li[i]] = lk[i];
                }
                var subs = new List<D>();
                bool pairStages = !p.ContainsKey("m_Platforms");   // 2019.4
                var fSubs = Lst(pfr["m_SubPrograms"]);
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
                    var prm = GlesParams(refl.RootElement, Encoding.UTF8.GetString(glsl))[4..];   // without the 2021 version word
                    var vp = ParseProg2020(e4[c.Key.Item1]);
                    var gk = c.Eff.Where(k => k < 65536).ToArray();
                    var lk = c.Eff.Where(k => k >= 65536).Select(k => k - 65536).ToArray();
                    entries.Add(WriteProg2020(GLES3_TYPE, gk.Select(i => names.GetValueOrDefault(i, "")), lk.Select(i => localNames.GetValueOrDefault(i, "")), glsl, vp.Channels, prm));
                    var sub = new D(c.V);
                    sub["m_BlobIndex"] = (uint)(entries.Count - 1);
                    sub["m_GlobalKeywordIndices"] = gk.Select(k => (object?)(ushort)k).ToList();
                    sub["m_LocalKeywordIndices"] = lk.Select(k => (object?)(ushort)k).ToList();
                    sub["m_ShaderRequirements"] = I(c.V["m_ShaderRequirements"]) | I(c.F["m_ShaderRequirements"]);
                    sub["m_GpuProgramType"] = (sbyte)GLES3_TYPE;
                    // 2019.4: the vertex program's own D3D11 parameters; the GLES3 ones are in the blob entry
                    foreach (var k in sub.Keys.Where(k => sub[k] is L && !k.EndsWith("KeywordIndices")).ToList()) sub[k] = new L();
                    subs.Add(sub);
                    made++;
                    if (!pairStages) continue;
                    entries.Add(WriteProg2020(GLES3_TYPE, gk.Select(i => names.GetValueOrDefault(i, "")), lk.Select(i => localNames.GetValueOrDefault(i, "")), [], NoChannels, NoParams));
                    var frag = new D(sub) { ["m_BlobIndex"] = (uint)(entries.Count - 1), ["m_Channels"] = c.F["m_Channels"] };
                    fSubs.Add(frag);
                }
                if (subs.Count == 0) continue;
                var vSubs = Lst(pv["m_SubPrograms"]);
                foreach (var s in subs) vSubs.Add(s);
                // see the 2021/2022 path: common parameters hold D3D11 constant buffers the GLES3 programs can't take
                var common = Common(pv);
                foreach (var k in common.Keys.ToList()) common[k] = new L();
                if (pairStages) continue;
                var pp = Lst(p["m_Platforms"]);
                if (!pp.Any(x => I(x) == GLES3))
                {
                    p["m_Platforms"] = p["m_Platforms"] is byte[] pb ? [.. pb, (byte)GLES3] : pp.Append((object?)GLES3).ToList();
                    Lst(p["m_EditorDataHash"]).Add(TypeTree.Default(TypeTree.Element(hashNode)));
                }
            }
            if (made == 0) return (0, failed);
            // GLES3 blob indices count from 0 within the GLES3 platform's own entry list
            var segs = PackEntries(entries);
            var blob = new MemoryStream(); blob.Write((byte[])t["compressedBlob"]!);
            var offs = new L(); var cls = new L(); var dls = new L();
            foreach (var sg in segs)
            {
                var cb = new byte[LZ4Codec.MaximumOutputSize(sg.Length)];
                int n = LZ4Codec.Encode(sg, 0, sg.Length, cb, 0, cb.Length, LZ4Level.L09_HC);
                offs.Add((uint)blob.Length); cls.Add((uint)n); dls.Add((uint)sg.Length);
                blob.Write(cb, 0, n);
            }
            Lst(t["platforms"]).Add((uint)GLES3); Lst(t["offsets"]).Add(offs); Lst(t["compressedLengths"]).Add(cls);
            Lst(t["decompressedLengths"]).Add(dls); t["compressedBlob"] = blob.ToArray();
            if (t.ContainsKey("stageCounts")) Lst(t["stageCounts"]).Add((uint)1);
            obj.Data = TypeTree.Write(t, layout);
            return (made, failed);
        }
    }

    static JsonElement ShaderJobFind(JsonElement n, string name)
    {
        foreach (var c in n[4].EnumerateArray())
        {
            if (c[1].GetString() == name) return c;
            var r = ShaderJobFind(c, name);
            if (r.ValueKind != JsonValueKind.Undefined) return r;
        }
        return default;
    }
}
