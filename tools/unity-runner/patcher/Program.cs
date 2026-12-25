// Patches a Unity Mono game's managed assemblies so the Linux build runs on Unity's Android player.
// usage: patcher survey <ManagedDir>
//        env: PATCH_STREAMING=<dir> (required for asset bundles), PATCH_PERSISTENT=<dir> (saves), PATCH_FPS=<n> (frame rate target), PATCH_PADKEYS=1 (no keyboard keys from pad buttons), PATCH_ARGS="<game options>", diagnostics PATCH_NO_OCCLUSION, PATCH_NO_STENCIL,
//             PATCH_KEYLOG, PATCH_TRACE[_ALL]; add-ons PATCH_AKPLAYER=<dll>, PATCH_ANDROID_INPUT=<dll>, PATCH_REPLACE=<dll>[,<dll>]
//        patcher patch <SrcManagedDir> <DstManagedDir> <nativeLib1,nativeLib2,...>
//        patcher prepare <GameData> <UnityAndroidSupport> <OutAssets> [<ClassLibs>]
//        patcher prepare-il2cpp <GameData> <UnityAndroidSupport> <OutAssets>   (Windows IL2CPP builds, for the IL2CPP loader)
//        patcher settings <globalgamemanagers> key=value ...   (AudioManager.key / BuildSettings.key for those)
//        patcher streams <bin/Data> <out dir> <dir on the device>   (moves .resS/.resource data out of the APK; Unity 2021)
//        patcher libunity <in libunity.so> <out libunity.so>
//        patcher gles3 <shaderxlat> <work dir> <serialized file>...   (OpenGL ES 3 shaders for D3D11-only Unity 5.3, 2020.3, 2021 and 2022 shaders)
//        patcher roundtrip <layouts.json> <serialized file>...   (check: re-writes every object with a layout)
using Mono.Cecil;
using Mono.Cecil.Cil;
using Mono.Cecil.Rocks;

var mode = args[0];
switch (mode)
{
    case "prepare": Prep.Prepare(args[1], args[2], args[3], args.Length > 4 ? args[4] : null); return;
    case "prepare-il2cpp": Prep.PrepareIl2cpp(args[1], args[2], args[3]); return;
    case "settings": Prep.Settings(args[1], args.Skip(2)); return;
    case "libunity": Prep.Libunity(args[1], args[2]); return;
    case "streams": Streams.Move(args[1], args[2], args[3], args.Length > 4 ? args[4] : null); return;
    case "gles3": Gles3.Run(args[1], args[2], args.Skip(3)); return;
    case "dumpgles": Gles3.Dump(args[1], args[2], args.Length > 3 ? int.Parse(args[3]) : 6); return;
    case "roundtrip": Prep.Roundtrip(args[1], args.Skip(2)); return;
}
var src = args[1];
var resolver = new TokenResolver();
resolver.AddSearchDirectory(src);
// Deferred, not Immediate: Immediate reads security declarations while loading the assembly, and parsing their
// type names asks the assembly's public key token (SHA-1 before Tokens.Fix can fill it in; see Tokens.cs).
var rp = new ReaderParameters { AssemblyResolver = resolver, ReadingMode = ReadingMode.Deferred };
var skip = new[] { "mscorlib", "System", "Mono.", "UnityEngine", "Boo.", "UnityScript" };

if (mode == "survey")
{
    foreach (var f in Directory.GetFiles(src, "*.dll"))
    {
        var n = Path.GetFileNameWithoutExtension(f);
        AssemblyDefinition a;
        try { a = Tokens.Fix(AssemblyDefinition.ReadAssembly(f, rp)); } catch { continue; }
        var mods = new Dictionary<string, int>();
        var cmd = new List<string>();
        foreach (var t in a.MainModule.GetTypes())
            foreach (var m in t.Methods)
            {
                if (m.IsPInvokeImpl && m.PInvokeInfo != null)
                {
                    var mn = m.PInvokeInfo.Module.Name;
                    mods[mn] = mods.GetValueOrDefault(mn) + 1;
                }
                if (!m.HasBody) continue;
                foreach (var i in m.Body.Instructions)
                    if (i.Operand is MethodReference r && r.DeclaringType.FullName == "System.Environment" &&
                        (r.Name == "get_CommandLine" || r.Name == "GetCommandLineArgs"))
                        cmd.Add($"{t.FullName}.{m.Name} -> {r.Name}");
            }
        if (mods.Count == 0 && cmd.Count == 0) continue;
        Console.WriteLine($"== {n}");
        foreach (var kv in mods) Console.WriteLine($"  pinvoke {kv.Key}: {kv.Value}");
        foreach (var c in cmd) Console.WriteLine($"  cmdline {c}");
    }
    return;
}

if (mode == "patch")
{
    var dst = args[2];
    var libs = new HashSet<string>(args[3].Split(','), StringComparer.OrdinalIgnoreCase);
    // What the game sees as its command line: the desktop executable's name (EtG.x86_64, Stacklands.exe...).
    var gameDir = Path.GetDirectoryName(Path.GetFullPath(src).TrimEnd('/', Path.DirectorySeparatorChar))!;
    var exeName = Path.GetFileName(gameDir).Replace("_Data", "");
    exeName += Directory.Exists(Path.Combine(gameDir, "Plugins", "x86_64")) && Directory.GetFiles(Path.Combine(gameDir, "Plugins", "x86_64"), "*.dll").Length == 0 ? ".x86_64" : ".exe";
    exeName = Environment.GetEnvironmentVariable("PATCH_EXE") ?? exeName;
    // Real Wwise: PATCH_WWISE_EXPORTS=<file> lists the exports of an Android libAkSoundEngine.so (one per line).
    // AkSoundEngine calls stay native; only entry points missing from that library are stubbed.
    var wwiseFile = Environment.GetEnvironmentVariable("PATCH_WWISE_EXPORTS");
    var wwiseExports = wwiseFile != null ? new HashSet<string>(File.ReadAllLines(wwiseFile).Select(l => l.Trim()).Where(l => l.Length > 0)) : null;
    if (wwiseExports != null) libs.Remove("AkSoundEngine");
    // PortHub's own sound player: PATCH_AKPLAYER=<PortHub.AkPlayer.dll>. Each AkSoundEngine P/Invoke with a same-named,
    // same-signature method in PortHub.AkPlayer.Native calls it; the rest become stubs that report success.
    var akFile = Environment.GetEnvironmentVariable("PATCH_AKPLAYER");
    TypeDefinition? akNative = null;
    if (akFile != null)
    {
        resolver.AddSearchDirectory(Path.GetDirectoryName(Path.GetFullPath(akFile)));
        akNative = Tokens.Fix(AssemblyDefinition.ReadAssembly(akFile, rp)).MainModule.GetType("PortHub.AkPlayer.Native");
        if (akNative == null) throw new Exception("PortHub.AkPlayer.Native not found in " + akFile);
        libs.Remove("AkSoundEngine");
    }
    int akRouted = 0, akStubbed = 0, persistentFixed = 0;
    var missingWwise = new SortedSet<string>();
    Directory.CreateDirectory(dst);
    if (akFile != null) File.Copy(akFile, Path.Combine(dst, "PortHub.AkPlayer.dll"), true);
    // Android controllers for Input System games: PATCH_ANDROID_INPUT=<PortHub.AndroidInput.dll>. The Input System calls
    // PortHub.AndroidInput.AndroidGamepad.Register() once its own plugins are set up.
    var inputFile = Environment.GetEnvironmentVariable("PATCH_ANDROID_INPUT");
    MethodDefinition? inputRegister = null;
    if (inputFile != null)
    {
        inputRegister = Tokens.Fix(AssemblyDefinition.ReadAssembly(inputFile, rp)).MainModule.GetType("PortHub.AndroidInput.AndroidGamepad")?.Methods.FirstOrDefault(m => m.Name == "Register");
        if (inputRegister == null) throw new Exception("PortHub.AndroidInput.AndroidGamepad.Register not found in " + inputFile);
        File.Copy(inputFile, Path.Combine(dst, "PortHub.AndroidInput.dll"), true);
    }
    // Replacement assemblies: PATCH_REPLACE=<dll>[,<dll>...] are copied over the game's assemblies of the same file
    // name, which are then left alone (Ori and the Blind Forest: PortHub's J2i.Net.XInputWrapper reads the Android
    // controller instead of Windows XInput).
    var replaced = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    foreach (var r in (Environment.GetEnvironmentVariable("PATCH_REPLACE") ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries))
    {
        File.Copy(r, Path.Combine(dst, Path.GetFileName(r)), true);
        replaced.Add(Path.GetFileName(r));
        Console.WriteLine($"{Path.GetFileName(r)}: replaced by PortHub's");
    }
    foreach (var f in Directory.GetFiles(src, "*.dll"))
    {
        var n = Path.GetFileName(f);
        if (skip.Any(s => n.StartsWith(s)) || replaced.Contains(n)) continue;
        AssemblyDefinition a;
        try { a = Tokens.Fix(AssemblyDefinition.ReadAssembly(f, rp)); } catch { continue; }
        var mod = a.MainModule;
        int stubbed = 0, cmdFixed = 0;
        foreach (var t in mod.GetTypes())
            foreach (var m in t.Methods)
            {
                if (wwiseExports != null && m.IsPInvokeImpl && m.PInvokeInfo != null && StripExt(m.PInvokeInfo.Module.Name) == "AkSoundEngine"
                    && !wwiseExports.Contains(m.PInvokeInfo.EntryPoint ?? m.Name))
                {
                    missingWwise.Add(m.PInvokeInfo.EntryPoint ?? m.Name);
                    StubMethod(m, mod);
                    stubbed++;
                    continue;
                }
                if (akNative != null && m.IsPInvokeImpl && m.PInvokeInfo != null && StripExt(m.PInvokeInfo.Module.Name) == "AkSoundEngine")
                {
                    var entry = m.PInvokeInfo.EntryPoint ?? m.Name;
                    var target = akNative.Methods.FirstOrDefault(x => x.Name == entry && x.IsStatic && x.IsPublic &&
                        SameReturn(x.ReturnType.FullName, m.ReturnType.FullName) && x.Parameters.Count == m.Parameters.Count &&
                        x.Parameters.Select(q => q.ParameterType.FullName).SequenceEqual(m.Parameters.Select(q => q.ParameterType.FullName)));
                    if (target != null) { RouteMethod(m, mod.ImportReference(target)); akRouted++; }
                    else
                    {
                        // AKRESULT comes back as Int32: report Success, except for field getters and sizes
                        bool result = m.ReturnType.FullName == "System.Int32" && !entry.EndsWith("_get") && !entry.Contains("GetSizeOf") && !entry.EndsWith("_Get");
                        StubMethod(m, mod, result ? 1 : (int?)null); akStubbed++;
                    }
                    stubbed++;
                    continue;
                }
                if (m.IsPInvokeImpl && m.PInvokeInfo != null && (libs.Contains(StripExt(m.PInvokeInfo.Module.Name)) || IsGalaxy(m.PInvokeInfo.Module.Name)))
                {
                    StubMethod(m, mod);
                    stubbed++;
                    continue;
                }
                if (!m.HasBody) continue;
                var il = m.Body.GetILProcessor();
                foreach (var i in m.Body.Instructions.ToList())
                {
                    // Asset bundles must be on normal storage: async texture uploads can't read them from inside the APK.
                    var sa = Environment.GetEnvironmentVariable("PATCH_STREAMING");
                    if (sa != null && i.Operand is MethodReference sr && sr.DeclaringType.FullName == "UnityEngine.Application" && sr.Name == "get_streamingAssetsPath")
                    { i.OpCode = OpCodes.Ldstr; i.Operand = sa; cmdFixed++; continue; }
                    // Saves in shared storage (PATCH_PERSISTENT=<dir>): they then outlive the game's app, so it can be
                    // reinstalled or re-signed without losing them, and PortHub can put Steam Cloud saves there.
                    var pd = Environment.GetEnvironmentVariable("PATCH_PERSISTENT");
                    if (pd != null && i.Operand is MethodReference pr && pr.DeclaringType.FullName == "UnityEngine.Application" && pr.Name == "get_persistentDataPath")
                    { i.OpCode = OpCodes.Ldstr; i.Operand = pd; cmdFixed++; persistentFixed++; continue; }
                    // Games that read their data folder as files (PATCH_DATAPATH=<dir>, e.g. Risk of Rain 2 reads
                    // <dataPath>/StreamingAssets/Language through its own file system): on Android dataPath is the APK
                    // file, so point it at the folder in storage that holds StreamingAssets.
                    var dp = Environment.GetEnvironmentVariable("PATCH_DATAPATH");
                    if (dp != null && i.Operand is MethodReference dr && dr.DeclaringType.FullName == "UnityEngine.Application" && dr.Name == "get_dataPath")
                    { i.OpCode = OpCodes.Ldstr; i.Operand = dp; cmdFixed++; continue; }
                    // The working directory is "/" on Android (read-only); on the desktop it's the game's folder.
                    // Risk of Rain 2's mod loader creates <cwd>/Mods.
                    if (dp != null && i.Operand is MethodReference cr && cr.DeclaringType.FullName == "System.Environment" && cr.Name == "get_CurrentDirectory")
                    { i.OpCode = OpCodes.Ldstr; i.Operand = dp; cmdFixed++; continue; }
                    if (i.Operand is not MethodReference r || r.DeclaringType.FullName != "System.Environment") continue;
                    // PATCH_ARGS="-opt -opt": launch options the game reads from its own command line (Darkwood: -forceTexUnload).
                    var gameArgs = (Environment.GetEnvironmentVariable("PATCH_ARGS") ?? "").Split(' ', StringSplitOptions.RemoveEmptyEntries);
                    if (r.Name == "get_CommandLine") { i.OpCode = OpCodes.Ldstr; i.Operand = string.Join(" ", gameArgs.Prepend(exeName)); cmdFixed++; }
                    else if (r.Name == "GetCommandLineArgs")
                    {
                        // new string[] { exeName, args... }
                        i.OpCode = OpCodes.Ldc_I4; i.Operand = 1 + gameArgs.Length;
                        var at = i;
                        void Add(Instruction x) { il.InsertAfter(at, x); at = x; }
                        Add(il.Create(OpCodes.Newarr, mod.TypeSystem.String));
                        int k = 0;
                        foreach (var arg in gameArgs.Prepend(exeName))
                        {
                            Add(il.Create(OpCodes.Dup)); Add(il.Create(OpCodes.Ldc_I4, k++));
                            Add(il.Create(OpCodes.Ldstr, arg)); Add(il.Create(OpCodes.Stelem_Ref));
                        }
                        cmdFixed++;
                    }
                }
            }
        // Android Wwise: SetBasePath only feeds the APK-asset and OBB locations, so banks on storage are never found.
        // Also register the same folder with AddBasePath (a plain-file location): `dup; call AddBasePath; pop` before it.
        var akInit = mod.GetType("AkSoundEngineController")?.Methods.FirstOrDefault(m => m.Name == "Init" && m.HasBody);
        if (wwiseExports != null && akInit != null)
        {
            var ins = akInit.Body.Instructions;
            var addRef = ins.Select(x => x.Operand as MethodReference).FirstOrDefault(r => r != null && r.DeclaringType.Name == "AkSoundEngine" && r.Name == "AddBasePath");
            var il = akInit.Body.GetILProcessor();
            foreach (var x in ins.ToList())
                if (addRef != null && x.Operand is MethodReference r && r.DeclaringType.Name == "AkSoundEngine" && r.Name == "SetBasePath" && r.Parameters.Count == 1)
                {
                    il.InsertBefore(x, il.Create(OpCodes.Dup));
                    il.InsertBefore(x, il.Create(OpCodes.Call, addRef));
                    il.InsertBefore(x, il.Create(OpCodes.Pop));
                    cmdFixed++;
                }
        }
        // Ori and the Blind Forest keeps its saves in %LocalAppData%, or else the current directory ("/" on Android):
        // OutputFolder.get_AppData returns the saves folder (PATCH_PERSISTENT) instead.
        var appData = mod.GetType("OutputFolder")?.Methods.FirstOrDefault(m => m.Name == "get_AppData" && m.HasBody);
        var persistent = Environment.GetEnvironmentVariable("PATCH_PERSISTENT");
        if (appData != null && persistent != null)
        {
            appData.Body.Instructions.Clear(); appData.Body.ExceptionHandlers.Clear();
            var il = appData.Body.GetILProcessor();
            il.Emit(OpCodes.Ldstr, persistent); il.Emit(OpCodes.Ret);
            cmdFixed++;
        }
        // Enter the Gungeon: the foyer loader waits for the Wwise bank callback, which a stub never makes.
        // AttemptSoundEngineInitializationAsync becomes "AUDIO_ENABLED = true; return".
        var gm = mod.GetType("GameManager");
        var asyncInit = gm?.Methods.FirstOrDefault(m => m.Name == "AttemptSoundEngineInitializationAsync");
        var audioFlag = gm?.Fields.FirstOrDefault(f => f.Name == "AUDIO_ENABLED");
        if (asyncInit != null && audioFlag != null && libs.Contains("AkSoundEngine"))
        {
            var il = asyncInit.Body.GetILProcessor();
            var first = asyncInit.Body.Instructions[0];
            il.InsertBefore(first, il.Create(OpCodes.Ldc_I4_1));
            il.InsertBefore(first, il.Create(OpCodes.Stsfld, audioFlag));
            il.InsertBefore(first, il.Create(OpCodes.Ret));
            cmdFixed++;
        }
        // Risk of Rain 2: content loading waits until every Wwise bank load has called back, which a stub never does.
        // SoundbankLoader.doneLoading reports true.
        var rorBanks = mod.GetType("RoR2.WwiseUtils.SoundbankLoader")?.Methods.FirstOrDefault(m => m.Name == "get_doneLoading" && m.HasBody);
        if (rorBanks != null && libs.Contains("AkSoundEngine"))
        {
            var il = rorBanks.Body.GetILProcessor();
            il.InsertBefore(rorBanks.Body.Instructions[0], il.Create(OpCodes.Ret));
            il.InsertBefore(rorBanks.Body.Instructions[0], il.Create(OpCodes.Ldc_I4_1));
            cmdFixed++;
        }
        // Risk of Rain 2 shows "Startup Failure" (quit only) when Steamworks didn't start, which a stubbed steam_api
        // never does. Reads of RoR2Application.steamworksFailed give false; the game carries on without Steam.
        if (libs.Contains("steam_api64") && mod.GetType("RoR2.RoR2Application") is { } ror2App)
            foreach (var t in mod.GetTypes())
                foreach (var m in t.Methods.Where(m => m.HasBody))
                    foreach (var x in m.Body.Instructions.ToList())
                        if (x.OpCode == OpCodes.Ldfld && x.Operand is FieldReference fr && fr.Name == "steamworksFailed" && fr.DeclaringType.FullName == "RoR2.RoR2Application")
                        {
                            x.OpCode = OpCodes.Pop; x.Operand = null;
                            m.Body.GetILProcessor().InsertAfter(x, Instruction.Create(OpCodes.Ldc_I4_0));
                            cmdFixed++;
                        }
        // Risk of Rain 2 runs single-player as a host its own client connects to, and the client's login carries the
        // Steam ID and a Steam auth ticket. With no Steam client they are a fixed ID (1) and an empty ticket.
        var platformAuth = mod.GetType("RoR2.Networking.NetworkManagerSystemSteam")?.Methods.FirstOrDefault(m => m.Name == "PlatformAuth" && m.HasBody);
        if (platformAuth != null && libs.Contains("steam_api64"))
        {
            var il = platformAuth.Body.GetILProcessor();
            foreach (var x in platformAuth.Body.Instructions.ToList())
            {
                if (x.Operand is not MethodReference r || r.DeclaringType.FullName != "Facepunch.Steamworks.Client" || r.Name != "get_Instance") continue;
                var next = x.Next;
                if (next.Operand is MethodReference sidRef && sidRef.Name == "get_SteamId")
                {   // Client.Instance.SteamId -> 1UL
                    x.OpCode = OpCodes.Ldc_I8; x.Operand = 1L;
                    il.Remove(next);
                }
                else if (next.Operand is MethodReference authRef && authRef.Name == "get_Auth" && next.Next.Next.OpCode == OpCodes.Ldfld)
                {   // Client.Instance.Auth.GetAuthSessionTicket().Data -> new byte[0]
                    x.OpCode = OpCodes.Ldc_I4_0; x.Operand = null;
                    var ticket = next.Next; var data = ticket.Next;
                    next.OpCode = OpCodes.Newarr; next.Operand = mod.TypeSystem.Byte;
                    il.Remove(ticket); il.Remove(data);
                }
                cmdFixed++;
            }
        }
        // Addressables: the catalog holds each bundle's CRC, and converted bundles (gles3) no longer match it, so the
        // player refuses them ("CRC Mismatch"). AssetBundleRequestOptions.Crc reports 0, which skips the check.
        var abOptions = mod.GetType("UnityEngine.ResourceManagement.ResourceProviders.AssetBundleRequestOptions")?.Methods.FirstOrDefault(m => m.Name == "get_Crc" && m.HasBody);
        if (abOptions != null)
        {
            var il = abOptions.Body.GetILProcessor();
            il.InsertBefore(abOptions.Body.Instructions[0], il.Create(OpCodes.Ret));
            il.InsertBefore(abOptions.Body.Instructions[0], il.Create(OpCodes.Ldc_I4_0));
            cmdFixed++;
        }
        // Risk of Rain 2: with every Post Processing pass flip-corrected (gles3) the world is still upside down, in
        // every scene. The pass that ends the stack (Uber or FinalPass, through PostProcessLayer.ApplyFlip) flips
        // once more on GL to make up for it: _UVTransform (1, -1, 0, 1) whatever the camera's target.
        var applyFlip = File.Exists(Path.Combine(src, "RoR2.dll")) ? mod.GetType("UnityEngine.Rendering.PostProcessing.PostProcessLayer")?.Methods.FirstOrDefault(m => m.Name == "ApplyFlip" && m.HasBody) : null;
        if (applyFlip != null)
        {
            var ins = applyFlip.Body.Instructions;
            var setv = ins.FirstOrDefault(i => i.OpCode == OpCodes.Ldsfld && i.Operand is FieldReference fr && fr.Name == "UVTransform");
            var consts = setv == null ? new List<Instruction>() : ins.SkipWhile(i => i != setv).Skip(1).Take(4).ToList();
            if (consts.Count == 4 && consts.All(i => i.OpCode == OpCodes.Ldc_R4) && setv!.Previous?.OpCode == OpCodes.Ldarg_2)
            {
                consts[1].Operand = -1f; consts[3].Operand = 1f;
                var il = applyFlip.Body.GetILProcessor();
                il.InsertBefore(ins[0], il.Create(OpCodes.Br, setv.Previous));
                cmdFixed++;
            }
            else Console.WriteLine("  warning: PostProcessLayer.ApplyFlip not as expected, left alone");
        }
        // Risk of Rain 2: Unity's Android player reports the pad's Start as Enter too, and Enter opens the chat box
        // (and with it the on-screen keyboard). There is no chat without Steam: Enter no longer opens it.
        var chatUpdate = mod.GetType("RoR2.UI.ChatBox")?.Methods.FirstOrDefault(m => m.Name == "Update" && m.HasBody);
        if (chatUpdate != null)
        {
            int enterChecks = 0;
            foreach (var x in chatUpdate.Body.Instructions.ToList())
                if (x.OpCode == OpCodes.Call && x.Operand is MethodReference q && q.DeclaringType.FullName == "UnityEngine.Input" && q.Name == "GetKeyDown"
                    && x.Previous != null && (x.Previous.OpCode == OpCodes.Ldc_I4_S && Convert.ToInt32(x.Previous.Operand) == 13 || x.Previous.OpCode == OpCodes.Ldc_I4 && (int)x.Previous.Operand == 271))
                { x.Previous.OpCode = OpCodes.Nop; x.Previous.Operand = null; x.OpCode = OpCodes.Ldc_I4_0; x.Operand = null; enterChecks++; }
            if (enterChecks == 2) cmdFixed++; else Console.WriteLine($"  warning: ChatBox.Update not as expected ({enterChecks} Enter checks)");
        }
        // UImGui (Dear ImGui debug overlay, e.g. Stacklands): with cimgui stubbed its components throw every frame.
        // Their Unity messages (OnEnable, Update...) return at once instead.
        if (libs.Contains("cimgui"))
        {
            var messages = new HashSet<string> { "Awake", "Start", "OnEnable", "OnDisable", "Update", "LateUpdate", "OnDestroy", "OnGUI" };
            foreach (var t in mod.GetTypes().Where(t => t.Namespace == "UImGui" || t.Namespace.StartsWith("UImGui.")))
                foreach (var m in t.Methods.Where(m => m.HasBody && !m.IsStatic && messages.Contains(m.Name) && m.Parameters.Count == 0 && m.ReturnType.FullName == "System.Void"))
                {
                    m.Body.GetILProcessor().InsertBefore(m.Body.Instructions[0], Instruction.Create(OpCodes.Ret));
                    cmdFixed++;
                }
        }
        // GOG's copies may use its Galaxy library, which has no Android version. Starting it fails the way it says it can
        // (GalaxyInstance.Error), which games expect: it also happens on a PC where Galaxy can't start.
        var galaxy = mod.GetType("Galaxy.Api.GalaxyInstance");
        var galaxyError = galaxy?.NestedTypes.FirstOrDefault(x => x.Name == "Error")?.Methods.FirstOrDefault(m => m.IsConstructor && !m.IsStatic && m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String");
        if (galaxyError != null)
            foreach (var m in galaxy!.Methods.Where(m => m.Name == "Init" && m.HasBody))
            {
                m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
                var il = m.Body.GetILProcessor();
                il.Emit(OpCodes.Ldstr, "GOG Galaxy isn't available on Android"); il.Emit(OpCodes.Newobj, galaxyError); il.Emit(OpCodes.Throw);
                cmdFixed++;
            }
        // Steamworks.NET's SteamManager (e.g. Bomb Rush Cyberfunk) quits the game when SteamAPI_Init fails, which a
        // stubbed steam_api always does. The game carries on without Steam instead.
        var steamMgr = mod.GetType("SteamManager");
        if (steamMgr != null && (libs.Contains("steam_api64") || libs.Contains("steam_api")))
            foreach (var m in steamMgr.Methods.Where(m => m.HasBody))
                foreach (var x in m.Body.Instructions.ToList())
                    if (x.OpCode == OpCodes.Call && x.Operand is MethodReference q && q.Name == "QuitApplication" && q.Parameters.Count == 1)
                    { x.OpCode = OpCodes.Pop; x.Operand = null; cmdFixed++; }
        // Steamworks.NET checks that Steam is initialized before every call and throws otherwise; with steam_api
        // stubbed it never is. The checks return at once, and the stubbed calls give back zeros and nulls.
        var interop = mod.GetType("Steamworks.InteropHelp");
        if (interop != null && (libs.Contains("steam_api64") || libs.Contains("steam_api")))
            foreach (var m in interop.Methods.Where(m => m.Name.StartsWith("TestIfAvailable") && m.HasBody && m.ReturnType.FullName == "System.Void"))
            {
                m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
                m.Body.GetILProcessor().Emit(OpCodes.Ret);
                cmdFixed++;
            }
        // The callback dispatcher is set up by SteamAPI.Init, which fails: RunFrame throws "Callback dispatcher is not
        // initialized" (Bomb Rush Cyberfunk calls SteamAPI.RunCallbacks while saving on pause). With no Steam there are
        // no callbacks to run.
        var dispatcher = mod.GetType("Steamworks.CallbackDispatcher")?.Methods.FirstOrDefault(m => m.Name == "RunFrame" && m.HasBody && m.ReturnType.FullName == "System.Void");
        if (dispatcher != null && (libs.Contains("steam_api64") || libs.Contains("steam_api")))
        {
            dispatcher.Body.Instructions.Clear(); dispatcher.Body.ExceptionHandlers.Clear(); dispatcher.Body.Variables.Clear();
            dispatcher.Body.GetILProcessor().Emit(OpCodes.Ret);
            cmdFixed++;
        }
        // Bomb Rush Cyberfunk keeps its saves in Steam Cloud (SteamRemoteStorage), which is stubbed: every save and
        // load goes to its local copy instead, <persistentDataPath>/SaveData/<file>.
        var fileTx = mod.GetType("Reptile.AFileTransaction")?.Methods.FirstOrDefault(m => m.Name == "get_IsLocal" && m.HasBody);
        if (fileTx != null && libs.Contains("steam_api64"))
        {
            fileTx.Body.Instructions.Clear();
            var fil = fileTx.Body.GetILProcessor();
            fil.Emit(OpCodes.Ldc_I4_1); fil.Emit(OpCodes.Ret);
            cmdFixed++;
        }
        // Bomb Rush Cyberfunk identifies controllers through Steam Input; its plain Rewired handler takes the same
        // arguments and needs no Steam.
        var guidFactory = mod.GetType("Reptile.ControllerGuidHandlerFactory")?.Methods.FirstOrDefault(m => m.Name == "CreateRewiredControllerGuidHandler" && m.HasBody);
        var rewiredGuidCtor = mod.GetType("Reptile.RewiredControllerGuidHandler")?.Methods.FirstOrDefault(m => m.IsConstructor && !m.IsStatic && m.Parameters.Count == 2);
        if (guidFactory != null && rewiredGuidCtor != null && libs.Contains("steam_api64"))
            foreach (var x in guidFactory.Body.Instructions)
                if (x.OpCode == OpCodes.Newobj && x.Operand is MethodReference c && c.DeclaringType.Name == "SteamControllerGuidHandler")
                { x.Operand = rewiredGuidCtor; cmdFixed++; }
        // Rewired's InputManager script is compiled into the game with per-platform #if blocks, so a desktop build
        // tells Rewired it runs on Windows/Linux/macOS. It then never tries its Android controller definitions, and
        // every Android gamepad is an unknown joystick (Bomb Rush Cyberfunk: inverted Y, no triggers, Start or Select).
        // DetectPlatform reports Android (Rewired.Platforms.Platform.Android = 7) instead.
        var rwDetect = mod.GetType("Rewired.InputManager")?.Methods.FirstOrDefault(m => m.Name == "DetectPlatform" && m.HasBody);
        if (rwDetect != null)
            foreach (var x in rwDetect.Body.Instructions)
                if (x.OpCode == OpCodes.Stfld && x.Operand is FieldReference pf && pf.Name == "platform" && pf.FieldType.Name == "Platform"
                    && x.Previous.OpCode.Code is Code.Ldc_I4_1 or Code.Ldc_I4_4 or Code.Ldc_I4_6)
                { x.Previous.OpCode = OpCodes.Ldc_I4_7; cmdFixed++; }
        // MonoMod (used by Harmony, which Stacklands' mod loader creates for every mod) finds the OS by reading
        // /proc/sys/kernel/ostype. Android's SELinux hides that file from apps, so the platform stays Unknown, and the
        // next step's Is(Linux) asks for the platform again: endless recursion, a stack overflow as soon as a mod
        // loads (Samsung S23+). Starting from Linux (137) instead of Unknown gives what a readable file would: Linux,
        // then Android from /data and /system/build.prop.
        var monoModPlatform = mod.GetType("MonoMod.Utils.PlatformHelper")?.Methods.FirstOrDefault(m => m.Name == "DeterminePlatform" && m.HasBody);
        if (monoModPlatform != null)
        {
            var ins0 = monoModPlatform.Body.Instructions;
            if (ins0.Count > 1 && ins0[0].OpCode == OpCodes.Ldc_I4_S && Convert.ToInt32(ins0[0].Operand) == 17
                && ins0[1].OpCode == OpCodes.Stsfld && ins0[1].Operand is FieldReference cf && cf.Name == "_current")
            { ins0[0].OpCode = OpCodes.Ldc_I4; ins0[0].Operand = 137; cmdFixed++; }
            else Console.Error.WriteLine("  warning: MonoMod's PlatformHelper.DeterminePlatform not as expected; left alone");
        }
        var pluginInit = inputRegister == null ? null : mod.GetType("UnityEngine.InputSystem.InputSystem")?.Methods.FirstOrDefault(m => m.Name == "PerformDefaultPluginInitialization" && m.HasBody);
        if (pluginInit != null)
        {
            var pil = pluginInit.Body.GetILProcessor();
            foreach (var x in pluginInit.Body.Instructions.Where(x => x.OpCode == OpCodes.Ret).ToList())
                pil.InsertBefore(x, pil.Create(OpCodes.Call, mod.ImportReference(inputRegister)));
            cmdFixed++;
        }
        else if (inputRegister != null && mod.Assembly.Name.Name == "Unity.InputSystem")
            Console.Error.WriteLine("  warning: InputSystem.PerformDefaultPluginInitialization not found; controllers not added");
        // Diagnostic (PATCH_NO_STENCIL=1): GameOptions.SupportsStencil -> false selects the game's no-stencil player shader.
        var stencil = mod.GetType("GameOptions")?.Methods.FirstOrDefault(m => m.Name == "get_SupportsStencil");
        if (stencil != null && Environment.GetEnvironmentVariable("PATCH_NO_STENCIL") == "1")
        {
            stencil.Body.Instructions.Clear(); stencil.Body.ExceptionHandlers.Clear();
            var sil = stencil.Body.GetILProcessor();
            sil.Emit(OpCodes.Ldc_I4_0); sil.Emit(OpCodes.Ret);
            cmdFixed++;
        }
        // Fog-of-war texture: created as ARGB32, which this player's Vulkan path uploads with the channels shuffled.
        // RGBA32 holds the same Color[] data without any reordering.
        var genOcc = mod.GetType("OcclusionLayer")?.Methods.FirstOrDefault(m => m.Name == "GenerateOcclusionTexture");
        if (genOcc != null)
            foreach (var i in genOcc.Body.Instructions)
                if (i.OpCode == OpCodes.Newobj && i.Operand is MethodReference ctorRef && ctorRef.DeclaringType.Name == "Texture2D" &&
                    i.Previous.OpCode == OpCodes.Ldc_I4_0 && i.Previous.Previous.OpCode == OpCodes.Ldc_I4_5)
                { i.Previous.Previous.OpCode = OpCodes.Ldc_I4_4; cmdFixed++; }
        // Diagnostic (PATCH_NO_OCCLUSION=1): skip the fog-of-war pass entirely.
        var occ = mod.GetType("Pixelator")?.Methods.FirstOrDefault(m => m.Name == "DoOcclusionUpdate");
        if (occ != null && Environment.GetEnvironmentVariable("PATCH_NO_OCCLUSION") == "1")
        {
            var i0 = occ.Body.Instructions[1]; // ldarg.0; ldfld DoOcclusionLayer
            var oil = occ.Body.GetILProcessor();
            oil.InsertBefore(i0, oil.Create(OpCodes.Pop));
            i0.OpCode = OpCodes.Ldc_I4_0; i0.Operand = null;
            cmdFixed++;
        }
        // Gungeon unfaded layer (intro text): the game draws it into a 480x270 texture cleared to pure red, then a compositor
        // shows the layer wherever it is not exactly red. On this player some near-red pixels slip through as a red line under
        // the intro cards. Instead, the layer camera draws straight onto the faded image (no clear) and the compositor is skipped.
        foreach (var m in mod.GetType("Pixelator")?.Methods.Where(m => m.HasBody && m.Name.StartsWith("RenderGame_")) ?? Enumerable.Empty<MethodDefinition>())
        {
            var ins = m.Body.Instructions; var cil = m.Body.GetILProcessor();
            for (int k = 3; k < ins.Count - 1; k++)
            {
                if (!(ins[k].OpCode == OpCodes.Call && ins[k].Operand is MethodReference gt && gt.Name == "GetTemporary" && gt.Parameters.Count == 2 &&
                      ins[k - 1].Operand is MethodReference vp && vp.Name == "get_V_PIXELS" && ins[k - 2].Operand is MethodReference hp && hp.Name == "get_H_PIXELS")) continue;
                var layerVar = ins[k + 1].Operand as VariableDefinition; if (layerVar == null) continue;
                bool IsLayer(Instruction x) => x.OpCode.Code == Code.Ldloc_S || x.OpCode.Code == Code.Ldloc ? x.Operand == layerVar : false;
                bool target = false, clearFl = false, blit = false;
                for (int j = k + 2; j < ins.Count && !blit; j++)
                {
                    var x = ins[j]; var callee = (ins[j].Operand as MethodReference)?.Name;
                    var next = j + 1 < ins.Count ? ins[j + 1].Operand as MethodReference : null;
                    if (!target && IsLayer(x) && next?.Name == "set_targetTexture") { x.OpCode = OpCodes.Ldarg_2; x.Operand = null; target = true; }
                    else if (!clearFl && x.OpCode == OpCodes.Ldc_I4_2 && next?.Name == "set_clearFlags") { x.OpCode = OpCodes.Ldc_I4_3; clearFl = true; }
                    else if (x.OpCode == OpCodes.Call && callee == "Blit" && ((MethodReference)x.Operand).Parameters.Count == 3 && IsLayer(ins[j - 4]))
                    { x.OpCode = OpCodes.Pop; x.Operand = null; cil.InsertAfter(x, cil.Create(OpCodes.Pop)); cil.InsertAfter(x, cil.Create(OpCodes.Pop)); blit = true; }
                }
                if (target && clearFl && blit) cmdFixed++;
                else Console.Error.WriteLine($"  warning: unfaded-layer patch incomplete in {m.Name} ({target},{clearFl},{blit})");
            }
        }
        // Gungeon lighting mask: RenderGBuffer* redraws the whole scene into a sprite mask (no clear), depth-testing against the
        // main scene render's depth buffer. On this Vulkan player that borrowed depth is stale, so bullets come out partly
        // masked (dark crescents) and leave copies at old positions. The mask texture has its own 24-bit depth: use it, cleared.
        foreach (var m in mod.GetType("Pixelator")?.Methods.Where(m => m.HasBody && m.Name.StartsWith("RenderGBuffer")) ?? Enumerable.Empty<MethodDefinition>())
        {
            var ins = m.Body.Instructions; var cil = m.Body.GetILProcessor();
            for (int k = 3; k < ins.Count; k++)
            {
                if (!(ins[k].Operand is MethodReference st && st.Name == "SetTargetBuffers" && ins[k - 1].OpCode == OpCodes.Ldarg_3 &&
                      ins[k - 2].Operand is MethodReference cb && cb.Name == "get_colorBuffer")) continue;
                var tex = ins[k - 3];
                if (!tex.OpCode.Name.StartsWith("ldloc")) { Console.Error.WriteLine($"  warning: lighting-mask patch skipped in {m.Name}"); continue; }
                int c = k - 4; while (c > 0 && c > k - 16 && !(ins[c].OpCode == OpCodes.Ldc_I4_4 && ins[c + 1].Operand is MethodReference sc && sc.Name == "set_clearFlags")) c--;
                if (c <= k - 16 || c <= 0) { Console.Error.WriteLine($"  warning: lighting-mask patch incomplete in {m.Name}"); continue; }
                ins[c].OpCode = OpCodes.Ldc_I4_3;                                  // clear depth only (the colour was just filled black)
                var depthGetter = new MethodReference("get_depthBuffer", cb.ReturnType, cb.DeclaringType) { HasThis = true };
                ins[k - 1].OpCode = tex.OpCode; ins[k - 1].Operand = tex.Operand;   // ldarg.3 -> ldloc tex
                cil.InsertAfter(ins[k - 1], cil.Create(OpCodes.Callvirt, mod.ImportReference(depthGetter)));
                cmdFixed++; k++;
            }
        }
        // Gungeon render textures: Pixelator takes pooled RenderTexture.GetTemporary textures every frame and some passes draw
        // over what is already there. On this Vulkan player a reused texture keeps old frames, which showed up as bullet
        // trails and half-hidden bullets until a pause made the game allocate fresh ones. Every one is now handed out cleared.
        cmdFixed += ClearedTemporaries(mod);
        // Diagnostic (PATCH_CAPTURE=<file>): record the sound engine's final mix from start-up, for comparing two players.
        var capFile = Environment.GetEnvironmentVariable("PATCH_CAPTURE");
        var capInit = mod.GetType("AkSoundEngineController")?.Methods.FirstOrDefault(m => m.Name == "Init" && m.HasBody);
        var startCap = mod.GetType("AkSoundEngine")?.Methods.FirstOrDefault(m => m.Name == "StartOutputCapture");
        if (capFile != null && capInit != null && startCap != null)
        {
            var sbp = capInit.Body.Instructions.FirstOrDefault(i => i.Operand is MethodReference r && r.Name == "SetBasePath");
            if (sbp != null)
            {
                var after = sbp.Next; var cil = capInit.Body.GetILProcessor();
                var log = mod.GetTypes().SelectMany(t => t.Methods).Where(m => m.HasBody).SelectMany(m => m.Body.Instructions)
                    .Select(x => x.Operand as MethodReference).First(r => r != null && r.DeclaringType.FullName == "UnityEngine.Debug" && r.Name == "Log" && r.Parameters.Count == 1);
                cil.InsertAfter(after, cil.Create(OpCodes.Call, log));
                cil.InsertAfter(after, cil.Create(OpCodes.Call, mod.ImportReference(mod.TypeSystem.String.Resolve().Methods.First(m => m.Name == "Concat" && m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.Object"))));
                cil.InsertAfter(after, cil.Create(OpCodes.Box, startCap.ReturnType));
                cil.InsertAfter(after, cil.Create(OpCodes.Call, startCap));
                // Wwise prefixes writes with the main base path (inside the APK here), so point it at the capture's folder first
                int slash = capFile.LastIndexOf('/');
                cil.InsertAfter(after, cil.Create(OpCodes.Ldstr, slash >= 0 ? capFile.Substring(slash + 1) : capFile));
                cil.InsertAfter(after, cil.Create(OpCodes.Ldstr, "PORTHUB output capture: "));
                if (slash >= 0)
                {
                    cil.InsertAfter(after, cil.Create(OpCodes.Pop));
                    cil.InsertAfter(after, cil.Create(OpCodes.Call, (MethodReference)sbp.Operand));
                    cil.InsertAfter(after, cil.Create(OpCodes.Ldstr, capFile.Substring(0, slash + 1)));
                }
                cmdFixed++;
            }
        }
        cmdFixed += Shims(mod);
        cmdFixed += LockPlayMaker(mod);
        if ((libs.Contains("steam_api64") || libs.Contains("steam_api"))) cmdFixed += NullSafeFacepunch(mod);
        // InControl's Android controller layouts label the Xbox Start/View buttons "Menu"/"View"; games bind
        // Start/Back (what XInput reports on Windows). Relabel them so Start pauses and View opens Back actions.
        foreach (var t in mod.GetTypes().Where(t => t.Namespace == "InControl" && t.Name.Contains("Android")))
            foreach (var ctor in t.Methods.Where(m => m.IsConstructor && m.HasBody))
            {
                var ins = ctor.Body.Instructions;
                for (int k = 0; k + 1 < ins.Count; k++)
                    if (ins[k + 1].OpCode == OpCodes.Stfld && ins[k + 1].Operand is FieldReference fr && fr.Name == "Target" &&
                        fr.DeclaringType.Name == "InputControlMapping" && ins[k].OpCode == OpCodes.Ldc_I4_S &&
                        ins[k].Operand is sbyte sv && (sv == 106 || sv == 109))
                    { ins[k].Operand = (sbyte)(sv == 106 ? 101 : 100); cmdFixed++; }
            }
        // Slime Rancher starts at 800x600 and applies the resolution its profile names, which may come from a PC (Steam
        // Cloud). The Android player stretches any other shape over the whole screen, so a size that is that default,
        // larger than the screen or another shape becomes the screen's own; smaller ones chosen in the options stay.
        var srRes = mod.GetType("OptionsDirector")?.Methods.FirstOrDefault(m => m.Name == "SetScreenResolution" && m.HasBody && m.Parameters.Count == 3);
        var srScreen = srRes == null ? null : mod.GetTypeReferences().FirstOrDefault(r => r.FullName == "UnityEngine.Screen")?.Resolve();
        if (srRes != null && srScreen != null)
        {
            var display = srScreen.Module.GetType("UnityEngine.Display");
            var math = new TypeReference("System", "Math", mod, mod.TypeSystem.CoreLibrary).Resolve();
            MethodReference Sized(string n) => mod.ImportReference(math.Methods.First(m => m.Name == n && m.Parameters[0].ParameterType.FullName == "System.Int32"));
            var main = mod.ImportReference(display.Methods.First(m => m.Name == "get_main"));
            var sw = mod.ImportReference(display.Methods.First(m => m.Name == "get_systemWidth"));
            var sh = mod.ImportReference(display.Methods.First(m => m.Name == "get_systemHeight"));
            var body = srRes.Body; var first = body.Instructions[0]; var il = body.GetILProcessor();
            var w = new VariableDefinition(mod.TypeSystem.Int32); var h = new VariableDefinition(mod.TypeSystem.Int32);
            body.InitLocals = true; body.Variables.Add(w); body.Variables.Add(h);
            Instruction own = il.Create(OpCodes.Ldloc, w);
            void Add(OpCode op, object? arg = null) => il.InsertBefore(first, arg switch
            {
                MethodReference r => il.Create(op, r), VariableDefinition v => il.Create(op, v), Instruction t => il.Create(op, t), ParameterDefinition p => il.Create(op, p), int n => il.Create(op, n), _ => il.Create(op),
            });
            foreach (var (v, pick) in new[] { (w, "Max"), (h, "Min") })
            {
                Add(OpCodes.Call, main); Add(OpCodes.Callvirt, sw); Add(OpCodes.Call, main); Add(OpCodes.Callvirt, sh);
                Add(OpCodes.Call, Sized(pick)); Add(OpCodes.Stloc, v);
            }
            Add(OpCodes.Ldarg_1); Add(OpCodes.Ldc_I4, 800); Add(OpCodes.Ble, own);
            Add(OpCodes.Ldarg_1); Add(OpCodes.Ldloc, w); Add(OpCodes.Bgt, own);
            Add(OpCodes.Ldarg_1); Add(OpCodes.Ldloc, h); Add(OpCodes.Mul); Add(OpCodes.Ldarg_2); Add(OpCodes.Ldloc, w); Add(OpCodes.Mul); Add(OpCodes.Sub);
            Add(OpCodes.Call, Sized("Abs"));
            Add(OpCodes.Ldloc, w); Add(OpCodes.Ldloc, h); Add(OpCodes.Mul); Add(OpCodes.Ldc_I4, 50); Add(OpCodes.Div); Add(OpCodes.Ble, first);
            il.InsertBefore(first, own); Add(OpCodes.Starg, srRes.Parameters[0]);
            Add(OpCodes.Ldloc, h); Add(OpCodes.Starg, srRes.Parameters[1]);
            cmdFixed++;
            Console.WriteLine("  Slime Rancher: starts at the screen's own resolution");
        }
        // Sentry's Unity SDK in the game reports errors to its developers. Ours come from this unofficial port, so they
        // would only mislead: the reporter never starts.
        var sentry = mod.GetType("SentrySdk");
        if (sentry != null)
            foreach (var m in sentry.Methods.Where(m => m.Name is "Start" or "OnEnable" && m.HasBody && m.Parameters.Count == 0 && m.ReturnType.FullName == "System.Void"))
            {
                m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
                m.Body.Instructions.Add(Instruction.Create(OpCodes.Ret));
                cmdFixed++;
            }
        // PATCH_GC_SKIP=1: the game's GCManager forces blocking full collections (Collect/ForceCollect) at zone loads
        // and other moments, even when the runtime's incremental collector is on (it only skips creating its own
        // Update manager). Leave those collections to Mono's incremental collector (Silksong with UA_MONO64_GC_SLICE).
        if (Environment.GetEnvironmentVariable("PATCH_GC_SKIP") == "1")
        {
            var gcManager = mod.GetType("GCManager");
            if (gcManager != null)
            {
                int gcSkipped = 0;
                foreach (var m in gcManager.Methods.Where(m => m.Name is "Collect" or "ForceCollect" && m.HasBody && m.ReturnType.FullName == "System.Void"))
                {
                    m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
                    m.Body.Instructions.Add(Instruction.Create(OpCodes.Ret));
                    gcSkipped++;
                }
                if (gcSkipped > 0) { cmdFixed++; Console.WriteLine($"  GCManager: {gcSkipped} blocking GC calls left to the incremental collector"); }
            }
        }
        // A Windows build of InControl names its platform "Windows ...", which rules out every Android controller layout,
        // and starts its XInput or native driver. Report Android, and leave the drivers off so it reads Unity's joysticks.
        var icPlatform = mod.GetType("InControl.Utility")?.Methods.FirstOrDefault(m => m.Name == "GetWindowsVersion" && m.HasBody);
        if (icPlatform != null)
        {
            void Return(MethodDefinition? m, params Instruction[] value)
            {
                if (m == null) return;
                m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
                foreach (var x in value) m.Body.Instructions.Add(x);
                m.Body.Instructions.Add(Instruction.Create(OpCodes.Ret));
                cmdFixed++;
            }
            MethodDefinition? Enable(string t) => mod.GetType(t)?.Methods.FirstOrDefault(m => m.Name == "Enable" && m.IsStatic && m.HasBody);
            Return(icPlatform, Instruction.Create(OpCodes.Ldstr, "Android"));
            if (Enable("InControl.NativeInputDeviceManager") is { } native && native.ReturnType.FullName == "System.Boolean") Return(native, Instruction.Create(OpCodes.Ldc_I4_0));
            if (Enable("InControl.XInputDeviceManager") is { } xinput && xinput.ReturnType.FullName == "System.Void") Return(xinput);
            Console.WriteLine("  InControl: Android controller layouts");
        }
        // Diagnostic: log every Unity key/joystick-button press ("PORTHUB key JoystickButton10").
        var gmUpdate = gm?.Methods.FirstOrDefault(m => m.Name == "Update" && m.Parameters.Count == 0);
        if (gmUpdate != null && Environment.GetEnvironmentVariable("PATCH_KEYLOG") == "1")
        {
            var getKeyDown = mod.GetTypes().SelectMany(t => t.Methods).Where(m => m.HasBody).SelectMany(m => m.Body.Instructions)
                .Select(i => i.Operand as MethodReference).First(r => r != null && r.DeclaringType.FullName == "UnityEngine.Input" && r.Name == "GetKeyDown" && r.Parameters[0].ParameterType.Name == "KeyCode");
            var keyCodeT = getKeyDown.Parameters[0].ParameterType;
            var dbg = mod.GetTypeReferences().First(r => r.FullName == "UnityEngine.Debug").Resolve();
            var log = mod.ImportReference(dbg.Methods.First(x => x.Name == "Log" && x.Parameters.Count == 1));
            var strDef = new TypeReference("System", "String", mod, mod.TypeSystem.CoreLibrary).Resolve();
            var concat = mod.ImportReference(strDef.Methods.First(x => x.Name == "Concat" && x.Parameters.Count == 2 && x.Parameters[0].ParameterType.FullName == "System.Object"));
            var kl = new MethodDefinition("PortHubKeyLog", MethodAttributes.Private | MethodAttributes.Static, mod.TypeSystem.Void);
            gm!.Methods.Add(kl);
            var v = new VariableDefinition(mod.TypeSystem.Int32); kl.Body.Variables.Add(v); kl.Body.InitLocals = true;
            var k = kl.Body.GetILProcessor();
            var cond = k.Create(OpCodes.Ldloc, v); var body = k.Create(OpCodes.Ldloc, v); var next = k.Create(OpCodes.Ldloc, v);
            k.Emit(OpCodes.Ldc_I4_0); k.Emit(OpCodes.Stloc, v); k.Emit(OpCodes.Br, cond);
            k.Append(body); k.Emit(OpCodes.Call, getKeyDown); k.Emit(OpCodes.Brfalse, next);
            k.Emit(OpCodes.Ldstr, "PORTHUB key "); k.Emit(OpCodes.Ldloc, v); k.Emit(OpCodes.Box, keyCodeT); k.Emit(OpCodes.Call, concat); k.Emit(OpCodes.Call, log);
            k.Append(next); k.Emit(OpCodes.Ldc_I4_1); k.Emit(OpCodes.Add); k.Emit(OpCodes.Stloc, v);
            k.Append(cond); k.Emit(OpCodes.Ldc_I4, 510); k.Emit(OpCodes.Blt, body); k.Emit(OpCodes.Ret);
            var gil = gmUpdate.Body.GetILProcessor();
            gil.InsertBefore(gmUpdate.Body.Instructions[0], gil.Create(OpCodes.Call, kl));
            cmdFixed++;
        }
        if (Environment.GetEnvironmentVariable("PATCH_TRACE") == "1" && n == "Assembly-CSharp.dll") Trace(mod);
        if (stubbed == 0 && cmdFixed == 0) continue;
        a.Write(Path.Combine(dst, n));
        Console.WriteLine($"{n}: stubbed {stubbed} native calls, applied {cmdFixed} fixes");
        if (persistentFixed > 0) { Console.WriteLine($"  saves: {persistentFixed} uses of persistentDataPath point to {Environment.GetEnvironmentVariable("PATCH_PERSISTENT")}"); persistentFixed = 0; }
        if (akRouted + akStubbed > 0) { Console.WriteLine($"  sound: {akRouted} calls go to PortHub's player, {akStubbed} stubbed"); akRouted = akStubbed = 0; }
        if (missingWwise.Count > 0) { Console.WriteLine($"  Wwise entry points missing from the Android library ({missingWwise.Count}):"); foreach (var e in missingWwise) Console.WriteLine("    " + e); missingWwise.Clear(); }
    }
}

// Debug aid: logs "TRACE Type::Method #n" on the 1st, 2nd, 4th, 8th... call of Awake/Start/OnEnable/Update and coroutine steps.
static void Trace(ModuleDefinition mod)
{
    var dbg = mod.GetTypeReferences().First(r => r.FullName == "UnityEngine.Debug").Resolve();
    var log = mod.ImportReference(dbg.Methods.First(m => m.Name == "Log" && m.Parameters.Count == 1));
    var concat = mod.ImportReference(new MethodReference("Concat", mod.TypeSystem.String, mod.TypeSystem.String) { HasThis = false, Parameters = { new ParameterDefinition(mod.TypeSystem.Object), new ParameterDefinition(mod.TypeSystem.Object) } });
    var names = new HashSet<string> { "Awake", "Start", "OnEnable", "Update", "MoveNext" };
    int count = 0;
    foreach (var t in mod.GetTypes().ToList())
    {
        if (t.HasGenericParameters || t.IsInterface || (t.DeclaringType?.HasGenericParameters ?? false)) continue;
        var all = Environment.GetEnvironmentVariable("PATCH_TRACE_ALL") == "1";
        foreach (var m in t.Methods.Where(m => m.HasBody && !m.IsConstructor && !m.HasGenericParameters && (all || (names.Contains(m.Name) && !m.IsStatic && m.Parameters.Count == 0))).ToList())
        {
            var f = new FieldDefinition("__trace_" + (count++), FieldAttributes.Static | FieldAttributes.Private, mod.TypeSystem.Int32);
            t.Fields.Add(f);
            var il = m.Body.GetILProcessor();
            var first = m.Body.Instructions[0];
            var label = (t.DeclaringType != null ? t.DeclaringType.Name + "/" : "") + t.Name + "::" + m.Name + " #";
            var v = new VariableDefinition(mod.TypeSystem.Int32);
            m.Body.Variables.Add(v);
            m.Body.InitLocals = true;
            var seq = new List<Instruction> {
                il.Create(OpCodes.Ldsfld, f), il.Create(OpCodes.Ldc_I4_1), il.Create(OpCodes.Add), il.Create(OpCodes.Dup), il.Create(OpCodes.Stsfld, f), il.Create(OpCodes.Stloc, v),
                il.Create(OpCodes.Ldloc, v), il.Create(OpCodes.Ldloc, v), il.Create(OpCodes.Ldc_I4_1), il.Create(OpCodes.Sub), il.Create(OpCodes.And),
                il.Create(OpCodes.Brtrue, first),
                il.Create(OpCodes.Ldstr, "TRACE " + label), il.Create(OpCodes.Ldloc, v), il.Create(OpCodes.Box, mod.TypeSystem.Int32),
                il.Create(OpCodes.Call, concat), il.Create(OpCodes.Call, log),
            };
            foreach (var i in seq) il.InsertBefore(first, i);
        }
    }
    Console.WriteLine($"traced {count} methods");
}

// Redirects calls that behave differently on Android to small helpers added to the assembly:
// - Assembly.GetTypes(): throws ReflectionTypeLoadException there if any type can't load; the helper returns the
//   types that did load (and logs the first loader error), so FullInspector can still deserialize enemy behaviours.
// - Screen.resolutions: empty on Android; the helper returns the current resolution instead.
static int ClearedTemporaries(ModuleDefinition mod)
{
    var pix = mod.GetType("Pixelator"); if (pix == null) return 0;
    var calls = pix.Methods.Where(m => m.HasBody).SelectMany(m => m.Body.Instructions)
        .Where(i => i.OpCode == OpCodes.Call && i.Operand is MethodReference r && r.Name == "GetTemporary" && r.DeclaringType.FullName == "UnityEngine.RenderTexture").ToList();
    if (calls.Count == 0) return 0;
    var rtDef = ((MethodReference)calls[0].Operand).DeclaringType.Resolve();
    var core = rtDef.Module;
    var gl = core.GetType("UnityEngine.GL"); var color = core.GetType("UnityEngine.Color");
    var getActive = mod.ImportReference(rtDef.Methods.First(m => m.Name == "get_active"));
    var setActive = mod.ImportReference(rtDef.Methods.First(m => m.Name == "set_active"));
    var clear = mod.ImportReference(gl.Methods.First(m => m.Name == "Clear" && m.Parameters.Count == 3));
    var clearColor = mod.ImportReference(color.Methods.First(m => m.Name == "get_clear"));
    var host = new TypeDefinition("", "PortHubRender", TypeAttributes.Public | TypeAttributes.Abstract | TypeAttributes.Sealed | TypeAttributes.BeforeFieldInit, mod.TypeSystem.Object);
    mod.Types.Add(host);
    var made = new Dictionary<string, MethodDefinition>();
    foreach (var i in calls)
    {
        var gt = (MethodReference)i.Operand; var key = gt.FullName;
        if (!made.TryGetValue(key, out var m))
        {
            // static RenderTexture GetTemporary(...) { var rt = RenderTexture.GetTemporary(...); var prev = RenderTexture.active;
            //   RenderTexture.active = rt; GL.Clear(true, true, Color.clear); RenderTexture.active = prev; return rt; }
            m = new MethodDefinition("GetTemporary", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, gt.ReturnType);
            foreach (var p in gt.Parameters) m.Parameters.Add(new ParameterDefinition(p.ParameterType));
            host.Methods.Add(m);
            var rt = new VariableDefinition(gt.ReturnType); var prev = new VariableDefinition(gt.ReturnType);
            m.Body.Variables.Add(rt); m.Body.Variables.Add(prev);
            var il = m.Body.GetILProcessor();
            for (int a = 0; a < gt.Parameters.Count; a++) il.Emit(OpCodes.Ldarg, m.Parameters[a]);
            il.Emit(OpCodes.Call, gt); il.Emit(OpCodes.Stloc, rt);
            il.Emit(OpCodes.Call, getActive); il.Emit(OpCodes.Stloc, prev);
            il.Emit(OpCodes.Ldloc, rt); il.Emit(OpCodes.Call, setActive);
            il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Call, clearColor); il.Emit(OpCodes.Call, clear);
            il.Emit(OpCodes.Ldloc, prev); il.Emit(OpCodes.Call, setActive);
            il.Emit(OpCodes.Ldloc, rt); il.Emit(OpCodes.Ret);
            made[key] = m;
        }
        i.Operand = m;
    }
    return calls.Count;
}

/// <summary>
/// PlayMaker loads its actions on Unity's loading thread and on the main thread, through dictionaries both change. The
/// class libraries of newer Mono notice and throw, and what was loading stays half filled in (Enter the Gungeon's
/// characters). One set of actions loads at a time now.
/// </summary>
static int LockPlayMaker(ModuleDefinition mod)
{
    var data = mod.GetType("HutongGames.PlayMaker.ActionData");
    var load = data?.Methods.FirstOrDefault(m => m.Name == "LoadActions" && !m.IsStatic && m.Parameters.Count == 1 && m.HasBody);
    var gate = data?.Fields.FirstOrDefault(f => f.Name == "ActionFieldsLookup" && f.IsStatic);
    if (load == null || gate == null) return 0;
    var monitor = new TypeReference("System.Threading", "Monitor", mod, mod.TypeSystem.CoreLibrary);
    MethodReference On(string name) { var r = new MethodReference(name, mod.TypeSystem.Void, monitor); r.Parameters.Add(new ParameterDefinition(mod.TypeSystem.Object)); return r; }
    // LoadActions(state) { Monitor.Enter(gate); try { return LoadActionsUnlocked(state); } finally { Monitor.Exit(gate); } }
    var outer = new MethodDefinition(load.Name, load.Attributes, load.ReturnType);
    outer.Parameters.Add(new ParameterDefinition(load.Parameters[0].Name, ParameterAttributes.None, load.Parameters[0].ParameterType));
    load.Name = "LoadActionsUnlocked";
    data!.Methods.Add(outer);
    var body = outer.Body; body.InitLocals = true;
    var result = new VariableDefinition(load.ReturnType); body.Variables.Add(result);
    var il = body.GetILProcessor();
    var first = il.Create(OpCodes.Ldarg_0); var leave = il.Create(OpCodes.Ldsfld, gate); var last = il.Create(OpCodes.Ldloc, result);
    il.Emit(OpCodes.Ldsfld, gate); il.Emit(OpCodes.Call, On("Enter"));
    il.Append(first); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Call, load); il.Emit(OpCodes.Stloc, result); il.Emit(OpCodes.Leave, last);
    il.Append(leave); il.Emit(OpCodes.Call, On("Exit")); il.Emit(OpCodes.Endfinally);
    il.Append(last); il.Emit(OpCodes.Ret);
    body.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Finally) { TryStart = first, TryEnd = leave, HandlerStart = leave, HandlerEnd = last });
    int n = 1;
    foreach (var t in mod.GetTypes()) if (t != data) foreach (var m in t.Methods.Where(x => x.HasBody))
        foreach (var i in m.Body.Instructions) if (i.Operand == load) { i.Operand = outer; n++; }
    // Its type lookup is used on both threads too; it's static, so the runtime locks the class.
    if (mod.GetType("HutongGames.PlayMaker.ReflectionUtils")?.Methods.FirstOrDefault(m => m.Name == "GetGlobalType" && m.IsStatic) is { } find)
    { find.IsSynchronized = true; n++; }
    Console.WriteLine($"  PlayMaker: loads one set of actions at a time ({n} changes)");
    return n;
}

// Facepunch.Steamworks (the old Client API, e.g. Risk of Rain 2): with steam_api stubbed, Client.Instance is null and the
// game calls through it in many places (Client.Instance.App.IsDlcInstalled(...)). Every instance call on a Facepunch
// type goes through a helper that returns the default value (null, 0, false) when the object is null.
static int NullSafeFacepunch(ModuleDefinition mod)
{
    if (mod.Assembly.Name.Name.StartsWith("Facepunch")) return 0;
    var calls = mod.GetTypes().SelectMany(t => t.Methods).Where(m => m.HasBody).SelectMany(m => m.Body.Instructions)
        .Where(i => (i.OpCode == OpCodes.Callvirt || i.OpCode == OpCodes.Call) && i.Operand is MethodReference r && r.HasThis
            && r.DeclaringType.Namespace.StartsWith("Facepunch.Steamworks") && r.DeclaringType is not GenericInstanceType
            && r is not GenericInstanceMethod && r.Name != ".ctor" && r.DeclaringType.Resolve() is { IsValueType: false })
        .ToList();
    if (calls.Count == 0) return 0;
    var host = new TypeDefinition("", "PortHubFacepunch", TypeAttributes.Public | TypeAttributes.Abstract | TypeAttributes.Sealed | TypeAttributes.BeforeFieldInit, mod.TypeSystem.Object);
    mod.Types.Add(host);
    var made = new Dictionary<string, MethodDefinition>();
    foreach (var i in calls)
    {
        var r = (MethodReference)i.Operand;
        var key = (i.OpCode == OpCodes.Call ? "call " : "") + r.FullName;
        if (!made.TryGetValue(key, out var m))
        {
            // static R Name(T self, ...) { if (self == null) return default; return self.Name(...); }
            m = new MethodDefinition(r.Name + "_" + made.Count, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, r.ReturnType);
            m.Parameters.Add(new ParameterDefinition(r.DeclaringType));
            foreach (var p in r.Parameters) m.Parameters.Add(new ParameterDefinition(p.ParameterType));
            host.Methods.Add(m);
            var il = m.Body.GetILProcessor();
            var go = il.Create(OpCodes.Ldarg_0);
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Brtrue, go);
            if (r.ReturnType.FullName != "System.Void")
            {
                var v = new VariableDefinition(r.ReturnType); m.Body.Variables.Add(v); m.Body.InitLocals = true;
                il.Emit(OpCodes.Ldloc, v);
            }
            il.Emit(OpCodes.Ret);
            il.Append(go);
            for (int a = 0; a < r.Parameters.Count; a++) il.Emit(OpCodes.Ldarg, m.Parameters[a + 1]);
            il.Emit(i.OpCode, r); il.Emit(OpCodes.Ret);
            made[key] = m;
        }
        i.OpCode = OpCodes.Call; i.Operand = m;
    }
    return calls.Count;
}

static int Shims(ModuleDefinition mod)
{
    MethodReference? FindCall(string type, string name) => mod.GetTypes().SelectMany(t => t.Methods).Where(m => m.HasBody)
        .SelectMany(m => m.Body.Instructions).Select(i => i.Operand as MethodReference)
        .FirstOrDefault(r => r != null && r.DeclaringType.FullName == type && r.Name == name);
    var getTypes = FindCall("System.Reflection.Assembly", "GetTypes");
    var getRes = FindCall("UnityEngine.Screen", "get_resolutions");
    var getSetRes = FindCall("UnityEngine.Screen", "SetResolution");
    var getCurRes = FindCall("UnityEngine.Screen", "get_currentResolution");
    bool padKeys = Environment.GetEnvironmentVariable("PATCH_PADKEYS") == "1" && (FindCall("UnityEngine.Input", "GetKey") ?? FindCall("UnityEngine.Input", "GetKeyDown")) != null;
    bool virtPad = Environment.GetEnvironmentVariable("PATCH_VIRTPAD") == "1";
    var resHeights = (Environment.GetEnvironmentVariable("PATCH_RESOLUTIONS") ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries).Select(int.Parse).ToList();
    var getVsync = FindCall("UnityEngine.QualitySettings", "set_vSyncCount");
    var getFps = FindCall("UnityEngine.Application", "set_targetFrameRate");
    if (getTypes == null && getRes == null && getSetRes == null && getCurRes == null && getVsync == null && getFps == null && !padKeys && !virtPad) return 0;
    var host = new TypeDefinition("", "PortHubShims", TypeAttributes.Public | TypeAttributes.Abstract | TypeAttributes.Sealed | TypeAttributes.BeforeFieldInit, mod.TypeSystem.Object);
    mod.Types.Add(host);
    TypeDefinition Corlib(string ns, string n) => new TypeReference(ns, n, mod, mod.TypeSystem.CoreLibrary).Resolve();
    var dbg = mod.GetTypeReferences().FirstOrDefault(r => r.FullName == "UnityEngine.Debug")?.Resolve();
    var redirect = new Dictionary<string, MethodDefinition>();
    MethodDefinition? vsyncShim = null, fpsShim = null;
    // The player's settings from PortHub: GameActivity puts them in the environment before the engine starts. 0: not set.
    MethodDefinition? setting = null;
    MethodDefinition Setting()
    {
        if (setting != null) return setting;
        var m = new MethodDefinition("Setting", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Int32);
        m.Parameters.Add(new ParameterDefinition(mod.TypeSystem.String));
        host.Methods.Add(m);
        m.Body.InitLocals = true; var v = new VariableDefinition(mod.TypeSystem.Int32); m.Body.Variables.Add(v);
        var getenv = mod.ImportReference(Corlib("System", "Environment").Methods.First(x => x.Name == "GetEnvironmentVariable" && x.Parameters.Count == 1));
        var parse = mod.ImportReference(Corlib("System", "Int32").Methods.First(x => x.Name == "TryParse" && x.Parameters.Count == 2 && x.Parameters[0].ParameterType.FullName == "System.String"));
        var il = m.Body.GetILProcessor();
        il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, getenv); il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Call, parse); il.Emit(OpCodes.Pop);
        il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ret);   // TryParse leaves 0 when it fails
        return setting = m;
    }
    if (getTypes != null)
    {
        var typeArr = new ArrayType(mod.ImportReference(Corlib("System", "Type")));
        var rtle = Corlib("System.Reflection", "ReflectionTypeLoadException");
        var m = new MethodDefinition("SafeGetTypes", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, typeArr);
        m.Parameters.Add(new ParameterDefinition(getTypes.DeclaringType));
        host.Methods.Add(m);
        var b = m.Body; b.InitLocals = true;
        var vArr = new VariableDefinition(typeArr); var vE = new VariableDefinition(mod.ImportReference(rtle));
        var vI = new VariableDefinition(mod.TypeSystem.Int32); var vN = new VariableDefinition(mod.TypeSystem.Int32); var vRes = new VariableDefinition(typeArr);
        foreach (var v in new[] { vArr, vE, vI, vN, vRes }) b.Variables.Add(v);
        var il = b.GetILProcessor();
        var end = il.Create(OpCodes.Ldloc, vArr);
        var tryStart = il.Create(OpCodes.Ldarg_0);
        il.Append(tryStart); il.Emit(OpCodes.Callvirt, getTypes); il.Emit(OpCodes.Stloc, vArr); il.Emit(OpCodes.Leave, end);
        var catchStart = il.Create(OpCodes.Stloc, vE); il.Append(catchStart);
        var getLoader = mod.ImportReference(rtle.Methods.First(x => x.Name == "get_LoaderExceptions"));
        var getTypesProp = mod.ImportReference(rtle.Methods.First(x => x.Name == "get_Types"));
        if (dbg != null)
        {
            var log = mod.ImportReference(dbg.Methods.First(x => x.Name == "Log" && x.Parameters.Count == 1));
            var concat = mod.ImportReference(Corlib("System", "String").Methods.First(x => x.Name == "Concat" && x.Parameters.Count == 2 && x.Parameters[0].ParameterType.FullName == "System.Object"));
            var skip = il.Create(OpCodes.Nop);
            il.Emit(OpCodes.Ldloc, vE); il.Emit(OpCodes.Callvirt, getLoader); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Brfalse, skip);
            il.Emit(OpCodes.Ldstr, "PORTHUB type load skipped: "); il.Emit(OpCodes.Ldloc, vE); il.Emit(OpCodes.Callvirt, getLoader);
            il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelem_Ref); il.Emit(OpCodes.Call, concat); il.Emit(OpCodes.Call, log);
            il.Append(skip);
        }
        // arr = e.Types; count non-null; copy into res
        il.Emit(OpCodes.Ldloc, vE); il.Emit(OpCodes.Callvirt, getTypesProp); il.Emit(OpCodes.Stloc, vArr);
        il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vN); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vI);
        var c1 = il.Create(OpCodes.Ldloc, vI); var c1body = il.Create(OpCodes.Ldloc, vArr); var c1next = il.Create(OpCodes.Ldloc, vI);
        il.Emit(OpCodes.Br, c1);
        il.Append(c1body); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelem_Ref); il.Emit(OpCodes.Brfalse, c1next);
        il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vN);
        il.Append(c1next); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vI);
        il.Append(c1); il.Emit(OpCodes.Ldloc, vArr); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, c1body);
        il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Newarr, typeArr.ElementType); il.Emit(OpCodes.Stloc, vRes);
        il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vN); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vI);
        var c2 = il.Create(OpCodes.Ldloc, vI); var c2body = il.Create(OpCodes.Ldloc, vArr); var c2next = il.Create(OpCodes.Ldloc, vI);
        il.Emit(OpCodes.Br, c2);
        il.Append(c2body); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelem_Ref); il.Emit(OpCodes.Brfalse, c2next);
        il.Emit(OpCodes.Ldloc, vRes); il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldloc, vArr); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelem_Ref); il.Emit(OpCodes.Stelem_Ref);
        il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vN);
        il.Append(c2next); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vI);
        il.Append(c2); il.Emit(OpCodes.Ldloc, vArr); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, c2body);
        il.Emit(OpCodes.Ldloc, vRes); il.Emit(OpCodes.Stloc, vArr);
        var catchEnd = il.Create(OpCodes.Leave, end); il.Append(catchEnd);
        il.Append(end); il.Emit(OpCodes.Ret);
        b.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch)
        { TryStart = tryStart, TryEnd = catchStart, HandlerStart = catchStart, HandlerEnd = end, CatchType = mod.ImportReference(rtle) });
        redirect["System.Reflection.Assembly::GetTypes"] = m;
        // The same code then asks about each type. Newer Mono throws for one that can't be loaded, like the coroutine
        // of a class with a MovieTexture field (Enter the Gungeon); older Mono answers.
        if (FindCall("System.Type", "IsAssignableFrom") is { } assignable)
        {
            // static bool SafeIsAssignableFrom(Type a, Type b) { try { return a.IsAssignableFrom(b); } catch (TypeLoadException) { return false; } }
            var s = new MethodDefinition("SafeIsAssignableFrom", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Boolean);
            s.Parameters.Add(new ParameterDefinition(assignable.DeclaringType)); s.Parameters.Add(new ParameterDefinition(assignable.DeclaringType));
            host.Methods.Add(s);
            s.Body.InitLocals = true; var ok = new VariableDefinition(mod.TypeSystem.Boolean); s.Body.Variables.Add(ok);
            var sl = s.Body.GetILProcessor();
            var last = sl.Create(OpCodes.Ldloc, ok); var first = sl.Create(OpCodes.Ldarg_0); var caught = sl.Create(OpCodes.Pop);
            sl.Append(first); sl.Emit(OpCodes.Ldarg_1); sl.Emit(OpCodes.Callvirt, assignable); sl.Emit(OpCodes.Stloc, ok); sl.Emit(OpCodes.Leave, last);
            sl.Append(caught); sl.Emit(OpCodes.Leave, last);
            sl.Append(last); sl.Emit(OpCodes.Ret);
            s.Body.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch)
            { TryStart = first, TryEnd = caught, HandlerStart = caught, HandlerEnd = last, CatchType = mod.ImportReference(Corlib("System", "TypeLoadException")) });
            redirect["System.Type::IsAssignableFrom"] = s;
        }
    }
    if (getRes != null)
    {
        var screen = getRes.DeclaringType.Resolve();
        var cur = mod.ImportReference(screen.Methods.First(x => x.Name == "get_currentResolution"));
        var resT = getRes.ReturnType; // Resolution[]
        var elT = ((ArrayType)resT).ElementType;
        var resDef = elT.Resolve();
        var getW = mod.ImportReference(resDef.Methods.First(x => x.Name == "get_width")); var setW = mod.ImportReference(resDef.Methods.First(x => x.Name == "set_width"));
        var getH = mod.ImportReference(resDef.Methods.First(x => x.Name == "get_height")); var setH = mod.ImportReference(resDef.Methods.First(x => x.Name == "set_height"));
        var curDef = cur.Resolve();
        var m = new MethodDefinition("Resolutions", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, resT);
        host.Methods.Add(m);
        var b = m.Body; b.InitLocals = true;
        var il = b.GetILProcessor();
        if (resHeights.Count == 0)
        {
            var v = new VariableDefinition(resT); b.Variables.Add(v);
            var ok = il.Create(OpCodes.Nop);
            il.Emit(OpCodes.Call, getRes); il.Emit(OpCodes.Stloc, v);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Brtrue, ok);
            il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Newarr, elT); il.Emit(OpCodes.Stloc, v);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, cur); il.Emit(OpCodes.Stelem_Any, elT);
            il.Append(ok);
            // Android reports display modes in the panel's natural orientation: handhelds with portrait panels (Retroid
            // Pocket 5: 1080x1920) list only portrait sizes, and a game that applies one gets a portrait surface squeezed
            // into the landscape screen. Turn every entry landscape.
            var vI = new VariableDefinition(mod.TypeSystem.Int32); var vT = new VariableDefinition(mod.TypeSystem.Int32);
            b.Variables.Add(vI); b.Variables.Add(vT);
            var cond = il.Create(OpCodes.Ldloc, vI); var body = il.Create(OpCodes.Ldloc, v); var next = il.Create(OpCodes.Ldloc, vI);
            il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vI); il.Emit(OpCodes.Br, cond);
            il.Append(body); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH);
            il.Emit(OpCodes.Bge, next);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Stloc, vT);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Call, setW);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vI); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldloc, vT); il.Emit(OpCodes.Call, setH);
            il.Append(next); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vI);
            il.Append(cond); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, body);
            // Android usually offers only the native size, often once per refresh rate (a 120 Hz panel lists 60 Hz and
            // 120 Hz for the same 2340x1080). If every entry has the same landscape size and is 1080p or taller, add
            // 720p and 900p copies of that shape for each refresh rate (lowest resolution first), keeping the native
            // entries last, so a game's resolution option can trade sharpness for speed and still pick its refresh
            // rate. Displays offering several genuine resolutions are left as they are.
            var vNew = new VariableDefinition(resT); b.Variables.Add(vNew);
            var vBaseW = new VariableDefinition(mod.TypeSystem.Int32); var vBaseH = new VariableDefinition(mod.TypeSystem.Int32);
            var vN = new VariableDefinition(mod.TypeSystem.Int32); var vIdx = new VariableDefinition(mod.TypeSystem.Int32);
            b.Variables.Add(vBaseW); b.Variables.Add(vBaseH); b.Variables.Add(vN); b.Variables.Add(vIdx);
            var done = il.Create(OpCodes.Ldloc, v);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Stloc, vBaseW);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Stloc, vBaseH);
            il.Emit(OpCodes.Ldloc, vBaseH); il.Emit(OpCodes.Ldc_I4, 901); il.Emit(OpCodes.Blt, done);
            var checkCond = il.Create(OpCodes.Ldloc, vIdx);
            var checkBody = il.Create(OpCodes.Nop);
            var checkNext = il.Create(OpCodes.Ldloc, vIdx);
            var build = il.Create(OpCodes.Nop);
            il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Stloc, vIdx); il.Emit(OpCodes.Br, checkCond);
            il.Append(checkBody);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vIdx); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW);
            il.Emit(OpCodes.Ldloc, vBaseW); il.Emit(OpCodes.Bne_Un, done);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vIdx); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH);
            il.Emit(OpCodes.Ldloc, vBaseH); il.Emit(OpCodes.Bne_Un, done);
            il.Append(checkNext); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vIdx);
            il.Append(checkCond); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, checkBody);
            il.Append(build);
            il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Ldc_I4_3); il.Emit(OpCodes.Mul);
            il.Emit(OpCodes.Newarr, elT); il.Emit(OpCodes.Stloc, vNew);
            il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vN);
            foreach (var hh in new[] { 720, 900 })
            {
                var hCond = il.Create(OpCodes.Ldloc, vIdx);
                var hBody = il.Create(OpCodes.Nop);
                var hNext = il.Create(OpCodes.Ldloc, vIdx);
                il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vIdx); il.Emit(OpCodes.Br, hCond);
                il.Append(hBody);
                il.Emit(OpCodes.Ldloc, vNew); il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vIdx); il.Emit(OpCodes.Ldelem_Any, elT); il.Emit(OpCodes.Stelem_Any, elT);
                il.Emit(OpCodes.Ldloc, vNew); il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldelema, elT);
                il.Emit(OpCodes.Ldloc, vBaseW); il.Emit(OpCodes.Ldc_I4, hh); il.Emit(OpCodes.Mul);
                il.Emit(OpCodes.Ldloc, vBaseH); il.Emit(OpCodes.Div); il.Emit(OpCodes.Ldc_I4, ~1); il.Emit(OpCodes.And); il.Emit(OpCodes.Call, setW);
                il.Emit(OpCodes.Ldloc, vNew); il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldc_I4, hh); il.Emit(OpCodes.Call, setH);
                il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vN);
                il.Append(hNext); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vIdx);
                il.Append(hCond); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, hBody);
            }
            {
                var nCond = il.Create(OpCodes.Ldloc, vIdx);
                var nBody = il.Create(OpCodes.Nop);
                var nNext = il.Create(OpCodes.Ldloc, vIdx);
                il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vIdx); il.Emit(OpCodes.Br, nCond);
                il.Append(nBody);
                il.Emit(OpCodes.Ldloc, vNew); il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldloc, vIdx); il.Emit(OpCodes.Ldelem_Any, elT); il.Emit(OpCodes.Stelem_Any, elT);
                il.Emit(OpCodes.Ldloc, vN); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vN);
                il.Append(nNext); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vIdx);
                il.Append(nCond); il.Emit(OpCodes.Ldloc, v); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Blt, nBody);
            }
            il.Emit(OpCodes.Ldloc, vNew); il.Emit(OpCodes.Stloc, v);
            il.Append(done); il.Emit(OpCodes.Ret);
        }
        else
        {
            // PATCH_RESOLUTIONS: fixed heights (in order), widths matching the device's aspect ratio.
            var displayT = screen.Module.GetType("UnityEngine.Display");
            var getMain = displayT?.Methods.FirstOrDefault(x => x.Name == "get_main");
            var getSysW = displayT?.Methods.FirstOrDefault(x => x.Name == "get_systemWidth");
            var getSysH = displayT?.Methods.FirstOrDefault(x => x.Name == "get_systemHeight");
            var vi = new VariableDefinition(resT); var vl = new VariableDefinition(mod.TypeSystem.Int32); var vs = new VariableDefinition(mod.TypeSystem.Int32);
            var vt = new VariableDefinition(mod.TypeSystem.Int32); var vr = new VariableDefinition(elT); var vwid = new VariableDefinition(mod.TypeSystem.Int32);
            var vnew = new VariableDefinition(resT);
            foreach (var v0 in new[] { vi, vl, vs, vt, vr, vwid, vnew }) b.Variables.Add(v0);
            il.Emit(OpCodes.Call, getRes); il.Emit(OpCodes.Stloc, vi);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldlen); var haveRes = il.Create(OpCodes.Nop); il.Emit(OpCodes.Brtrue, haveRes);
            il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Newarr, elT); il.Emit(OpCodes.Stloc, vi);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, cur); il.Emit(OpCodes.Stelem_Any, elT);
            il.Append(haveRes);
            // Normalize template (vi[0]) to landscape.
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Stloc, vt);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Stloc, vwid);
            var noSwapT = il.Create(OpCodes.Nop);
            il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Bge, noSwapT);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Call, setW);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Call, setH);
            il.Append(noSwapT);
            // Default aspect from template: long side vl, short side vs.
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Stloc, vl);
            il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Stloc, vs);
            if (getMain != null && getSysW != null && getSysH != null)
            {
                var afterDisplay = il.Create(OpCodes.Nop);
                il.Emit(OpCodes.Call, mod.ImportReference(getMain)); il.Emit(OpCodes.Callvirt, mod.ImportReference(getSysW)); il.Emit(OpCodes.Stloc, vt);
                il.Emit(OpCodes.Call, mod.ImportReference(getMain)); il.Emit(OpCodes.Callvirt, mod.ImportReference(getSysH)); il.Emit(OpCodes.Stloc, vwid);
                il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ble, afterDisplay);
                il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ble, afterDisplay);
                var wIsLong = il.Create(OpCodes.Nop);
                il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Bgt, wIsLong);
                // vt <= vwid: portrait natural orientation (width short)
                il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Stloc, vl);
                il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Stloc, vs);
                il.Emit(OpCodes.Br, afterDisplay);
                il.Append(wIsLong);
                il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Stloc, vl);
                il.Emit(OpCodes.Ldloc, vwid); il.Emit(OpCodes.Stloc, vs);
                il.Append(afterDisplay);
            }
            il.Emit(OpCodes.Ldc_I4, resHeights.Count); il.Emit(OpCodes.Newarr, elT); il.Emit(OpCodes.Stloc, vnew);
            for (int k = 0; k < resHeights.Count; k++)
            {
                int hh = resHeights[k];
                il.Emit(OpCodes.Ldloc, vi); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldelem_Any, elT); il.Emit(OpCodes.Stloc, vr);
                il.Emit(OpCodes.Ldloc, vl); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Ldc_I4, hh); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Mul);
                il.Emit(OpCodes.Ldloc, vs); il.Emit(OpCodes.Conv_I8); il.Emit(OpCodes.Div); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Ldc_I4, -2); il.Emit(OpCodes.And);
                il.Emit(OpCodes.Stloc, vt);
                il.Emit(OpCodes.Ldloc, vnew); il.Emit(OpCodes.Ldc_I4, k); il.Emit(OpCodes.Ldloc, vr); il.Emit(OpCodes.Stelem_Any, elT);
                il.Emit(OpCodes.Ldloc, vnew); il.Emit(OpCodes.Ldc_I4, k); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldloc, vt); il.Emit(OpCodes.Call, setW);
                il.Emit(OpCodes.Ldloc, vnew); il.Emit(OpCodes.Ldc_I4, k); il.Emit(OpCodes.Ldelema, elT); il.Emit(OpCodes.Ldc_I4, hh); il.Emit(OpCodes.Call, setH);
            }
            il.Emit(OpCodes.Ldloc, vnew); il.Emit(OpCodes.Ret);
        }
        redirect["UnityEngine.Screen::get_resolutions"] = m;
    }
    // Screen.currentResolution is portrait on the same handhelds (games fall back to it when no resolution is saved).
    if (getCurRes != null)
    {
        var resT = getCurRes.ReturnType; var resDef = resT.Resolve();
        var getW = mod.ImportReference(resDef.Methods.First(x => x.Name == "get_width")); var setW = mod.ImportReference(resDef.Methods.First(x => x.Name == "set_width"));
        var getH = mod.ImportReference(resDef.Methods.First(x => x.Name == "get_height")); var setH = mod.ImportReference(resDef.Methods.First(x => x.Name == "set_height"));
        var m = new MethodDefinition("CurrentResolution", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, resT);
        host.Methods.Add(m);
        var b = m.Body; b.InitLocals = true; var v = new VariableDefinition(resT); var t = new VariableDefinition(mod.TypeSystem.Int32); b.Variables.Add(v); b.Variables.Add(t);
        var il = b.GetILProcessor(); var done = il.Create(OpCodes.Ldloc, v);
        il.Emit(OpCodes.Call, getCurRes); il.Emit(OpCodes.Stloc, v);
        il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Bge, done);
        il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Stloc, t);
        il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Call, setW);
        il.Emit(OpCodes.Ldloca, v); il.Emit(OpCodes.Ldloc, t); il.Emit(OpCodes.Call, setH);
        il.Append(done); il.Emit(OpCodes.Ret);
        redirect["UnityEngine.Screen::get_currentResolution"] = m;
    }
    // PATCH_FPS=60: Android players run at 30 fps unless the game sets a target; desktop games leave it unlimited.
    // Wherever the game sets its vsync option the target is set too (it only counts while vsync is off).
    // A frame rate limit from PortHub (PORTHUB_FPS) goes before that and before what the game asks for.
    //
    // On Android, Application.targetFrameRate = -1 (what games set with vsync on, e.g. Silksong) keeps the mobile
    // default of 30 fps instead of following the display as it does on desktop. Translate a target <= 0 to the
    // recipe's PATCH_FPS when the recipe sets one (a 120 Hz panel otherwise runs the game at 120 fps and heats
    // up), else to the display's current refresh rate (Unity 6's refreshRateRatio, or the older refreshRate).
    // The applied rate is also told to GameActivity, so the panel switches to a mode that matches it.
    MethodDefinition? notify = null; bool notifyTried = false;
    MethodDefinition? Notify()
    {
        if (notifyTried) return notify;
        notifyTried = true;
        try
        {
            TypeDefinition? FindAndroidType(string name)
            {
                var byRef = mod.GetTypeReferences().FirstOrDefault(r => r.FullName == "UnityEngine." + name)?.Resolve();
                if (byRef != null) return byRef;
                // Unity 6000 keeps these types in AndroidJNIModule, which this assembly may not reference
                // directly; look through every referenced assembly, including Screen's own module's.
                var scopes = mod.AssemblyReferences.ToList();
                try { var sm = (getCurRes ?? getRes)?.DeclaringType.Resolve()?.Module; if (sm != null) scopes.AddRange(sm.AssemblyReferences); } catch { }
                foreach (var asmRef in scopes)
                {
                    try { var td = new TypeReference("UnityEngine", name, mod, asmRef).Resolve(); if (td != null) return td; } catch { }
                }
                try { var byScreen = (getCurRes ?? getRes)?.DeclaringType.Resolve()?.Module.GetType("UnityEngine." + name); if (byScreen != null) return byScreen; } catch { }
                try
                {
                    var dir = Path.GetDirectoryName((getCurRes ?? getRes)?.DeclaringType.Resolve()?.Module.FileName);
                    if (!string.IsNullOrEmpty(dir))
                        foreach (var f in new[] { "UnityEngine.AndroidJNIModule.dll", "UnityEngine.CoreModule.dll" })
                        {
                            var p = Path.Combine(dir, f);
                            if (!File.Exists(p)) continue;
                            var td = AssemblyDefinition.ReadAssembly(p).MainModule.GetType("UnityEngine." + name);
                            if (td != null) return td;
                        }
                }
                catch { }
                return null;
            }
            var ajcDef = FindAndroidType("AndroidJavaClass");
            var ajoDef = FindAndroidType("AndroidJavaObject");
            if (ajcDef == null || ajoDef == null) return null;
            var ajcCtor = mod.ImportReference(ajcDef.Methods.First(x => x.IsConstructor && x.Parameters.Count == 1 && x.Parameters[0].ParameterType.FullName == "System.String"));
            var callStatic = mod.ImportReference(ajoDef.Methods.First(x => x.Name == "CallStatic" && !x.HasGenericParameters && x.Parameters.Count == 2 && x.Parameters[0].ParameterType.FullName == "System.String"));
            var dispose = mod.ImportReference(ajoDef.Methods.First(x => x.Name == "Dispose" && x.Parameters.Count == 0));
            var exc = mod.ImportReference(Corlib("System", "Exception"));
            var m = new MethodDefinition("NotifyRefreshRate", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Void);
            m.Parameters.Add(new ParameterDefinition(mod.TypeSystem.Int32));
            host.Methods.Add(m);
            var b = m.Body; b.InitLocals = true; b.MaxStackSize = 8;
            var vCls = new VariableDefinition(mod.ImportReference(ajcDef)); b.Variables.Add(vCls);
            var vEx = new VariableDefinition(exc); b.Variables.Add(vEx);
            var il = b.GetILProcessor();
            var tryStart = il.Create(OpCodes.Ldstr, "dev.porthub.unityrunner.GameActivity");
            var catchStart = il.Create(OpCodes.Stloc, vEx);
            var ret = il.Create(OpCodes.Ret);
            il.Append(tryStart);
            il.Emit(OpCodes.Newobj, ajcCtor); il.Emit(OpCodes.Stloc, vCls);
            il.Emit(OpCodes.Ldloc, vCls); il.Emit(OpCodes.Ldstr, "setPreferredFrameRate");
            il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Newarr, mod.TypeSystem.Object);
            il.Emit(OpCodes.Dup); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Conv_R4); il.Emit(OpCodes.Box, mod.TypeSystem.Single); il.Emit(OpCodes.Stelem_Ref);
            il.Emit(OpCodes.Callvirt, callStatic);
            il.Emit(OpCodes.Ldloc, vCls); il.Emit(OpCodes.Callvirt, dispose);
            il.Emit(OpCodes.Leave, ret);
            il.Append(catchStart);
            il.Append(ret);
            b.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch) { TryStart = tryStart, TryEnd = catchStart, HandlerStart = catchStart, HandlerEnd = ret, CatchType = exc });
            b.OptimizeMacros();
            return notify = m;
        }
        catch (Exception ex) { Console.WriteLine($"  shims: NotifyRefreshRate skipped: {ex.Message}"); return null; }
    }
    int? patchFps = int.TryParse(Environment.GetEnvironmentVariable("PATCH_FPS"), out var pf) ? pf : null;
    MethodDefinition? refreshRateShim = null;
    {
        var screenDef = (getCurRes ?? getRes)?.DeclaringType.Resolve();
        if (screenDef == null && getFps != null) try { screenDef = new TypeReference("UnityEngine", "Screen", mod, getFps.DeclaringType.Scope).Resolve(); } catch { }
        var curRes = screenDef?.Methods.FirstOrDefault(x => x.Name == "get_currentResolution" && x.Parameters.Count == 0);
        var resDef = curRes?.ReturnType.Resolve();
        MethodReference? ratio = null, value = null, plain = null;
        var ratioDef = resDef?.Methods.FirstOrDefault(x => x.Name == "get_refreshRateRatio" && x.Parameters.Count == 0);
        if (ratioDef != null)
        {
            var valDef = ratioDef.ReturnType.Resolve()?.Methods.FirstOrDefault(x => x.Name == "get_value" && x.Parameters.Count == 0);
            if (valDef != null) { ratio = mod.ImportReference(ratioDef); value = mod.ImportReference(valDef); }
        }
        if (ratio == null)
        {
            var plainDef = resDef?.Methods.FirstOrDefault(x => x.Name == "get_refreshRate" && x.Parameters.Count == 0);
            if (plainDef != null) plain = mod.ImportReference(plainDef);
        }
        if (curRes != null && (ratio != null || plain != null))
        {
            var cur = mod.ImportReference(curRes);
            var m = new MethodDefinition("RefreshRate", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Int32);
            host.Methods.Add(m);
            var b = m.Body; b.InitLocals = true;
            var vRes = new VariableDefinition(cur.ReturnType); b.Variables.Add(vRes);
            var il = b.GetILProcessor();
            il.Emit(OpCodes.Call, cur); il.Emit(OpCodes.Stloc, vRes);
            if (ratio != null)
            {
                var vRR = new VariableDefinition(ratio.ReturnType); b.Variables.Add(vRR);
                il.Emit(OpCodes.Ldloca, vRes); il.Emit(OpCodes.Call, ratio); il.Emit(OpCodes.Stloc, vRR);
                il.Emit(OpCodes.Ldloca, vRR); il.Emit(OpCodes.Call, value!);
            }
            else
            {
                il.Emit(OpCodes.Ldloca, vRes); il.Emit(OpCodes.Call, plain!);
            }
            il.Emit(OpCodes.Conv_R4); il.Emit(OpCodes.Ldc_R4, 0.5f); il.Emit(OpCodes.Add); il.Emit(OpCodes.Conv_I4);
            il.Emit(OpCodes.Ret);
            refreshRateShim = m;
        }
    }
    if (getVsync is { } setVsync)
    {
        var app = new TypeReference("UnityEngine", "Application", mod, setVsync.DeclaringType.Scope);
        var setFps = getFps ?? new MethodReference("set_targetFrameRate", mod.TypeSystem.Void, app);
        if (getFps == null) setFps.Parameters.Add(new ParameterDefinition(mod.TypeSystem.Int32));
        var m = new MethodDefinition("SetVSync", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Void);
        m.Parameters.Add(new ParameterDefinition(mod.TypeSystem.Int32));
        host.Methods.Add(m);
        m.Body.InitLocals = true;
        var appliedV = new VariableDefinition(mod.TypeSystem.Int32); m.Body.Variables.Add(appliedV);
        var il = m.Body.GetILProcessor();
        var notifyRef = Notify();
        void EmitApplied()
        {
            il.Emit(OpCodes.Ldloc, appliedV); il.Emit(OpCodes.Call, setFps);
            if (notifyRef != null) { il.Emit(OpCodes.Ldloc, appliedV); il.Emit(OpCodes.Call, notifyRef); }
        }
        var own = il.Create(OpCodes.Ldarg_0);
        il.Emit(OpCodes.Ldstr, "PORTHUB_FPS"); il.Emit(OpCodes.Call, Setting()); il.Emit(OpCodes.Brfalse, own);
        il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, setVsync);
        il.Emit(OpCodes.Ldstr, "PORTHUB_FPS"); il.Emit(OpCodes.Call, Setting()); il.Emit(OpCodes.Stloc, appliedV); EmitApplied(); il.Emit(OpCodes.Ret);
        il.Append(own); il.Emit(OpCodes.Call, setVsync);
        if (patchFps is { } fps) { il.Emit(OpCodes.Ldc_I4, fps); il.Emit(OpCodes.Stloc, appliedV); EmitApplied(); }
        il.Emit(OpCodes.Ret);
        vsyncShim = m;
    }
    if (getFps != null)
    {
        var m = new MethodDefinition("SetTargetFrameRate", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Void);
        m.Parameters.Add(new ParameterDefinition(mod.TypeSystem.Int32));
        host.Methods.Add(m);
        var b = m.Body; b.InitLocals = true;
        var applied = new VariableDefinition(mod.TypeSystem.Int32); b.Variables.Add(applied);
        var hzVar = new VariableDefinition(mod.TypeSystem.Int32); b.Variables.Add(hzVar);
        var il = b.GetILProcessor();
        var notifyRef = Notify();
        var exit = il.Create(OpCodes.Nop);
        il.Emit(OpCodes.Ldstr, "PORTHUB_FPS"); il.Emit(OpCodes.Call, Setting()); il.Emit(OpCodes.Stloc, applied);
        il.Emit(OpCodes.Ldloc, applied); il.Emit(OpCodes.Brtrue, exit);
        il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Stloc, applied);
        il.Emit(OpCodes.Ldloc, applied); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Bgt, exit);
        if (refreshRateShim != null)
        {
            var afterHz = il.Create(OpCodes.Nop);
            il.Emit(OpCodes.Call, refreshRateShim); il.Emit(OpCodes.Stloc, hzVar);
            il.Emit(OpCodes.Ldloc, hzVar); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ble, afterHz);
            il.Emit(OpCodes.Ldloc, hzVar); il.Emit(OpCodes.Stloc, applied);
            il.Append(afterHz);
        }
        if (patchFps is { } pfps)
        {
            // The recipe's cap wins over the panel rate: vsync on a 120 Hz panel would otherwise run at 120 fps.
            il.Emit(OpCodes.Ldc_I4, pfps); il.Emit(OpCodes.Stloc, applied);
        }
        il.Append(exit);
        il.Emit(OpCodes.Ldloc, applied); il.Emit(OpCodes.Call, getFps);
        if (notifyRef != null) { il.Emit(OpCodes.Ldloc, applied); il.Emit(OpCodes.Call, notifyRef); }
        il.Emit(OpCodes.Ret);
        fpsShim = m;
    }
    int n = 0;
    // PATCH_PADKEYS=1: Unity's Android player also reports some gamepad buttons as keyboard keys (Start as Return, the
    // shoulders as Shift), so a game that switches between pad and keyboard prompts keeps flipping. Keyboard keys
    // (KeyCode below Mouse0, 323) read as up while any gamepad button (JoystickButton0-19, 330-349) is down.
    if (padKeys && !virtPad)
        foreach (var name in new[] { "GetKey", "GetKeyDown" })
        {
            var orig = mod.GetTypes().SelectMany(t => t.Methods).Where(x => x.HasBody).SelectMany(x => x.Body.Instructions).Select(i => i.Operand as MethodReference)
                .FirstOrDefault(r => r != null && r.DeclaringType.FullName == "UnityEngine.Input" && r.Name == name && r.Parameters[0].ParameterType.FullName == "UnityEngine.KeyCode");
            if (orig == null) continue;
            var held = new MethodReference("GetKey", mod.TypeSystem.Boolean, orig.DeclaringType);
            held.Parameters.Add(new ParameterDefinition(orig.Parameters[0].ParameterType));
            var m = new MethodDefinition(name, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Boolean);
            m.Parameters.Add(new ParameterDefinition(orig.Parameters[0].ParameterType));
            host.Methods.Add(m);
            m.Body.InitLocals = true; var k = new VariableDefinition(mod.TypeSystem.Int32); m.Body.Variables.Add(k);
            var il = m.Body.GetILProcessor();
            var no = il.Create(OpCodes.Ldc_I4_0); var yes = il.Create(OpCodes.Ldc_I4_1); var loop = il.Create(OpCodes.Ldloc, k);
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, orig); il.Emit(OpCodes.Brfalse, no);
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, 323); il.Emit(OpCodes.Bge, yes);
            il.Emit(OpCodes.Ldc_I4, 330); il.Emit(OpCodes.Stloc, k);
            il.Append(loop); il.Emit(OpCodes.Call, held); il.Emit(OpCodes.Brtrue, no);
            il.Emit(OpCodes.Ldloc, k); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, k);
            il.Emit(OpCodes.Ldloc, k); il.Emit(OpCodes.Ldc_I4, 350); il.Emit(OpCodes.Blt, loop);
            il.Append(yes); il.Emit(OpCodes.Ret); il.Append(no); il.Emit(OpCodes.Ret);
            foreach (var t in mod.GetTypes()) if (t != host) foreach (var mm in t.Methods.Where(x => x.HasBody))
                foreach (var i in mm.Body.Instructions)
                    if (i.Operand is MethodReference r && r.FullName == orig.FullName) { i.Operand = m; n++; }
        }
    // PATCH_VIRTPAD=1: PortHub's touch gamepad as a real Xbox joystick for Unity's legacy Input API.
    // Rewired, InControl and plain Input.GetKey games all read UnityEngine.Input, so one rewrite here (the
    // native joystick names/keys/axes merged with the canonical pad state from libporthub_virtpad) makes
    // the touch pad an Xbox controller for every such game, with no per-game patch. The padkeys
    // suppression (no keyboard keys while a pad button is held) is folded in when PATCH_PADKEYS is also set.
    if (virtPad)
    {
        MethodReference? InputOrig(string name, string ret, string? param) =>
            mod.GetTypes().SelectMany(t => t.Methods).Where(x => x.HasBody).SelectMany(x => x.Body.Instructions).Select(i => i.Operand as MethodReference)
                .FirstOrDefault(r => r != null && r.DeclaringType.FullName == "UnityEngine.Input" && r.Name == name && r.ReturnType.FullName == ret &&
                    (param == null ? r.Parameters.Count == 0 : r.Parameters.Count == 1 && r.Parameters[0].ParameterType.FullName == param));
        var origGetKey = InputOrig("GetKey", "System.Boolean", "UnityEngine.KeyCode");
        var origGetKeyDown = InputOrig("GetKeyDown", "System.Boolean", "UnityEngine.KeyCode");
        var origGetKeyUp = InputOrig("GetKeyUp", "System.Boolean", "UnityEngine.KeyCode");
        var origGetAxis = InputOrig("GetAxis", "System.Single", "System.String");
        var origGetAxisRaw = InputOrig("GetAxisRaw", "System.Single", "System.String");
        var origNames = InputOrig("GetJoystickNames", "System.String[]", null);
        if (origGetKey != null || origGetKeyDown != null || origGetKeyUp != null || origGetAxis != null || origGetAxisRaw != null || origNames != null)
        {
            var virtRef = new ModuleReference("porthub_virtpad");
            mod.ModuleReferences.Add(virtRef);
            MethodDefinition Pinv(string name, TypeReference ret, params TypeReference[] ps)
            {
                var m = new MethodDefinition(name, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, ret);
                foreach (var p in ps) m.Parameters.Add(new ParameterDefinition(p));
                m.PInvokeInfo = new PInvokeInfo(PInvokeAttributes.CallConvWinapi, name, virtRef);
                host.Methods.Add(m);
                return m;
            }
            var padButtonsM = Pinv("porthub_pad_buttons", mod.TypeSystem.Int32);
            var padAxisM = Pinv("porthub_pad_axis", mod.TypeSystem.Single, mod.TypeSystem.Int32);
            var padConnectedM = Pinv("porthub_pad_connected", mod.TypeSystem.Int32);
            MethodDefinition Helper(string name, TypeReference ret, params TypeReference[] ps)
            {
                var m = new MethodDefinition(name, MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, ret);
                foreach (var p in ps) m.Parameters.Add(new ParameterDefinition(p));
                host.Methods.Add(m);
                m.Body.InitLocals = true;
                return m;
            }
            var prevField = new FieldDefinition("PortHubVirtPrev", FieldAttributes.Private | FieldAttributes.Static, new ArrayType(mod.TypeSystem.Int32));
            host.Fields.Add(prevField);
            var prevCctor = new MethodDefinition(".cctor", MethodAttributes.Private | MethodAttributes.Static | MethodAttributes.HideBySig | MethodAttributes.SpecialName | MethodAttributes.RTSpecialName, mod.TypeSystem.Void);
            host.Methods.Add(prevCctor);
            prevCctor.Body.InitLocals = true;
            {
                var il = prevCctor.Body.GetILProcessor();
                il.Emit(OpCodes.Ldc_I4, 20); il.Emit(OpCodes.Newarr, mod.TypeSystem.Int32); il.Emit(OpCodes.Stsfld, prevField); il.Emit(OpCodes.Ret);
            }
            // Canonical button for a Unity joystick index: Android order A B X Y LB RB LT RT L3 R3 Start Select Guide.
            var virtLevel = Helper("PortHubVirtLevel", mod.TypeSystem.Boolean, mod.TypeSystem.Int32);
            {
                var il = virtLevel.Body.GetILProcessor();
                var trueLbl = il.Create(OpCodes.Ldc_I4_1);
                var falseLbl = il.Create(OpCodes.Ldc_I4_0);
                il.Emit(OpCodes.Call, padConnectedM); il.Emit(OpCodes.Brfalse, falseLbl);
                foreach (var (joy, ax) in new[] { (6, 4), (7, 5) })
                {
                    var next = il.Create(OpCodes.Nop);
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, joy); il.Emit(OpCodes.Bne_Un, next);
                    il.Emit(OpCodes.Ldc_I4, ax); il.Emit(OpCodes.Call, padAxisM); il.Emit(OpCodes.Ldc_R4, 0.35f); il.Emit(OpCodes.Bgt, trueLbl);
                    il.Append(next);
                }
                foreach (var (joy, bit) in new[] { (0, 0), (1, 1), (2, 2), (3, 3), (8, 7), (9, 8), (10, 6), (11, 4), (12, 5), (4, 9), (5, 10) })
                {
                    var next = il.Create(OpCodes.Nop);
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, joy); il.Emit(OpCodes.Bne_Un, next);
                    il.Emit(OpCodes.Call, padButtonsM); il.Emit(OpCodes.Ldc_I4, 1 << bit); il.Emit(OpCodes.And); il.Emit(OpCodes.Brtrue, trueLbl);
                    il.Append(next);
                }
                il.Append(falseLbl); il.Emit(OpCodes.Ret);
                il.Append(trueLbl); il.Emit(OpCodes.Ret);
            }
            MethodDefinition VirtEdge(string name, bool down)
            {
                var m = Helper(name, mod.TypeSystem.Boolean, mod.TypeSystem.Int32);
                var il = m.Body.GetILProcessor();
                var nowV = new VariableDefinition(mod.TypeSystem.Boolean); var prevV = new VariableDefinition(mod.TypeSystem.Int32);
                m.Body.Variables.Add(nowV); m.Body.Variables.Add(prevV);
                var trueLbl = il.Create(OpCodes.Ldc_I4_1);
                var falseLbl = il.Create(OpCodes.Ldc_I4_0);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, virtLevel); il.Emit(OpCodes.Stloc, nowV);
                il.Emit(OpCodes.Ldsfld, prevField); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldelem_I4); il.Emit(OpCodes.Stloc, prevV);
                il.Emit(OpCodes.Ldsfld, prevField); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, nowV); il.Emit(OpCodes.Stelem_I4);
                if (down) { il.Emit(OpCodes.Ldloc, nowV); il.Emit(OpCodes.Brfalse, falseLbl); il.Emit(OpCodes.Ldloc, prevV); il.Emit(OpCodes.Brtrue, falseLbl); }
                else { il.Emit(OpCodes.Ldloc, nowV); il.Emit(OpCodes.Brtrue, falseLbl); il.Emit(OpCodes.Ldloc, prevV); il.Emit(OpCodes.Brfalse, falseLbl); }
                il.Append(trueLbl); il.Emit(OpCodes.Ret);
                il.Append(falseLbl); il.Emit(OpCodes.Ret);
                return m;
            }
            var virtTrack = Helper("PortHubVirtTrack", mod.TypeSystem.Boolean, mod.TypeSystem.Int32);
            {
                var il = virtTrack.Body.GetILProcessor();
                var nowV = new VariableDefinition(mod.TypeSystem.Boolean);
                virtTrack.Body.Variables.Add(nowV);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, virtLevel); il.Emit(OpCodes.Stloc, nowV);
                il.Emit(OpCodes.Ldsfld, prevField); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, nowV); il.Emit(OpCodes.Stelem_I4);
                il.Emit(OpCodes.Ldloc, nowV); il.Emit(OpCodes.Ret);
            }
            var virtDown = VirtEdge("PortHubVirtDown", true);
            var virtUp = VirtEdge("PortHubVirtUp", false);
            MethodDefinition VirtJoy(string name, MethodDefinition edge)
            {
                var m = Helper(name, mod.TypeSystem.Boolean, mod.TypeSystem.Int32);
                var il = m.Body.GetILProcessor();
                var falseLbl = il.Create(OpCodes.Ldc_I4_0);
                var vn = new VariableDefinition(mod.TypeSystem.Int32);
                m.Body.Variables.Add(vn);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, 330); il.Emit(OpCodes.Sub); il.Emit(OpCodes.Stloc, vn);
                il.Emit(OpCodes.Ldloc, vn); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Blt, falseLbl);
                il.Emit(OpCodes.Ldloc, vn); il.Emit(OpCodes.Ldc_I4, 20); il.Emit(OpCodes.Bge, falseLbl);
                il.Emit(OpCodes.Ldloc, vn); il.Emit(OpCodes.Call, edge); il.Emit(OpCodes.Ret);
                il.Append(falseLbl); il.Emit(OpCodes.Ret);
                return m;
            }
            var virtKeyLevel = VirtJoy("PortHubVirtKeyLevel", virtTrack);
            var virtKeyDown = VirtJoy("PortHubVirtKeyDown", virtDown);
            var virtKeyUp = VirtJoy("PortHubVirtKeyUp", virtUp);
            var virtAny = Helper("PortHubVirtAny", mod.TypeSystem.Boolean);
            {
                var il = virtAny.Body.GetILProcessor();
                var trueLbl = il.Create(OpCodes.Ldc_I4_1);
                var falseLbl = il.Create(OpCodes.Ldc_I4_0);
                il.Emit(OpCodes.Call, padConnectedM); il.Emit(OpCodes.Brfalse, falseLbl);
                il.Emit(OpCodes.Call, padButtonsM); il.Emit(OpCodes.Brtrue, trueLbl);
                foreach (var ax in new[] { 4, 5 })
                {
                    il.Emit(OpCodes.Ldc_I4, ax); il.Emit(OpCodes.Call, padAxisM); il.Emit(OpCodes.Ldc_R4, 0.35f); il.Emit(OpCodes.Bgt, trueLbl);
                }
                il.Append(falseLbl); il.Emit(OpCodes.Ret);
                il.Append(trueLbl); il.Emit(OpCodes.Ret);
            }
            var virtAxisByIndex = Helper("PortHubVirtAxisByIndex", mod.TypeSystem.Single, mod.TypeSystem.Int32);
            {
                var il = virtAxisByIndex.Body.GetILProcessor();
                void AxisCase(int n, Action emit)
                {
                    var next = il.Create(OpCodes.Nop);
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, n); il.Emit(OpCodes.Bne_Un, next);
                    emit();
                    il.Append(next);
                }
                void AxisRet(int ax, bool neg)
                {
                    il.Emit(OpCodes.Ldc_I4, ax); il.Emit(OpCodes.Call, padAxisM);
                    if (neg) il.Emit(OpCodes.Neg);
                    il.Emit(OpCodes.Ret);
                }
                void HatRet(int plusBit, int minusBit)
                {
                    il.Emit(OpCodes.Call, padButtonsM); il.Emit(OpCodes.Ldc_I4, 1 << plusBit); il.Emit(OpCodes.And);
                    il.Emit(OpCodes.Call, padButtonsM); il.Emit(OpCodes.Ldc_I4, 1 << minusBit); il.Emit(OpCodes.And);
                    il.Emit(OpCodes.Sub); il.Emit(OpCodes.Conv_R4); il.Emit(OpCodes.Ret);
                }
                AxisCase(1, () => AxisRet(0, false));
                AxisCase(2, () => AxisRet(1, true));
                AxisCase(3, () => AxisRet(2, false));
                AxisCase(4, () => AxisRet(3, false));
                AxisCase(5, () => HatRet(14, 13));
                AxisCase(6, () => HatRet(12, 11));
                AxisCase(7, () => AxisRet(4, false));
                AxisCase(8, () => AxisRet(5, false));
                AxisCase(9, () => AxisRet(4, false));
                AxisCase(10, () => AxisRet(5, false));
                il.Emit(OpCodes.Ldc_R4, 0f); il.Emit(OpCodes.Ret);
            }
            var strEquals = mod.ImportReference(Corlib("System", "String").Methods.First(x => x.Name == "Equals" && x.IsStatic && x.Parameters.Count == 2));
            var strEndsWith = mod.ImportReference(Corlib("System", "String").Methods.First(x => x.Name == "EndsWith" && x.Parameters.Count == 1 && x.Parameters[0].ParameterType.FullName == "System.String"));
            var virtAxis = Helper("PortHubVirtAxis", mod.TypeSystem.Single, mod.TypeSystem.String);
            {
                var il = virtAxis.Body.GetILProcessor();
                var notNull = il.Create(OpCodes.Nop);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Brtrue, notNull);
                il.Emit(OpCodes.Ldc_R4, 0f); il.Emit(OpCodes.Ret);
                il.Append(notNull);
                void Named(string name, Action emit)
                {
                    var next = il.Create(OpCodes.Nop);
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldstr, name); il.Emit(OpCodes.Call, strEquals); il.Emit(OpCodes.Brfalse, next);
                    emit();
                    il.Append(next);
                }
                Named("Horizontal", () => { il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Call, padAxisM); il.Emit(OpCodes.Ret); });
                Named("Vertical", () => { il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Call, padAxisM); il.Emit(OpCodes.Neg); il.Emit(OpCodes.Ret); });
                for (int axn = 10; axn >= 1; axn--)
                {
                    foreach (var suffix in new[] { "Axis " + axn, "Axis" + axn })
                    {
                        var next = il.Create(OpCodes.Nop);
                        il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldstr, suffix); il.Emit(OpCodes.Callvirt, strEndsWith); il.Emit(OpCodes.Brfalse, next);
                        il.Emit(OpCodes.Ldc_I4, axn); il.Emit(OpCodes.Call, virtAxisByIndex); il.Emit(OpCodes.Ret);
                        il.Append(next);
                    }
                }
                il.Emit(OpCodes.Ldc_R4, 0f); il.Emit(OpCodes.Ret);
            }
            var pairs = new List<(MethodReference, MethodDefinition)>();
            MethodDefinition? KeyShim(string name, MethodReference? orig, MethodDefinition virtKey)
            {
                if (orig == null) return null;
                var shim = Helper(name, mod.TypeSystem.Boolean, orig.Parameters[0].ParameterType);
                var il = shim.Body.GetILProcessor();
                var origV = new VariableDefinition(mod.TypeSystem.Boolean); var kv = new VariableDefinition(mod.TypeSystem.Int32);
                shim.Body.Variables.Add(origV); shim.Body.Variables.Add(kv);
                var trueLbl = il.Create(OpCodes.Ldc_I4_1);
                var falseLbl = il.Create(OpCodes.Ldc_I4_0);
                var retOrig = il.Create(OpCodes.Ldloc, origV);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, virtKey); il.Emit(OpCodes.Brtrue, trueLbl);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, orig); il.Emit(OpCodes.Stloc, origV);
                if (padKeys)
                {
                    var held = new MethodReference("GetKey", mod.TypeSystem.Boolean, orig.DeclaringType);
                    held.Parameters.Add(new ParameterDefinition(orig.Parameters[0].ParameterType));
                    var loop = il.Create(OpCodes.Ldloc, kv);
                    il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Brfalse, retOrig);
                    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4, 323); il.Emit(OpCodes.Bge, retOrig);
                    il.Emit(OpCodes.Ldc_I4, 330); il.Emit(OpCodes.Stloc, kv);
                    il.Append(loop);
                    il.Emit(OpCodes.Conv_U4); il.Emit(OpCodes.Call, held); il.Emit(OpCodes.Brtrue, falseLbl);
                    il.Emit(OpCodes.Ldloc, kv); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, kv);
                    il.Emit(OpCodes.Ldloc, kv); il.Emit(OpCodes.Ldc_I4, 350); il.Emit(OpCodes.Blt, loop);
                    il.Emit(OpCodes.Call, virtAny); il.Emit(OpCodes.Brtrue, falseLbl);
                }
                il.Append(retOrig); il.Emit(OpCodes.Ret);
                il.Append(trueLbl); il.Emit(OpCodes.Ret);
                il.Append(falseLbl); il.Emit(OpCodes.Ret);
                pairs.Add((orig, shim));
                return shim;
            }
            KeyShim("GetKey", origGetKey, virtKeyLevel);
            KeyShim("GetKeyDown", origGetKeyDown, virtKeyDown);
            KeyShim("GetKeyUp", origGetKeyUp, virtKeyUp);
            MethodDefinition? AxisShim(string name, MethodReference? orig)
            {
                if (orig == null) return null;
                var shim = Helper(name, mod.TypeSystem.Single, mod.TypeSystem.String);
                var il = shim.Body.GetILProcessor();
                var absM = mod.ImportReference(Corlib("System", "Math").Methods.First(x => x.Name == "Abs" && x.Parameters.Count == 1 && x.Parameters[0].ParameterType.FullName == "System.Single"));
                var origV = new VariableDefinition(mod.TypeSystem.Single); var virtV = new VariableDefinition(mod.TypeSystem.Single);
                shim.Body.Variables.Add(origV); shim.Body.Variables.Add(virtV);
                var virtWins = il.Create(OpCodes.Ldloc, virtV);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, orig); il.Emit(OpCodes.Stloc, origV);
                il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Call, virtAxis); il.Emit(OpCodes.Stloc, virtV);
                il.Emit(OpCodes.Ldloc, virtV); il.Emit(OpCodes.Call, absM); il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Call, absM); il.Emit(OpCodes.Bgt, virtWins);
                il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Ret);
                il.Append(virtWins); il.Emit(OpCodes.Ret);
                pairs.Add((orig, shim));
                return shim;
            }
            AxisShim("GetAxis", origGetAxis);
            AxisShim("GetAxisRaw", origGetAxisRaw);
            if (origNames != null)
            {
                var shim = Helper("GetJoystickNames", new ArrayType(mod.TypeSystem.String));
                var il = shim.Body.GetILProcessor();
                var origV = new VariableDefinition(new ArrayType(mod.TypeSystem.String));
                var lenV = new VariableDefinition(mod.TypeSystem.Int32); var iV = new VariableDefinition(mod.TypeSystem.Int32);
                var resV = new VariableDefinition(new ArrayType(mod.TypeSystem.String));
                shim.Body.Variables.Add(origV); shim.Body.Variables.Add(lenV); shim.Body.Variables.Add(iV); shim.Body.Variables.Add(resV);
                var retOrig = il.Create(OpCodes.Ldloc, origV);
                var addVirt = il.Create(OpCodes.Nop);
                var loop = il.Create(OpCodes.Ldloc, iV);
                var arrayCopy = mod.ImportReference(Corlib("System", "Array").Methods.First(x => x.Name == "Copy" && x.Parameters.Count == 3));
                il.Emit(OpCodes.Call, origNames); il.Emit(OpCodes.Stloc, origV);
                il.Emit(OpCodes.Call, padConnectedM); il.Emit(OpCodes.Brfalse, retOrig);
                il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Ldlen); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Stloc, lenV);
                il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, iV);
                il.Append(loop);
                il.Emit(OpCodes.Ldloc, iV); il.Emit(OpCodes.Ldloc, lenV); il.Emit(OpCodes.Bge, addVirt);
                il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Ldloc, iV); il.Emit(OpCodes.Ldelem_Ref); il.Emit(OpCodes.Ldstr, "Xbox 360 Controller"); il.Emit(OpCodes.Call, strEquals); il.Emit(OpCodes.Brtrue, retOrig);
                il.Emit(OpCodes.Ldloc, iV); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, iV); il.Emit(OpCodes.Br, loop);
                il.Append(addVirt);
                il.Emit(OpCodes.Ldloc, lenV); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Newarr, mod.TypeSystem.String); il.Emit(OpCodes.Stloc, resV);
                il.Emit(OpCodes.Ldloc, origV); il.Emit(OpCodes.Ldloc, resV); il.Emit(OpCodes.Ldloc, lenV); il.Emit(OpCodes.Call, arrayCopy);
                il.Emit(OpCodes.Ldloc, resV); il.Emit(OpCodes.Ldloc, lenV); il.Emit(OpCodes.Ldstr, "Xbox 360 Controller"); il.Emit(OpCodes.Stelem_Ref);
                il.Emit(OpCodes.Ldloc, resV); il.Emit(OpCodes.Ret);
                il.Append(retOrig); il.Emit(OpCodes.Ret);
                pairs.Add((origNames, shim));
            }
            foreach (var t in mod.GetTypes()) if (t != host) foreach (var mm in t.Methods.Where(x => x.HasBody))
                foreach (var i in mm.Body.Instructions)
                    if (i.Operand is MethodReference r)
                        foreach (var (o, s) in pairs) if (r.FullName == o.FullName) { i.Operand = s; n++; break; }
        }
    }
    // Screen.SetResolution with a portrait size (from that list, or saved in the game's settings): swap it to landscape.
    var setResCalls = mod.GetTypes().SelectMany(t => t.Methods).Where(x => x.HasBody).SelectMany(x => x.Body.Instructions)
        .Select(i => i.Operand as MethodReference).Where(r => r != null && r.DeclaringType.FullName == "UnityEngine.Screen" && r.Name == "SetResolution")
        .GroupBy(r => r!.FullName).Select(g => g.First()!).ToList();
    var setResShims = new Dictionary<string, MethodDefinition>();
    foreach (var orig in setResCalls)
    {
        var m = new MethodDefinition("SetResolution", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, mod.TypeSystem.Void);
        foreach (var p in orig.Parameters) m.Parameters.Add(new ParameterDefinition(p.ParameterType));
        host.Methods.Add(m);
        m.Body.InitLocals = true;
        var il = m.Body.GetILProcessor();
        // Landscape width/height (swap a portrait request), then PORTHUB_HEIGHT if set.
        var vW = new VariableDefinition(mod.TypeSystem.Int32); var vH = new VariableDefinition(mod.TypeSystem.Int32); var vSet = new VariableDefinition(mod.TypeSystem.Int32);
        foreach (var v in new[] { vW, vH, vSet }) m.Body.Variables.Add(v);
        var swapped = il.Create(OpCodes.Ldarg_1);
        var plain = il.Create(OpCodes.Ldarg_0);
        var rest = il.Create(OpCodes.Nop);
        il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Bge, plain);
        il.Append(swapped); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Br, rest);
        il.Append(plain); il.Emit(OpCodes.Ldarg_1);
        il.Append(rest);
        var go = il.Create(OpCodes.Nop);
        il.Emit(OpCodes.Stloc, vH); il.Emit(OpCodes.Stloc, vW);
        il.Emit(OpCodes.Ldstr, "PORTHUB_HEIGHT"); il.Emit(OpCodes.Call, Setting()); il.Emit(OpCodes.Stloc, vSet);
        il.Emit(OpCodes.Ldloc, vSet); il.Emit(OpCodes.Brfalse, go);
        il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ble, go);
        il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Ldloc, vSet); il.Emit(OpCodes.Mul); il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Div);
        il.Emit(OpCodes.Ldc_I4, -2); il.Emit(OpCodes.And); il.Emit(OpCodes.Stloc, vW);
        il.Emit(OpCodes.Ldloc, vSet); il.Emit(OpCodes.Stloc, vH);
        il.Append(go);
        if (resHeights.Count > 0)
        {
            // Unity 2017 on Android swaps Screen.SetResolution's width/height with the device's physical orientation
            // (portrait at call time -> Screen.width/height come back swapped and the game letterboxes into a strip).
            // Pre-swap while the sensor reports portrait; if Screen still comes back portrait, call the other way.
            var screenType = orig.DeclaringType.Resolve();
            var getScreenW = mod.ImportReference(screenType.Methods.First(x => x.Name == "get_width"));
            var getScreenH = mod.ImportReference(screenType.Methods.First(x => x.Name == "get_height"));
            var inputT = screenType.Module.GetType("UnityEngine.Input");
            MethodReference? getDev = inputT?.Methods.FirstOrDefault(x => x.Name == "get_deviceOrientation");
            if (getDev != null) getDev = mod.ImportReference(getDev);
            var vCw = new VariableDefinition(mod.TypeSystem.Int32); var vCh = new VariableDefinition(mod.TypeSystem.Int32);
            var vTmp = new VariableDefinition(mod.TypeSystem.Int32); var vDev = new VariableDefinition(mod.TypeSystem.Int32);
            foreach (var v in new[] { vCw, vCh, vTmp, vDev }) m.Body.Variables.Add(v);
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Stloc, vCw);
            il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Stloc, vCh);
            if (getDev != null)
            {
                var afterDev = il.Create(OpCodes.Nop);
                var doSwap = il.Create(OpCodes.Nop);
                il.Emit(OpCodes.Call, getDev); il.Emit(OpCodes.Stloc, vDev);
                il.Emit(OpCodes.Ldloc, vDev); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Beq, doSwap);
                il.Emit(OpCodes.Ldloc, vDev); il.Emit(OpCodes.Ldc_I4_2); il.Emit(OpCodes.Bne_Un, afterDev);
                il.Append(doSwap);
                il.Emit(OpCodes.Ldloc, vCw); il.Emit(OpCodes.Stloc, vTmp);
                il.Emit(OpCodes.Ldloc, vCh); il.Emit(OpCodes.Stloc, vCw);
                il.Emit(OpCodes.Ldloc, vTmp); il.Emit(OpCodes.Stloc, vCh);
                il.Append(afterDev);
            }
            il.Emit(OpCodes.Ldloc, vCw); il.Emit(OpCodes.Ldloc, vCh);
            for (int k = 2; k < orig.Parameters.Count; k++) il.Emit(OpCodes.Ldarg, m.Parameters[k]);
            il.Emit(OpCodes.Call, orig);
            var doneCall = il.Create(OpCodes.Nop);
            // Unity may report the native display size rather than the requested one, so check orientation.
            il.Emit(OpCodes.Call, getScreenW); il.Emit(OpCodes.Call, getScreenH); il.Emit(OpCodes.Bge, doneCall);
            il.Emit(OpCodes.Ldloc, vCh); il.Emit(OpCodes.Ldloc, vCw);
            for (int k = 2; k < orig.Parameters.Count; k++) il.Emit(OpCodes.Ldarg, m.Parameters[k]);
            il.Emit(OpCodes.Call, orig);
            il.Append(doneCall);
        }
        else
        {
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Ldloc, vH);
            for (int k = 2; k < orig.Parameters.Count; k++) il.Emit(OpCodes.Ldarg, m.Parameters[k]);
            il.Emit(OpCodes.Call, orig);
        }
        if (dbg != null)
        {
            var fmt = mod.ImportReference(Corlib("System", "String").Methods.First(x => x.Name == "Format" && x.Parameters.Count == 3 && x.Parameters[1].ParameterType.FullName == "System.Object"));
            il.Emit(OpCodes.Ldstr, "PORTHUB Screen.SetResolution {0}x{1}");
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Box, mod.TypeSystem.Int32); il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Box, mod.TypeSystem.Int32);
            il.Emit(OpCodes.Call, fmt); il.Emit(OpCodes.Call, mod.ImportReference(dbg.Methods.First(x => x.Name == "Log" && x.Parameters.Count == 1)));
        }
        il.Emit(OpCodes.Ret);
        setResShims[orig.FullName] = m;
    }
    if (setResShims.Count > 0)
        foreach (var t in mod.GetTypes()) if (t != host) foreach (var mm in t.Methods.Where(x => x.HasBody))
            foreach (var i in mm.Body.Instructions)
                if (i.Operand is MethodReference r && setResShims.TryGetValue(r.FullName, out var to)) { i.Operand = to; n++; }
    foreach (var t in mod.GetTypes()) if (t != host) foreach (var mm in t.Methods.Where(x => x.HasBody))
        foreach (var i in mm.Body.Instructions)
            if (i.Operand is MethodReference r && redirect.TryGetValue(r.DeclaringType.FullName + "::" + r.Name, out var to) && to.Parameters.Count == r.Parameters.Count + (r.HasThis ? 1 : 0))
            { i.OpCode = OpCodes.Call; i.Operand = to; n++; }
            else if (vsyncShim != null && i.Operand is MethodReference v && v.DeclaringType.FullName == "UnityEngine.QualitySettings" && v.Name == "set_vSyncCount")
            { i.Operand = vsyncShim; n++; }
            else if (fpsShim != null && i.Operand is MethodReference f && f.DeclaringType.FullName == "UnityEngine.Application" && f.Name == "set_targetFrameRate")
            { i.Operand = fpsShim; n++; }
    // PortHub reads these lines: it offers a game only the settings that reach it.
    if (setResShims.Count > 0) Console.WriteLine("  setting: height");
    if (vsyncShim != null || fpsShim != null) Console.WriteLine("  setting: fps");
    Console.WriteLine($"  shims: redirected {n} calls");
    return n;
}

// Int32 and UInt32 returns are the same bits: Wwise 2022 made some getters unsigned that PortHub's bridge returns as int.
static bool SameReturn(string a, string b) { return a == b || (a == "System.Int32" && b == "System.UInt32") || (a == "System.UInt32" && b == "System.Int32"); }
static string StripExt(string s) { s = s.EndsWith(".dll", StringComparison.OrdinalIgnoreCase) || s.EndsWith(".so", StringComparison.OrdinalIgnoreCase) ? Path.GetFileNameWithoutExtension(s) : s; return s.StartsWith("lib", StringComparison.OrdinalIgnoreCase) ? s[3..] : s; }

// Turns an extern P/Invoke into a managed method that returns a default value
// (AKRESULT methods return AK_Success, so Wwise setup code believes it worked).
static void RouteMethod(MethodDefinition m, MethodReference target)
{
    m.PInvokeInfo = null;
    m.IsPInvokeImpl = false;
    m.IsPreserveSig = false;
    m.ImplAttributes = MethodImplAttributes.IL | MethodImplAttributes.Managed;
    var body = new MethodBody(m);
    m.Body = body;
    var il = body.GetILProcessor();
    foreach (var p in m.Parameters) il.Emit(OpCodes.Ldarg, p);
    il.Emit(OpCodes.Call, target);
    il.Emit(OpCodes.Ret);
}

// GOG's Galaxy library and its C# bindings, by any of their file names.
static bool IsGalaxy(string module) => StripExt(module) is var n && (n.StartsWith("lib", StringComparison.OrdinalIgnoreCase) ? n[3..] : n).ToLowerInvariant()
    is "galaxy" or "galaxy64" or "galaxypeer" or "galaxypeer64" or "galaxycsharpglue";

static void StubMethod(MethodDefinition m, ModuleDefinition mod, int? intResult = null)
{
    m.PInvokeInfo = null;      // Cecil's setter turns PInvokeImpl back on, so clear the flag after
    m.IsPInvokeImpl = false;
    m.IsPreserveSig = false;
    m.ImplAttributes = MethodImplAttributes.IL | MethodImplAttributes.Managed;
    var body = new MethodBody(m) { InitLocals = true };
    m.Body = body;
    var il = body.GetILProcessor();
    var rt = m.ReturnType;
    foreach (var p in m.Parameters)
        if (p.IsOut && p.ParameterType is ByReferenceType br)
        {
            il.Emit(OpCodes.Ldarg, p);
            il.Emit(OpCodes.Initobj, br.ElementType);
        }
    if (rt.FullName == "System.Void") { il.Emit(OpCodes.Ret); return; }
    if (intResult.HasValue) { il.Emit(OpCodes.Ldc_I4, intResult.Value); il.Emit(OpCodes.Ret); return; }
    var resolved = rt.IsValueType ? rt.Resolve() : null;
    if (resolved != null && resolved.IsEnum && resolved.Name == "AKRESULT") { il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Ret); return; }
    var v = new VariableDefinition(rt);
    body.Variables.Add(v);
    il.Emit(OpCodes.Ldloc, v);
    il.Emit(OpCodes.Ret);
}
