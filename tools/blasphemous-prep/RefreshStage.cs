using Mono.Cecil;
using Mono.Cecil.Cil;
using Mono.Cecil.Rocks;

namespace PortHubBlasphemous;

/** Añade PortHubShims.SetPreferredRefreshRate, lo enlaza desde PortHubFpsApply y hace robusto SetResolution. */
static class RefreshStage
{
    public static void Run(string[] args)
    {
        if (args.Length < 2) { Console.Error.WriteLine("usage: RefreshStage <Assembly-CSharp.dll> <out dir>"); return; }
        var inputDll = Path.GetFullPath(args[0]);
        var outDir = Path.GetFullPath(args[1]);
        var (managedDir, refsDir) = StageSupport.ResolveDirs(inputDll);
        var resolver = StageSupport.CreateResolver(managedDir, refsDir);

        // Lectura diferida: así Tokens.Fix rellena el token de clave pública antes de que Cecil lea las
        // declaraciones de seguridad de mscorlib, que resolverían referencias por nombre y calcularían el SHA-1
        // con OpenSSL (BoringSSL en Android no expone a2d_ASN1_OBJECT).
        var asm = StageSupport.ReadAssembly(inputDll, resolver, deferred: true);
        var mod = asm.MainModule;
        using var core = StageSupport.LoadReference(managedDir, refsDir, resolver, "UnityEngine.CoreModule.dll", deferred: true);
        using var corlib = StageSupport.LoadReference(managedDir, refsDir, resolver, "mscorlib.dll", deferred: true);
        var coreMod = core.MainModule;
        var corlibMod = corlib.MainModule;

        TypeDefinition CoreType(string full) => StageSupport.FindType(coreMod, full);
        MethodReference CoreM(string type, string name, Func<MethodDefinition, bool>? pred = null) =>
            mod.ImportReference(StageSupport.FindMethod(CoreType(type), name, pred));

        var debugLog = CoreM("UnityEngine.Debug", "Log", m => m.Parameters.Count == 1);
        var debugLogExc = CoreM("UnityEngine.Debug", "LogException", m => m.Parameters.Count == 1);
        var screenType = CoreType("UnityEngine.Screen");
        var getW = mod.ImportReference(StageSupport.FindMethod(screenType, "get_width"));
        var getH = mod.ImportReference(StageSupport.FindMethod(screenType, "get_height"));
        var nativeSetRes = mod.ImportReference(StageSupport.FindMethod(screenType, "SetResolution", m => m.Parameters.Count == 3));
        var getDev = CoreM("UnityEngine.Input", "get_deviceOrientation", m => m.Parameters.Count == 0);
        var objType = mod.TypeSystem.Object;
        var floatType = mod.TypeSystem.Single;
        var voidType = mod.TypeSystem.Void;
        var excType = mod.ImportReference(StageSupport.FindType(corlibMod, "System.Exception"));
        var shims = StageSupport.FindType(mod, "PortHubShims");
        var setRes = StageSupport.FindMethod(shims, "SetResolution", m => m.Parameters.Count == 3);
        var hasRefresh = shims.Methods.Any(m => m.Name == "SetPreferredRefreshRate");

        // ---- SetResolution: pedir tamaño horizontal y, si Unity responde con una pantalla vertical
        // (algunos Android invierten ancho/alto según la orientación física), reintentar con el orden contrario.
        {
            var b = setRes.Body;
            b.Instructions.Clear(); b.Variables.Clear(); b.ExceptionHandlers.Clear(); b.InitLocals = true;
            var vW = new VariableDefinition(mod.TypeSystem.Int32); var vH = new VariableDefinition(mod.TypeSystem.Int32);
            var vCw = new VariableDefinition(mod.TypeSystem.Int32); var vCh = new VariableDefinition(mod.TypeSystem.Int32);
            var vDev = new VariableDefinition(mod.TypeSystem.Int32);
            foreach (var v in new[] { vW, vH, vCw, vCh, vDev }) b.Variables.Add(v);
            var il = b.GetILProcessor();

            // vW = max(width, height), vH = min(width, height)
            il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Stloc, vW);
            il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Stloc, vH);
            var landscape = Instruction.Create(OpCodes.Nop);
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Bge, landscape);
            il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Stloc, vDev); // reutilizado como temporal
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Stloc, vH);
            il.Emit(OpCodes.Ldloc, vDev); il.Emit(OpCodes.Stloc, vW);
            il.Append(landscape);

            il.Emit(OpCodes.Call, getDev); il.Emit(OpCodes.Conv_I4); il.Emit(OpCodes.Stloc, vDev);
            var portrait = Instruction.Create(OpCodes.Nop);
            var notPortrait = Instruction.Create(OpCodes.Nop);
            var callNative = Instruction.Create(OpCodes.Nop);
            il.Emit(OpCodes.Ldloc, vDev); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Beq, portrait);
            il.Emit(OpCodes.Ldloc, vDev); il.Emit(OpCodes.Ldc_I4_2); il.Emit(OpCodes.Bne_Un, notPortrait);
            il.Append(portrait);
            // Pre-swap mientras el sensor está en vertical.
            il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Stloc, vCw);
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Stloc, vCh);
            il.Emit(OpCodes.Br, callNative);
            il.Append(notPortrait);
            il.Emit(OpCodes.Ldloc, vW); il.Emit(OpCodes.Stloc, vCw);
            il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Stloc, vCh);
            il.Append(callNative);

            il.Emit(OpCodes.Ldloc, vCw); il.Emit(OpCodes.Ldloc, vCh); il.Emit(OpCodes.Ldarg_2); il.Emit(OpCodes.Call, nativeSetRes);

            // Si Screen sigue siendo vertical, probar el orden opuesto una sola vez.
            var done = Instruction.Create(OpCodes.Nop);
            il.Emit(OpCodes.Call, getW); il.Emit(OpCodes.Call, getH); il.Emit(OpCodes.Bge, done);
            il.Emit(OpCodes.Ldloc, vCh); il.Emit(OpCodes.Ldloc, vCw); il.Emit(OpCodes.Ldarg_2); il.Emit(OpCodes.Call, nativeSetRes);
            il.Append(done);
            il.Emit(OpCodes.Ret);
            b.OptimizeMacros();
        }

        // ---- SetPreferredRefreshRate(float): puente a GameActivity.setPreferredFrameRate.
        var ajoDef = CoreType("UnityEngine.AndroidJavaObject");
        var ajcDef = CoreType("UnityEngine.AndroidJavaClass");
        var ajcCtor = mod.ImportReference(StageSupport.FindMethod(ajcDef, ".ctor", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String"));
        var callStatic = mod.ImportReference(StageSupport.FindMethod(ajoDef, "CallStatic", m => !m.HasGenericParameters && m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.String"));
        var dispose = mod.ImportReference(StageSupport.FindMethod(ajoDef, "Dispose", m => m.Parameters.Count == 0));

        if (!shims.Methods.Any(m => m.Name == "SetPreferredRefreshRate"))
        {
            var set = new MethodDefinition("SetPreferredRefreshRate", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, voidType);
            set.Parameters.Add(new ParameterDefinition("hz", ParameterAttributes.None, floatType));
            shims.Methods.Add(set);
            var b = set.Body; b.InitLocals = true; b.MaxStackSize = 8;
            var vCls = new VariableDefinition(mod.ImportReference(ajcDef)); b.Variables.Add(vCls);
            var vEx = new VariableDefinition(excType); b.Variables.Add(vEx);
            var il = b.GetILProcessor();
            var tryStart = il.Create(OpCodes.Ldstr, "dev.porthub.unityrunner.GameActivity");
            var catchStart = il.Create(OpCodes.Stloc, vEx);
            var ret = il.Create(OpCodes.Ret);
            il.Append(tryStart);
            il.Emit(OpCodes.Newobj, ajcCtor);
            il.Emit(OpCodes.Stloc, vCls);
            il.Emit(OpCodes.Ldloc, vCls);
            il.Emit(OpCodes.Ldstr, "setPreferredFrameRate");
            il.Emit(OpCodes.Ldc_I4_1);
            il.Emit(OpCodes.Newarr, objType);
            il.Emit(OpCodes.Dup);
            il.Emit(OpCodes.Ldc_I4_0);
            il.Emit(OpCodes.Ldarg_0);
            il.Emit(OpCodes.Box, floatType);
            il.Emit(OpCodes.Stelem_Ref);
            il.Emit(OpCodes.Callvirt, callStatic);
            il.Emit(OpCodes.Ldloc, vCls);
            il.Emit(OpCodes.Callvirt, dispose);
            il.Emit(OpCodes.Leave, ret);
            il.Append(catchStart);
            il.Emit(OpCodes.Ldstr, "PortHub: no se pudo pedir el refresco de pantalla");
            il.Emit(OpCodes.Call, debugLog);
            il.Emit(OpCodes.Ldloc, vEx);
            il.Emit(OpCodes.Call, debugLogExc);
            il.Emit(OpCodes.Leave, ret);
            il.Append(ret);
            b.ExceptionHandlers.Add(new ExceptionHandler(ExceptionHandlerType.Catch)
            {
                TryStart = tryStart, TryEnd = catchStart, HandlerStart = catchStart, HandlerEnd = ret, CatchType = excType
            });
            b.OptimizeMacros();

            if (!hasRefresh)
            {
                var opt = StageSupport.FindType(mod, "Gameplay.UI.Others.MenuLogic.OptionsWidget");
                var apply = StageSupport.FindMethod(opt, "PortHubFpsApply");
                var ins = apply.Body.Instructions;
                int idx = -1;
                for (int i = 0; i < ins.Count; i++)
                    if (ins[i].Operand is MethodReference mr && mr.DeclaringType.FullName == "UnityEngine.Application" && mr.Name == "set_targetFrameRate") idx = i;
                var arg = idx > 0 ? ins[idx - 1] : null;
                bool argIsLocal0 = arg != null && (arg.OpCode == OpCodes.Ldloc_0 ||
                    (arg.OpCode == OpCodes.Ldloc && arg.Operand is VariableDefinition vd && vd.Index == 0));
                if (idx < 1 || idx + 1 >= ins.Count || !argIsLocal0)
                    throw new Exception("PortHubFpsApply: unexpected IL around set_targetFrameRate");
                var after = ins[idx + 1];
                var al = apply.Body.GetILProcessor();
                al.InsertBefore(after, al.Create(OpCodes.Ldloc_0));
                al.InsertBefore(after, al.Create(OpCodes.Conv_R4));
                al.InsertBefore(after, al.Create(OpCodes.Call, set));
                apply.Body.OptimizeMacros();
            }
        }

        Directory.CreateDirectory(outDir);
        var output = Path.Combine(outDir, "Assembly-CSharp.dll");
        StageSupport.WriteAtomic(asm, output);
        Console.WriteLine("RefreshStage: wrote " + output);
    }
}
