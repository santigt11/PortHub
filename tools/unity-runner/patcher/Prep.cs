using System.Buffers.Binary;
using System.Text;
using System.Text.Json;

// The steps that used to be Python scripts (scripts/prepare.py, patch_playersettings.py, patch_buildsettings.py,
// patch_libunity.py), so PortHub can run them on the device with the rest of the patcher.
static class Prep
{
    // ------------------------------------------------------------------ prepare

    /// <summary>
    /// Lays out a Unity game's data folder as an Android Mono player's assets/bin/Data in [outAssets], as
    /// scripts/prepare.py does: Linux builds of Unity 2017.4 (old Mono, "Mono" folder inside the data folder) and
    /// Windows or Linux builds of Unity 2018+ (MonoBleedingEdge folder next to the data folder). [classLibs]: for
    /// Windows builds of 2018+, the Editor's MonoBleedingEdge/lib/mono/unityjit-linux folder (same Unity version):
    /// Windows builds ship class libraries that call Windows APIs. StreamingAssets is left out: the game reads its
    /// bundles from storage (PATCH_STREAMING).
    /// </summary>
    public static void Prepare(string game, string unity, string outAssets, string? classLibs = null)
    {
        var data = Path.Combine(outAssets, "bin", "Data");
        if (Directory.Exists(data)) Directory.Delete(data, true);
        var skipTop = new HashSet<string>(StringComparer.Ordinal) { "Plugins", "Mono", "MonoBleedingEdge", "x86", "x86_64", "StreamingAssets" };
        // PREP_STREAMS=1: the streams command takes the .resS and .resource files from the game folder itself.
        bool skipStreams = Environment.GetEnvironmentVariable("PREP_STREAMS") == "1";
        int copied = 0;
        foreach (var f in Directory.EnumerateFiles(game, "*", SearchOption.AllDirectories))
        {
            var rel = Path.GetRelativePath(game, f);
            var top = rel.Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)[0];
            if (top != rel && skipTop.Contains(top)) continue;
            var name = Path.GetFileName(f);
            if (name.EndsWith(".mdb") || name.EndsWith(".pdb") || name == "output_log.txt") continue;
            if (skipStreams && top == rel && Streams.IsStream(name)) continue;
            // Realtime GI data comes per SIMD flavour: the ARM player asks for .neo, which has the .sse layout.
            if (top == "GI" && rel.EndsWith(".sse")) rel = rel[..^4] + ".neo";
            var dst = Path.Combine(data, rel);
            Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
            File.Copy(f, dst, true);
            copied++;
        }
        Console.WriteLine($"copied {copied} files");
        var managed = Path.Combine(data, "Managed");

        // Android builds of the engine assemblies replace the desktop ones.
        int n = 0;
        foreach (var f in Directory.GetFiles(Path.Combine(unity, "Variations", "mono", "Managed"), "*.dll"))
        {
            var dst = Path.Combine(managed, Path.GetFileName(f));
            if (File.Exists(dst)) { File.Copy(f, dst, true); n++; }
        }
        Console.WriteLine($"replaced {n} engine assemblies");

        // Linux class libraries (mscorlib, System...) replace the Windows ones.
        var gameRoot = Path.GetDirectoryName(Path.GetFullPath(game).TrimEnd('/', Path.DirectorySeparatorChar))!;
        if (classLibs != null)
        {
            var libs = new Dictionary<string, string>();
            foreach (var f in Directory.EnumerateFiles(classLibs, "*.dll", SearchOption.AllDirectories).OrderBy(f => f.Count(c => c == '/' || c == '\\')))
                libs.TryAdd(Path.GetFileName(f), f);
            n = 0;
            foreach (var f in Directory.GetFiles(managed))
                if (libs.TryGetValue(Path.GetFileName(f), out var lib)) { File.Copy(lib, f, true); n++; }
            Console.WriteLine($"replaced {n} class libraries from {classLibs}");
        }
        else if (File.Exists(Path.Combine(gameRoot, "UnityPlayer.dll")))
            Console.WriteLine("warning: Windows build without class libraries: mscorlib will call Windows APIs");

        // Mono's configuration where the Android player looks for it.
        var oldMono = Path.Combine(game, "Mono", "etc", "mono");
        var newMono = Path.Combine(gameRoot, "MonoBleedingEdge", "etc");
        if (!Directory.Exists(newMono)) newMono = Path.Combine(game, "MonoBleedingEdge", "etc");   // Linux builds keep it inside the data folder
        if (Directory.Exists(oldMono))       // Unity 2017: Managed/mono/2.0/machine.config
        {
            var mcDir = Path.Combine(managed, "mono", "2.0");
            Directory.CreateDirectory(mcDir);
            File.Copy(Path.Combine(oldMono, "2.0", "machine.config"), Path.Combine(mcDir, "machine.config"), true);
        }
        else if (Directory.Exists(newMono))  // Unity 2018+: Managed/etc/mono/...
            foreach (var f in Directory.EnumerateFiles(newMono, "*", SearchOption.AllDirectories))
            {
                var dst = Path.Combine(managed, "etc", Path.GetRelativePath(newMono, f));
                Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                File.Copy(f, dst, true);
            }
        else Console.WriteLine("warning: no Mono configuration found");

        // The Android player's own built-in resources: it loads them from the Data folder itself (without them it
        // can't even load its error shader and crashes). Unity 2017 also gets the same file in Resources/ in place of
        // the desktop one; later players read only Data/, and the desktop copy in Resources/ is removed.
        var builtin = Path.Combine(unity, "Data", "unity default resources");
        bool newPlayer = Directory.Exists(Path.Combine(unity, "Variations", "mono", "Release", "MonoLibs"));
        File.Copy(builtin, Path.Combine(data, "unity default resources"), true);
        var inResources = Path.Combine(data, "Resources", "unity default resources");
        if (!newPlayer) File.Copy(builtin, inResources, true);
        else if (File.Exists(inResources)) File.Delete(inResources);

        foreach (var f in Directory.EnumerateFiles(data, "*", SearchOption.AllDirectories))
        {
            var top = Path.GetRelativePath(data, f).Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)[0];
            if (top == "Managed") continue;
            var name = Path.GetFileName(f);
            if (name == "unity default resources" || new[] { ".resS", ".resource", ".json", ".config", ".info" }.Any(name.EndsWith)) continue;
            Retarget(f, data);
        }
    }

    /// <summary>
    /// Lays out a Windows IL2CPP build's data folder as the Android IL2CPP player's assets/bin/Data in [outAssets],
    /// for PortHub's IL2CPP loader (tools/unity-runner/il2cpp): the game's own code stays in GameAssembly.dll and
    /// il2cpp_data, which the loader reads from the game folder. data.unity3d (a standalone build's packed data) is
    /// unpacked; il2cpp_data also goes to Managed, where the player looks for the metadata; the player's built-in
    /// resources are added; serialized files are retargeted to Android. Enlighten realtime-GI data is precomputed per
    /// SIMD flavour: the Windows build ships .sse, the arm64 player asks for .neo, and both are 4-wide little-endian,
    /// so the SSE data goes under the NEON name. StreamingAssets and Plugins are left out.
    /// </summary>
    public static void PrepareIl2cpp(string game, string unity, string outAssets)
    {
        var data = Path.Combine(outAssets, "bin", "Data");
        if (Directory.Exists(data)) Directory.Delete(data, true);
        Directory.CreateDirectory(data);
        var packed = Path.Combine(game, "data.unity3d");
        int unpacked = 0;
        if (File.Exists(packed))
        {
            using var b = new BundleFile(packed);
            foreach (var n in b.Nodes)
            {
                var rel = n.Path.Replace('\\', '/');
                if (rel.StartsWith("GI/") && rel.EndsWith(".sse")) rel = rel[..^4] + ".neo";
                var dst = Path.Combine(data, rel);
                Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                using var o = File.Create(dst);
                for (long at = 0; at < n.Size; at += 64 << 20) o.Write(b.Read(n.Offset + at, Math.Min(64 << 20, n.Size - at)));
                unpacked++;
            }
            Console.WriteLine($"unpacked {unpacked} files from data.unity3d");
        }
        var skipTop = new HashSet<string>(StringComparer.Ordinal) { "Plugins", "StreamingAssets", "il2cpp_data" };
        int copied = 0;
        foreach (var f in Directory.EnumerateFiles(game, "*", SearchOption.AllDirectories))
        {
            var rel = Path.GetRelativePath(game, f).Replace('\\', '/');
            var top = rel.Split('/')[0];
            if ((top != rel && skipTop.Contains(top)) || rel == "data.unity3d" || rel.EndsWith(".pdb")) continue;
            if (rel.StartsWith("GI/") && rel.EndsWith(".sse")) rel = rel[..^4] + ".neo";
            var dst = Path.Combine(data, rel);
            Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
            File.Copy(f, dst, true);
            copied++;
        }
        Console.WriteLine($"copied {copied} files");
        var il2cppData = Path.Combine(game, "il2cpp_data");
        foreach (var f in Directory.EnumerateFiles(il2cppData, "*", SearchOption.AllDirectories))
        {
            var dst = Path.Combine(data, "Managed", Path.GetRelativePath(il2cppData, f));
            Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
            File.Copy(f, dst, true);
        }
        // The player's built-in resources: Unity 2020's player keeps them in Data, Unity 2023's in Data/Resources, and the
        // 2023 player reads them from there too (the Windows copy in the game's Resources is replaced).
        var udr = Path.Combine(unity, "Data", "unity default resources");
        var newPlayer = !File.Exists(udr);
        if (newPlayer) udr = Path.Combine(unity, "Data", "Resources", "unity default resources");
        File.Copy(udr, Path.Combine(data, "unity default resources"), true);
        var inResources = Path.Combine(data, "Resources", "unity default resources");
        if (newPlayer) { Directory.CreateDirectory(Path.GetDirectoryName(inResources)!); File.Copy(udr, inResources, true); }
        else if (File.Exists(inResources)) File.Delete(inResources);
        if (newPlayer)
        {
            // Graphics jobs: the GLES player has none of the Windows build's modes.
            var bc = Path.Combine(data, "boot.config");
            if (File.Exists(bc)) File.WriteAllLines(bc, File.ReadAllLines(bc).Where(l => !l.StartsWith("gfx-enable-gfx-jobs") && !l.StartsWith("gfx-enable-native-gfx-jobs") && !l.StartsWith("gfx-threading-mode")));
        }
        // Addressables: StreamingAssets/aa goes to the APK's assets/aa (Android's streamingAssetsPath), with each bundle's
        // CRC in the catalog cleared, since the shader conversion changes the bundles.
        var aa = Path.Combine(game, "StreamingAssets", "aa");
        if (Directory.Exists(aa))
        {
            var outAa = Path.Combine(outAssets, "aa");
            if (Directory.Exists(outAa)) Directory.Delete(outAa, true);
            foreach (var f in Directory.EnumerateFiles(aa, "*", SearchOption.AllDirectories))
            {
                var dst = Path.Combine(outAa, Path.GetRelativePath(aa, f));
                Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
                File.Copy(f, dst, true);
            }
            var catalog = Path.Combine(outAa, "catalog.json");
            if (File.Exists(catalog)) Console.WriteLine($"{ClearCatalogCrcs(catalog)} bundle CRCs cleared");
        }
        foreach (var f in Directory.EnumerateFiles(data, "*", SearchOption.AllDirectories))
        {
            var top = Path.GetRelativePath(data, f).Split(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)[0];
            if (top == "Managed" || top == "GI") continue;
            var name = Path.GetFileName(f);
            if (name == "unity default resources" || new[] { ".resS", ".resource", ".json", ".config", ".info" }.Any(name.EndsWith)) continue;
            Retarget(f, data);
        }
    }

    /// <summary>
    /// Zeroes every bundle's m_Crc in an Addressables catalog.json (m_ExtraDataString: base64 of UTF-16 JSON). The digits
    /// become "0" padded with spaces, so the data keeps its length.
    /// </summary>
    static int ClearCatalogCrcs(string path)
    {
        var root = System.Text.Json.Nodes.JsonNode.Parse(File.ReadAllText(path))!;
        var raw = Convert.FromBase64String((string)root["m_ExtraDataString"]!);
        var key = System.Text.Encoding.Unicode.GetBytes("\"m_Crc\":");
        int n = 0;
        for (int i = 0; (i = IndexOf(raw, key, i)) >= 0; )
        {
            i += key.Length;
            int j = i;
            while (j + 1 < raw.Length && raw[j] >= '0' && raw[j] <= '9' && raw[j + 1] == 0) j += 2;
            if (j == i) continue;
            raw[i] = (byte)'0';
            for (int k = i + 2; k < j; k += 2) raw[k] = (byte)' ';
            n++;
        }
        root["m_ExtraDataString"] = Convert.ToBase64String(raw);
        File.WriteAllText(path, root.ToJsonString(new JsonSerializerOptions { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping }));
        return n;
    }

    static int IndexOf(byte[] a, byte[] b, int from)
    {
        for (int i = from; i <= a.Length - b.Length; i++)
        {
            int k = 0;
            while (k < b.Length && a[i + k] == b[k]) k++;
            if (k == b.Length) return i;
        }
        return -1;
    }

    /// <summary>
    /// Sets a serialized file's build target (the int after the version string) to Android (13). Format 9–21: 20-byte
    /// header, then the version string; format 22+: 48-byte header (64-bit sizes), endianness still at byte 16.
    /// Files that don't look like serialized files of a desktop target are left alone.
    /// </summary>
    static void Retarget(string path, string root)
    {
        using var fh = new FileStream(path, FileMode.Open, FileAccess.ReadWrite);
        if (fh.Length < 64) return;
        var h = new byte[256];
        fh.ReadExactly(h, 0, (int)Math.Min(256, fh.Length));
        var ver = BinaryPrimitives.ReadUInt32BigEndian(h.AsSpan(8));
        int start;
        if (ver >= 9 && ver <= 21) start = 20;
        else if (ver >= 22 && ver <= 30) start = 48;
        else return;
        bool little = h[16] == 0;
        if (h[start] < '0' || h[start] > '9') return;
        int end = Array.IndexOf(h, (byte)0, start);
        if (end < 0 || end + 5 > h.Length) return;
        int off = end + 1;
        int old = little ? BinaryPrimitives.ReadInt32LittleEndian(h.AsSpan(off)) : BinaryPrimitives.ReadInt32BigEndian(h.AsSpan(off));
        if (!new[] { 2, 5, 13, 19, 24, 25, 27 }.Contains(old)) return;   // Mac, Win32, Android, Win64, Linux64...
        if (old == 13) return;
        var b = new byte[4];
        if (little) BinaryPrimitives.WriteInt32LittleEndian(b, 13); else BinaryPrimitives.WriteInt32BigEndian(b, 13);
        fh.Position = off;
        fh.Write(b);
        Console.WriteLine($"  {Path.GetRelativePath(root, path)}: v{ver} target {old} -> 13");
    }

    // ----------------------------------------------------------------- settings

    static readonly Dictionary<string, int> ClassIds = new() { ["AudioManager"] = 11, ["PlayerSettings"] = 129, ["BuildSettings"] = 141 };

    /// <summary>
    /// Edits int and bool fields of settings objects in globalgamemanagers in place: "field=value" for PlayerSettings,
    /// "AudioManager.field=value" or "BuildSettings.field=value" for the others. Player builds strip the type
    /// layouts from the file, so the layouts of Unity 2017.4 ship with the patcher (layouts-2017.4.json, taken
    /// from UnityPy). Only top-level fields; the file's layout never changes.
    /// </summary>
    public static void Settings(string path, IEnumerable<string> edits)
    {
        var d = File.ReadAllBytes(path);
        // Unity 2019.4 and 2020.3 (format 21) are read whole too, by layouts-2019.4.json and layouts-2020.3.json
        if (BinaryPrimitives.ReadUInt32BigEndian(d.AsSpan(8)) >= 22 || Encoding.ASCII.GetString(d, 20, 5) is "2020." or "2019.") { Settings2022(path, d, edits); return; }
        var objects = ReadObjects(d);
        using var layouts = JsonDocument.Parse(Layouts(d));
        foreach (var e in edits)
        {
            var (key, value) = (e[..e.IndexOf('=')], e[(e.IndexOf('=') + 1)..]);
            var (type, field) = key.Contains('.') ? (key[..key.IndexOf('.')], key[(key.IndexOf('.') + 1)..]) : ("PlayerSettings", key);
            if (!ClassIds.TryGetValue(type, out var cls)) throw new Exception("unknown settings type " + type);
            if (!objects.TryGetValue(cls, out var obj)) throw new Exception(type + " not found in " + path);
            if (!layouts.RootElement.TryGetProperty(type, out var root)) throw new Exception("no layout for " + type);
            int pos = obj.start;
            bool found = false;
            foreach (var child in root[4].EnumerateArray())
            {
                if (child[1].GetString() == field)
                {
                    var t = child[0].GetString();
                    if (t == "bool")
                    {
                        byte nv = value == "true" ? (byte)1 : value == "false" ? (byte)0 : throw new Exception(key + ": expected true or false");
                        Console.WriteLine($"{type}.{field} {(d[pos] != 0 ? "true" : "false")} -> {value}");
                        d[pos] = nv;
                    }
                    else if (t == "int")
                    {
                        Console.WriteLine($"{type}.{field} {BitConverter.ToInt32(d, pos)} -> {value}");
                        BinaryPrimitives.WriteInt32LittleEndian(d.AsSpan(pos), int.Parse(value));
                    }
                    else throw new Exception($"{key} is a {t}: only int and bool fields can be set");
                    found = true;
                    break;
                }
                pos = Skip(d, pos, child);
            }
            if (!found) throw new Exception($"{key} not found");
            if (pos > obj.start + obj.size) throw new Exception($"{key}: layout doesn't match the file");
        }
        File.WriteAllBytes(path, d);
    }

    /// <summary>
    /// Settings edits for Unity 2021 and 2022 files (serialized format 22; layouts-2021.3.json, layouts-2022.3.json): objects are read and written
    /// whole, so list fields can be set too ("m_GraphicsAPIs=11" or "=11,21").
    /// </summary>
    static void Settings2022(string path, byte[] d, IEnumerable<string> edits)
    {
        var uf = new UnityFile(d);
        var values = new Dictionary<UnityFile.Obj, Dictionary<string, object?>>();
        foreach (var e in edits)
        {
            var (key, value) = (e[..e.IndexOf('=')], e[(e.IndexOf('=') + 1)..]);
            var (type, field) = key.Contains('.') ? (key[..key.IndexOf('.')], key[(key.IndexOf('.') + 1)..]) : ("PlayerSettings", key);
            if (!ClassIds.TryGetValue(type, out var cls)) throw new Exception("unknown settings type " + type);
            var obj = uf.Objects.FirstOrDefault(o => o.ClassId == cls) ?? throw new Exception(type + " not found in " + path);
            var layout = Gles3.StrippedLayout(uf, type) ?? throw new Exception($"no layout for {type} (Unity {uf.UnityVersion})");
            if (!values.TryGetValue(obj, out var t)) values[obj] = t = TypeTree.Read(obj.Data, layout);
            if (!t.TryGetValue(field, out var cur)) throw new Exception($"{key} not found");
            object nv = cur switch
            {
                bool => value == "true" ? true : value == "false" ? false : throw new Exception(key + ": expected true or false"),
                int => int.Parse(value),
                uint => uint.Parse(value),
                List<object?> l => value.Split(',', StringSplitOptions.RemoveEmptyEntries)
                    .Select(x => l.Count > 0 ? Convert.ChangeType(int.Parse(x), l[0]!.GetType()) : (object?)int.Parse(x)).ToList(),
                _ => throw new Exception($"{key}: only int, bool and int list fields can be set"),
            };
            Console.WriteLine($"{type}.{field} {Show(cur)} -> {Show(nv)}");
            t[field] = nv;
            obj.Data = TypeTree.Write(t, layout);
        }
        File.WriteAllBytes(path, uf.Save());
    }

    static string Show(object? v) => v is List<object?> l ? "[" + string.Join(",", l) + "]" : v is bool b ? (b ? "true" : "false") : v?.ToString() ?? "null";

    /// <summary>Layouts for a format 14–21 file: Unity 5 files (version string "5.") get layouts-5.3.json, later ones 2017.4's.</summary>
    static string Layouts(byte[] d) => LayoutsText(d[20] == (byte)'5' && d[21] == (byte)'.' ? "layouts-5.3.json" : "layouts-2017.4.json");

    /// <summary>A layouts file embedded in the patcher (layouts-5.3.json, layouts-2017.4.json, layouts-2022.3.json).</summary>
    public static string LayoutsText(string name)
    {
        using var s = typeof(Prep).Assembly.GetManifestResourceStream(name) ?? throw new Exception(name + " missing from the patcher");
        return new StreamReader(s).ReadToEnd();
    }

    /// <summary>Returns the position after the value described by layout [node] that starts at [pos].</summary>
    static int Skip(byte[] d, int pos, JsonElement node)
    {
        var type = node[0].GetString();
        var size = node[2].GetInt32();
        var flags = node[3].GetInt32();
        var children = node[4];
        if (type == "Array")
        {
            int count = BitConverter.ToInt32(d, pos);
            pos += 4;
            var elem = children[1];
            int elemSize = elem[2].GetInt32();
            // Fixed-size elements without alignment can be skipped at once.
            if (elemSize > 0 && elem[4].GetArrayLength() == 0 && (elem[3].GetInt32() & 0x4000) == 0) pos += count * elemSize;
            else for (int i = 0; i < count; i++) pos = Skip(d, pos, elem);
        }
        else if (children.GetArrayLength() == 0) pos += size;
        else foreach (var c in children.EnumerateArray()) pos = Skip(d, pos, c);
        if ((flags & 0x4000) != 0) pos = (pos + 3) & ~3;
        return pos;
    }

    /// <summary>Object table of a little-endian serialized file, format 14–21: class id -> (absolute start, size) of its first object.</summary>
    static Dictionary<int, (int start, int size)> ReadObjects(byte[] d)
    {
        var ver = BinaryPrimitives.ReadUInt32BigEndian(d.AsSpan(8));
        var dataOffset = (int)BinaryPrimitives.ReadUInt32BigEndian(d.AsSpan(12));
        if (ver < 14 || ver > 21 || d[16] != 0) throw new Exception($"unsupported serialized file (format {ver})");
        int p = 20;
        while (d[p] != 0) p++;
        p++;                       // version string
        p += 4;                    // target platform
        bool typeTrees = d[p++] != 0;
        if (typeTrees) throw new Exception("file has type trees: not handled (player builds strip them)");
        int typeCount = BitConverter.ToInt32(d, p); p += 4;
        var classOf = new int[typeCount];
        for (int i = 0; i < typeCount; i++)
        {
            int cls = BitConverter.ToInt32(d, p); p += 4;
            if (ver >= 16) p += 1; // stripped
            if (ver >= 17) p += 2; // script type index
            if (ver >= 16 ? cls == 114 : cls < 0) p += 16; // script id
            p += 16;               // type hash
            classOf[i] = cls;
        }
        int count = BitConverter.ToInt32(d, p); p += 4;
        var result = new Dictionary<int, (int, int)>();
        for (int i = 0; i < count; i++)
        {
            p = (p + 3) & ~3;
            p += 8;                // path id
            int start = BitConverter.ToInt32(d, p), size = BitConverter.ToInt32(d, p + 4), typeIndex = BitConverter.ToInt32(d, p + 8);
            p += 12;
            int cls;
            if (ver < 16) { cls = BitConverter.ToInt16(d, p); p += ver == 15 ? 5 : 4; }  // class id, isDestroyed (+ stripped in 15)
            else { cls = classOf[typeIndex]; if (ver == 16) p += 3; }                  // script index + stripped (16)
            result.TryAdd(cls, (dataOffset + start, size));
        }
        return result;
    }

    static readonly Dictionary<int, string> ClassNames = new() { [11] = "AudioManager", [48] = "Shader", [129] = "PlayerSettings", [141] = "BuildSettings" };

    /// <summary>Check for the layouts and the readers: every object with a layout must read and write back unchanged.</summary>
    public static void Roundtrip(string layoutsPath, IEnumerable<string> files)
    {
        using var layouts = JsonDocument.Parse(File.ReadAllText(layoutsPath));
        foreach (var f in files)
        {
            var raw = File.ReadAllBytes(f);
            var uf = new UnityFile(raw);
            int ok = 0, bad = 0;
            foreach (var o in uf.Objects)
            {
                if (!ClassNames.TryGetValue(o.ClassId, out var name) || !layouts.RootElement.TryGetProperty(name, out var layout)) continue;
                try
                {
                    var back = TypeTree.Write(TypeTree.Read(o.Data, layout), layout);
                    if (back.AsSpan().SequenceEqual(o.Data)) ok++; else { bad++; Console.WriteLine($"  {name} {o.PathId}: differs"); }
                }
                catch (Exception e) { bad++; Console.WriteLine($"  {name} {o.PathId}: {e.Message}"); }
            }
            var same = uf.Save().AsSpan().SequenceEqual(raw);
            Console.WriteLine($"{Path.GetFileName(f)}: {ok} objects round-trip, {bad} don't; file {(same ? "unchanged" : "CHANGED")}");
        }
    }

    // ----------------------------------------------------------------- libunity

    const uint NOP = 0xE320F000;

    /// <summary>
    /// One-instruction patches to Unity 2017.4.27f1's Android Mono player engine (libunity.so, armeabi-v7a, Release).
    /// The original word is checked first, so any other libunity build is refused. File offset == address here.
    /// See scripts/patch_libunity.py for what each one does.
    /// </summary>
    static readonly (int at, uint orig, uint patched, string what)[] LibunityPatches =
    {
        (0x4F9B5C, 0xE79F0002, 0xE3A00015, "Vulkan renderer"),
        (0x4F9B8C, 0xE79F0000, 0xE3A00015, "Vulkan renderer"),
        (0x4F9E90, 0xE79F0000, 0xE3A00015, "Vulkan renderer"),
        (0x4F9A68, 0xE79F5000, 0xE3A05002, "threaded rendering"),
        (0x88B1A4, 0xE59D20E8, 0xE3A0200D, "accept Linux build target"),
        (0x88BF34, 0xE59D20E8, 0xE3A0200D, "accept Linux build target"),
        (0x86B878, 0xEBF559CA, 0xE3A00001, "skip async upload fence wait"),
        (0x2DF1FC, 0xE5840198, NOP, "gamepad L1 not a keyboard key"),
        (0x2DF204, 0xE584019C, NOP, "gamepad R1 not a keyboard key"),
        (0x2DF20C, 0xE58401A0, NOP, "gamepad L2 not a keyboard key"),
        (0x2DF214, 0xE58401A4, NOP, "gamepad R2 not a keyboard key"),
        (0x2DF21C, 0xE58401B0, NOP, "gamepad Start not a keyboard key"),
        (0x2DF224, 0xE58401B4, NOP, "gamepad Select not a keyboard key"),
    };

    const uint NOP64 = 0xD503201F;

    /// <summary>
    /// The same for that version's 64-bit engine (arm64-v8a, IL2CPP, Release). It takes Vulkan only when that's first in
    /// the game's list, and threads its rendering without help.
    /// </summary>
    static readonly (int at, uint orig, uint patched, string what)[] Libunity64Patches =
    {
        (0x5573E0, 0x54000201, NOP64, "Vulkan renderer"),
        (0x557400, 0x54000101, NOP64, "Vulkan renderer"),
        (0x88EDE4, 0xB940C3E1, 0x528001A1, "accept Linux build target"),
        (0x88FA34, 0xB940C3E1, 0x528001A1, "accept Linux build target"),
        (0x871C44, 0x97F65FA5, 0x52800020, "skip async upload fence wait"),
        (0x3588F4, 0xB9019A68, NOP64, "gamepad L1 not a keyboard key"),
        (0x35888C, 0xB9019E69, NOP64, "gamepad R1 not a keyboard key"),
        (0x358900, 0xB901A268, NOP64, "gamepad L2 not a keyboard key"),
        (0x358894, 0xB901A669, NOP64, "gamepad R2 not a keyboard key"),
        (0x358910, 0xB901B268, NOP64, "gamepad Start not a keyboard key"),
        (0x35889C, 0xB901B669, NOP64, "gamepad Select not a keyboard key"),
    };

    /// <summary>
    /// Unity 2017.4.40f1's 64-bit engine (arm64-v8a, the IL2CPP player Blasphemous runs): CreateJobQueue is called
    /// with -1 (the default: cores less one, four workers on the S24 FE) and reads it into w21. One worker measured
    /// 134.8 -> 108.4 % CPU with FPS held (59.8 -> 59.6, p99 17.4 ms), fewer wakeups and less heat.
    /// </summary>
    static readonly (int at, uint orig, uint patched, string what)[] Libunity64_2017_40Patches =
    {
        (0x6F14F4, 0x2A0203F5, 0x52800035, "one job worker"),
    };

    public static void Libunity(string src, string dst)
    {
        var d = File.ReadAllBytes(src);
        (int at, uint orig, uint patched, string what)[] patches;
        if (d[4] != 2) patches = LibunityPatches;
        else
        {
            // Both 64-bit players are Unity 2017.4; 40f1 has the CreateJobQueue instruction at 0x6f14f4.
            var job = d.Length > 0x6F14F8 ? BinaryPrimitives.ReadUInt32LittleEndian(d.AsSpan(0x6F14F4)) : 0;
            patches = job == 0x2A0203F5 || job == 0x52800035 ? Libunity64_2017_40Patches : Libunity64Patches;
        }
        foreach (var (at, orig, patched, what) in patches)
        {
            var cur = BinaryPrimitives.ReadUInt32LittleEndian(d.AsSpan(at));
            if (cur == patched) continue;
            if (cur != orig) throw new Exception($"0x{at:x} ({what}): found 0x{cur:x8}, expected 0x{orig:x8}: not the analysed libunity");
            BinaryPrimitives.WriteUInt32LittleEndian(d.AsSpan(at), patched);
        }
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(dst))!);
        File.WriteAllBytes(dst, d);
        Console.WriteLine($"patched {patches.Length} sites -> {dst}");
    }
}
