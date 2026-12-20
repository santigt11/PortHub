using Mono.Cecil;
using Mono.Cecil.Cil;

namespace PortHubBlasphemous;

/** Blasphemous-specific patches to Assembly-CSharp (FPS menu, Rewired Select mapping and UI fixes), run after PortHub's generic patch. */
static class BlasphemousStage
{
    public static void Run(string[] args)
    {

if (args.Length < 1) { Console.Error.WriteLine("usage: BlasphemousPatcher <Assembly-CSharp.dll>"); return; }
var path = args[0];
var (managedDir, refsDir) = StageSupport.ResolveDirs(path);
var resolver = StageSupport.CreateResolver(managedDir, refsDir);
var asm = StageSupport.ReadAssembly(path, resolver);
var mod = asm.MainModule;
var Opt = StageSupport.FindType(mod, "Gameplay.UI.Others.MenuLogic.OptionsWidget");
var Lim = StageSupport.FindType(mod, "Framework.FrameworkCore.FpsLimiter");
if (StageSupport.AlreadyPatched(Opt.Fields.Any(f => f.Name == "portHubFpsLimit"), "BlasphemousStage")) return;

AssemblyDefinition LoadAsm(string name) => StageSupport.LoadReference(managedDir, refsDir, resolver, name);
TypeDefinition Td(AssemblyDefinition a, string full) =>
    a.MainModule.GetType(full) ?? a.MainModule.GetTypes().FirstOrDefault(t => t.FullName == full) ?? throw new Exception("type not found: " + full + " in " + a.Name);
using var coreAsm = LoadAsm("UnityEngine.CoreModule.dll");
using var uiAsm = LoadAsm("UnityEngine.UI.dll");
using var firstAsm = LoadAsm("Assembly-CSharp-firstpass.dll");

TypeReference CoreType(string full) => mod.ImportReference(Td(coreAsm, full));
TypeReference UiType(string full) => mod.ImportReference(Td(uiAsm, full));
MethodReference MethodFrom(AssemblyDefinition a, string typeFull, string name, Func<MethodDefinition, bool>? pred = null)
{
    var td = Td(a, typeFull);
    var md = td.Methods.FirstOrDefault(m => m.Name == name && (pred == null || pred(m)))
        ?? throw new Exception($"method not found: {typeFull}::{name}");
    return mod.ImportReference(md);
}
MethodReference CoreM(string typeFull, string name, Func<MethodDefinition, bool>? pred = null) => MethodFrom(coreAsm, typeFull, name, pred);
MethodReference UiM(string typeFull, string name, Func<MethodDefinition, bool>? pred = null) => MethodFrom(uiAsm, typeFull, name, pred);

TypeDefinition CorlibTd(string ns, string n)
{
    var tr = new TypeReference(ns, n, mod, mod.TypeSystem.CoreLibrary);
    return tr.Resolve() ?? throw new Exception($"cannot resolve {ns}.{n}");
}
MethodReference CorlibM(string ns, string n, string name, Func<MethodDefinition, bool>? pred = null)
{
    var td = CorlibTd(ns, n);
    var md = td.Methods.FirstOrDefault(m => m.Name == name && (pred == null || pred(m)))
        ?? throw new Exception($"method not found: {ns}.{n}::{name}");
    return mod.ImportReference(md);
}

var intType = mod.TypeSystem.Int32;
var stringType = mod.TypeSystem.String;
var boolType = mod.TypeSystem.Boolean;
var voidType = mod.TypeSystem.Void;
var objectToString = mod.ImportReference(CorlibTd("System", "Object").Methods.First(m => m.Name == "ToString" && m.Parameters.Count == 0));
var intTryParse = CorlibM("System", "Int32", "TryParse", m => m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.String" && m.Parameters[1].ParameterType is ByReferenceType b && b.ElementType.FullName == "System.Int32");
var stringTrim = CorlibM("System", "String", "Trim", m => m.Parameters.Count == 0);
var fileExists = CorlibM("System.IO", "File", "Exists", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String");
var fileRead = CorlibM("System.IO", "File", "ReadAllText", m => m.Parameters.Count == 1);
var fileWrite = CorlibM("System.IO", "File", "WriteAllText", m => m.Parameters.Count == 2);
var getTypeFromHandle = CorlibM("System", "Type", "GetTypeFromHandle", m => m.Parameters.Count == 1);

var goType = CoreType("UnityEngine.GameObject");
var componentType = CoreType("UnityEngine.Component");
var behaviourType = CoreType("UnityEngine.Behaviour");
var transformType = CoreType("UnityEngine.Transform");
var rectTransformType = CoreType("UnityEngine.RectTransform");
var vector2Type = CoreType("UnityEngine.Vector2");
var objectType = CoreType("UnityEngine.Object");
var resolutionType = CoreType("UnityEngine.Resolution");
var unityActionType = CoreType("UnityEngine.Events.UnityAction");
var textType = UiType("UnityEngine.UI.Text");
var navigationType = UiType("UnityEngine.UI.Navigation");
var localizeType = mod.ImportReference(Td(firstAsm, "I2.Loc.Localize"));
var eventsButtonType = mod.GetType("Gameplay.UI.Others.Buttons.EventsButton") ?? throw new Exception("EventsButton not found");
var vector2Y = mod.ImportReference(Td(coreAsm, "UnityEngine.Vector2").Fields.First(f => f.Name == "y"));

var goGetComponentInChildrenType = CoreM("UnityEngine.GameObject", "GetComponentInChildren", m => m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.Type" && m.Parameters[1].ParameterType.FullName == "System.Boolean");
var goSetActive = CoreM("UnityEngine.GameObject", "SetActive", m => m.Parameters.Count == 1);
var goGetActiveSelf = CoreM("UnityEngine.GameObject", "get_activeSelf", m => m.Parameters.Count == 0);
var goGetTransform = CoreM("UnityEngine.GameObject", "get_transform", m => m.Parameters.Count == 0);
var compGetTransform = CoreM("UnityEngine.Component", "get_transform", m => m.Parameters.Count == 0);
var compGetGameObject = CoreM("UnityEngine.Component", "get_gameObject", m => m.Parameters.Count == 0);
var compGetComponentType = CoreM("UnityEngine.Component", "GetComponent", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.Type");
var compGetComponentInParentType = CoreM("UnityEngine.Component", "GetComponentInParent", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.Type");
var behaviourSetEnabled = CoreM("UnityEngine.Behaviour", "set_enabled", m => m.Parameters.Count == 1);
var transformGetParent = CoreM("UnityEngine.Transform", "get_parent", m => m.Parameters.Count == 0);
var transformSetAsLastSibling = CoreM("UnityEngine.Transform", "SetAsLastSibling", m => m.Parameters.Count == 0);
var transformFind = CoreM("UnityEngine.Transform", "Find", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String");
var objectInstantiate = CoreM("UnityEngine.Object", "Instantiate", m => m.IsStatic && m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "UnityEngine.Object" && m.Parameters[1].ParameterType.FullName == "UnityEngine.Transform");
var rectGetAnchored = CoreM("UnityEngine.RectTransform", "get_anchoredPosition", m => m.Parameters.Count == 0);
var rectSetAnchored = CoreM("UnityEngine.RectTransform", "set_anchoredPosition", m => m.Parameters.Count == 1);
var screenGetCurrentResolution = CoreM("UnityEngine.Screen", "get_currentResolution", m => m.Parameters.Count == 0);
var resolutionGetRefreshRate = CoreM("UnityEngine.Resolution", "get_refreshRate", m => m.Parameters.Count == 0);
var screenSetOrientation = CoreM("UnityEngine.Screen", "set_orientation", m => m.Parameters.Count == 1);
var appSetTargetFrameRate = CoreM("UnityEngine.Application", "set_targetFrameRate", m => m.Parameters.Count == 1);
var unityActionCtor = CoreM("UnityEngine.Events.UnityAction", ".ctor", m => m.Parameters.Count == 2);
var removeAllListeners = CoreM("UnityEngine.Events.UnityEventBase", "RemoveAllListeners", m => m.Parameters.Count == 0);
var addListener = CoreM("UnityEngine.Events.UnityEvent", "AddListener", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "UnityEngine.Events.UnityAction");
var textSetText = UiM("UnityEngine.UI.Text", "set_text", m => m.Parameters.Count == 1);
var selectableGetNav = UiM("UnityEngine.UI.Selectable", "get_navigation", m => m.Parameters.Count == 0);
var selectableSetNav = UiM("UnityEngine.UI.Selectable", "set_navigation", m => m.Parameters.Count == 1);
var navSetUp = UiM("UnityEngine.UI.Navigation", "set_selectOnUp", m => m.Parameters.Count == 1);
var navSetDown = UiM("UnityEngine.UI.Navigation", "set_selectOnDown", m => m.Parameters.Count == 1);

var videoField = Opt.Fields.First(f => f.Name == "videoElements");
var optionLastVideo = Opt.Fields.First(f => f.Name == "optionLastVideoSelected");
var resolutionButtonField = Opt.Fields.First(f => f.Name == "resolutionButton");
var resolutionModeButtonField = Opt.Fields.First(f => f.Name == "resolutionModeButton");
var vsyncButtonField = Opt.Fields.First(f => f.Name == "vsyncButton");
var dictType = (GenericInstanceType)videoField.FieldType;
var videoEnumType = dictType.GenericArguments[0];
MethodReference FindDictRef(string name, int paramCount)
{
    foreach (var t in mod.GetTypes())
        foreach (var m in t.Methods)
            if (m.HasBody)
                foreach (var i in m.Body.Instructions)
                    if (i.Operand is MethodReference r && r.Name == name && r.Parameters.Count == paramCount &&
                        r.DeclaringType is GenericInstanceType g && g.FullName == dictType.FullName)
                        return r;
    throw new Exception("dictionary method reference not found: " + name);
}
// Reuse the compiler-emitted MemberRefs: their parameters/return use generic placeholders (!0/!1),
// which Mono requires for methods on a generic type instance.
var dictGetItem = FindDictRef("get_Item", 1);
var dictContainsKey = FindDictRef("ContainsKey", 1);
var dictAdd = new MethodReference("Add", voidType, dictType) { HasThis = true };
dictAdd.Parameters.Add(new ParameterDefinition(dictGetItem.Parameters[0].ParameterType));
dictAdd.Parameters.Add(new ParameterDefinition(dictGetItem.ReturnType));

var getOnSelected = eventsButtonType.Methods.First(m => m.Name == "get_onSelected" && m.Parameters.Count == 0);
var getOnClick = eventsButtonType.Methods.First(m => m.Name == "get_onClick" && m.Parameters.Count == 0);
var optionOnSelect = Opt.Methods.First(m => m.Name == "Option_OnSelect" && m.Parameters.Count == 1);
var optionSelectVideo = Opt.Methods.First(m => m.Name == "Option_SelectVideo" && m.Parameters.Count == 1);
var optionAcceptVideo = Opt.Methods.First(m => m.Name == "Option_AcceptVideoOptions" && m.Parameters.Count == 0);
var showVideoValues = Opt.Methods.First(m => m.Name == "ShowVideoValues" && m.Parameters.Count == 0);
var getPath = Opt.Methods.First(m => m.Name == "GetPathOptionsSettings" && m.IsStatic && m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String");

// KeepFocus.allowedObjects controls which row buttons may keep UI focus; add a helper to allow our cloned row.
var keepFocusType = mod.GetType("Gameplay.UI.Others.KeepFocus") ?? throw new Exception("KeepFocus not found");
var keepFocusAllowedField = keepFocusType.Fields.First(f => f.Name == "allowedObjects");
MethodReference FindListGoMethod(string name)
{
    foreach (var km in keepFocusType.Methods)
        if (km.HasBody)
            foreach (var ki in km.Body.Instructions)
                if (ki.Operand is MethodReference kr && kr.Name == name && kr.Parameters.Count == 1 &&
                    kr.DeclaringType.FullName == "System.Collections.Generic.List`1<UnityEngine.GameObject>")
                    return kr;
    // fall back: construct using generic placeholders from the list type definition
    var listType = (GenericInstanceType)keepFocusAllowedField.FieldType;
    var def = listType.Resolve();
    var placeholders = listType.ElementType.GenericParameters.Count > 0 ? listType.ElementType.GenericParameters : def.GenericParameters;
    var mr = new MethodReference(name, name == "Contains" ? boolType : voidType, listType) { HasThis = true };
    mr.Parameters.Add(new ParameterDefinition(placeholders[0]));
    return mr;
}
var keepFocusListContains = FindListGoMethod("Contains");
var keepFocusListAdd = FindListGoMethod("Add");
var keepFocusAllowM = new MethodDefinition("PortHubAllow", MethodAttributes.Public | MethodAttributes.HideBySig, voidType);
keepFocusAllowM.Parameters.Add(new ParameterDefinition("go", ParameterAttributes.None, goType));
keepFocusType.Methods.Add(keepFocusAllowM);
{
    var il = keepFocusAllowM.Body.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, keepFocusAllowedField); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Callvirt, keepFocusListContains); il.Emit(OpCodes.Brtrue, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, keepFocusAllowedField); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Callvirt, keepFocusListAdd);
    il.Append(ret);
}

void AddStaticCtorInit(TypeDefinition t, FieldDefinition f, int value)
{
    var cctor = t.Methods.FirstOrDefault(m => m.Name == ".cctor");
    if (cctor == null)
    {
        cctor = new MethodDefinition(".cctor", MethodAttributes.Private | MethodAttributes.Static | MethodAttributes.HideBySig | MethodAttributes.SpecialName | MethodAttributes.RTSpecialName, voidType);
        t.Methods.Add(cctor);
    }
    var il = cctor.Body.GetILProcessor();
    var first = cctor.Body.Instructions.FirstOrDefault();
    var seq = new[] { il.Create(OpCodes.Ldc_I4, value), il.Create(OpCodes.Stsfld, f) };
    if (first != null) { foreach (var x in seq) il.InsertBefore(first, x); }
    else { foreach (var x in seq) il.Append(x); il.Append(il.Create(OpCodes.Ret)); }
}

// ---------------------------------------------------------------- fields
var optFps = new FieldDefinition("portHubFpsLimit", FieldAttributes.Private | FieldAttributes.Static, intType);
Opt.Fields.Add(optFps);
AddStaticCtorInit(Opt, optFps, 60);
var limTarget = new FieldDefinition("PortHubTargetFps", FieldAttributes.Public | FieldAttributes.Static, intType);
Lim.Fields.Add(limTarget);
AddStaticCtorInit(Lim, limTarget, 60);
var fpsLabelRow = new FieldDefinition("portHubFpsLabelRow", FieldAttributes.Private, goType);
var fpsDataRow = new FieldDefinition("portHubFpsDataRow", FieldAttributes.Private, goType);
var fpsButton = new FieldDefinition("portHubFpsButton", FieldAttributes.Private, eventsButtonType);
var fpsOwner = new FieldDefinition("portHubFpsOwner", FieldAttributes.Private | FieldAttributes.Static, Opt);
Opt.Fields.Add(fpsLabelRow); Opt.Fields.Add(fpsDataRow); Opt.Fields.Add(fpsButton); Opt.Fields.Add(fpsOwner);

MethodDefinition NewStatic(string name, TypeReference ret)
{
    var m = new MethodDefinition(name, MethodAttributes.Private | MethodAttributes.Static | MethodAttributes.HideBySig, ret);
    Opt.Methods.Add(m);
    return m;
}
MethodDefinition NewInstance(string name, TypeReference ret)
{
    var m = new MethodDefinition(name, MethodAttributes.Private | MethodAttributes.HideBySig, ret);
    Opt.Methods.Add(m);
    return m;
}

// ---------------------------------------------------------------- PortHubFpsDisplay
var displayM = NewStatic("PortHubFpsDisplay", stringType);
{
    var il = displayM.Body.GetILProcessor();
    var num = Instruction.Create(OpCodes.Ldsfld, optFps);
    il.Emit(OpCodes.Ldsfld, optFps);
    il.Emit(OpCodes.Brtrue, num);
    il.Emit(OpCodes.Ldstr, "Auto");
    il.Emit(OpCodes.Ret);
    il.Append(num);
    il.Emit(OpCodes.Box, intType);
    il.Emit(OpCodes.Callvirt, objectToString);
    il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- PortHubFpsCycle
var cycleM = NewStatic("PortHubFpsCycle", voidType);
cycleM.Parameters.Add(new ParameterDefinition("dir", ParameterAttributes.None, intType));
{
    var b = cycleM.Body; b.InitLocals = true;
    var cur = new VariableDefinition(intType); b.Variables.Add(cur);
    var res = new VariableDefinition(intType); b.Variables.Add(res);
    var il = b.GetILProcessor();
    il.Emit(OpCodes.Ldsfld, optFps); il.Emit(OpCodes.Stloc, cur);
    il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, res);
    var endLbl = Instruction.Create(OpCodes.Ldloc, res);
    var nonzero = Instruction.Create(OpCodes.Nop);
    var zeroNeg = Instruction.Create(OpCodes.Ldc_I4, 144);
    var negStart = Instruction.Create(OpCodes.Nop);

    il.Emit(OpCodes.Ldloc, cur);
    il.Emit(OpCodes.Brtrue, nonzero);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Blt, zeroNeg);
    il.Emit(OpCodes.Ldc_I4, 30); il.Emit(OpCodes.Stloc, res); il.Emit(OpCodes.Br, endLbl);
    il.Append(zeroNeg); il.Emit(OpCodes.Stloc, res); il.Emit(OpCodes.Br, endLbl);

    il.Append(nonzero);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Blt, negStart);

    void Block(int from, int to)
    {
        var next = Instruction.Create(OpCodes.Nop);
        il.Emit(OpCodes.Ldloc, cur); il.Emit(OpCodes.Ldc_I4, from); il.Emit(OpCodes.Bne_Un, next);
        il.Emit(OpCodes.Ldc_I4, to); il.Emit(OpCodes.Stloc, res); il.Emit(OpCodes.Br, endLbl);
        il.Append(next);
    }
    // dir >= 0: 30->60, 60->90, 90->120, 120->144, otherwise 0
    Block(30, 60); Block(60, 90); Block(90, 120); Block(120, 144);
    il.Emit(OpCodes.Br, endLbl);
    // dir < 0: 30->0, 60->30, 90->60, 120->90, 144->120, otherwise 0
    il.Append(negStart);
    Block(30, 0); Block(60, 30); Block(90, 60); Block(120, 90); Block(144, 120);

    il.Append(endLbl);
    il.Emit(OpCodes.Stsfld, optFps);
    il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- PortHubFpsLoad
var loadM = NewStatic("PortHubFpsLoad", voidType);
{
    var b = loadM.Body; b.InitLocals = true;
    var vPath = new VariableDefinition(stringType); b.Variables.Add(vPath);
    var vText = new VariableDefinition(stringType); b.Variables.Add(vText);
    var vVal = new VariableDefinition(intType); b.Variables.Add(vVal);
    var il = b.GetILProcessor();
    var done = Instruction.Create(OpCodes.Ret);
    var setLbl = Instruction.Create(OpCodes.Ldloc, vVal);

    il.Emit(OpCodes.Ldc_I4, 60); il.Emit(OpCodes.Stsfld, optFps);
    il.Emit(OpCodes.Ldstr, "porthub_fps.txt"); il.Emit(OpCodes.Call, getPath); il.Emit(OpCodes.Stloc, vPath);
    il.Emit(OpCodes.Ldloc, vPath); il.Emit(OpCodes.Call, fileExists); il.Emit(OpCodes.Brfalse, done);
    il.Emit(OpCodes.Ldloc, vPath); il.Emit(OpCodes.Call, fileRead); il.Emit(OpCodes.Stloc, vText);
    il.Emit(OpCodes.Ldloc, vText); il.Emit(OpCodes.Callvirt, stringTrim); il.Emit(OpCodes.Stloc, vText);
    il.Emit(OpCodes.Ldloc, vText); il.Emit(OpCodes.Ldloca, vVal); il.Emit(OpCodes.Call, intTryParse); il.Emit(OpCodes.Brfalse, done);
    foreach (var ok in new[] { 0, 30, 60, 90, 120, 144 })
    {
        var next = Instruction.Create(OpCodes.Nop);
        il.Emit(OpCodes.Ldloc, vVal); il.Emit(OpCodes.Ldc_I4, ok); il.Emit(OpCodes.Beq, setLbl);
        il.Append(next);
    }
    il.Emit(OpCodes.Br, done);
    il.Append(setLbl);
    il.Emit(OpCodes.Stsfld, optFps);
    il.Append(done);
}

// ---------------------------------------------------------------- PortHubFpsSave
var saveM = NewStatic("PortHubFpsSave", voidType);
{
    var b = saveM.Body; b.InitLocals = true;
    var vPath = new VariableDefinition(stringType); b.Variables.Add(vPath);
    var vText = new VariableDefinition(stringType); b.Variables.Add(vText);
    var il = b.GetILProcessor();
    il.Emit(OpCodes.Ldstr, "porthub_fps.txt"); il.Emit(OpCodes.Call, getPath); il.Emit(OpCodes.Stloc, vPath);
    il.Emit(OpCodes.Ldsfld, optFps); il.Emit(OpCodes.Box, intType); il.Emit(OpCodes.Callvirt, objectToString); il.Emit(OpCodes.Stloc, vText);
    il.Emit(OpCodes.Ldloc, vPath); il.Emit(OpCodes.Ldloc, vText); il.Emit(OpCodes.Call, fileWrite);
    il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- PortHubFpsApply
var applyM = NewStatic("PortHubFpsApply", voidType);
{
    var b = applyM.Body; b.InitLocals = true;
    var actual = new VariableDefinition(intType); b.Variables.Add(actual);
    var res = new VariableDefinition(resolutionType); b.Variables.Add(res);
    var il = b.GetILProcessor();
    var resolved = Instruction.Create(OpCodes.Ldloc, actual);
    il.Emit(OpCodes.Ldsfld, optFps); il.Emit(OpCodes.Stloc, actual);
    il.Emit(OpCodes.Ldloc, actual); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Bgt, resolved);
    il.Emit(OpCodes.Call, screenGetCurrentResolution); il.Emit(OpCodes.Stloc, res);
    il.Emit(OpCodes.Ldloca, res); il.Emit(OpCodes.Call, resolutionGetRefreshRate); il.Emit(OpCodes.Stloc, actual);
    il.Emit(OpCodes.Ldloc, actual); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Bgt, resolved);
    il.Emit(OpCodes.Ldc_I4, 60); il.Emit(OpCodes.Stloc, actual);
    il.Append(resolved);
    il.Emit(OpCodes.Stsfld, limTarget);
    il.Emit(OpCodes.Ldloc, actual); il.Emit(OpCodes.Call, appSetTargetFrameRate);
    il.Emit(OpCodes.Ldc_I4_3); il.Emit(OpCodes.Call, screenSetOrientation);
    il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- bridge events + nav fix
var onSelM = NewStatic("PortHubFpsOnSelected", voidType);
{
    var b = onSelM.Body; b.InitLocals = true;
    var owner = new VariableDefinition(Opt); b.Variables.Add(owner);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    il.Emit(OpCodes.Ldsfld, fpsOwner); il.Emit(OpCodes.Stloc, owner);
    il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Ldfld, fpsLabelRow); il.Emit(OpCodes.Call, optionOnSelect);
    il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Ldc_I4_7); il.Emit(OpCodes.Call, optionSelectVideo);
    il.Append(ret);
}

var onClickM = NewStatic("PortHubFpsOnClick", voidType);
{
    var b = onClickM.Body; b.InitLocals = true;
    var owner = new VariableDefinition(Opt); b.Variables.Add(owner);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    il.Emit(OpCodes.Ldsfld, fpsOwner); il.Emit(OpCodes.Stloc, owner);
    il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldloc, owner); il.Emit(OpCodes.Call, optionAcceptVideo);
    il.Append(ret);
}

var navFixM = NewInstance("PortHubFixFpsNav", voidType);
{
    var b = navFixM.Body; b.InitLocals = true;
    var prev = new VariableDefinition(eventsButtonType); b.Variables.Add(prev);
    var nav = new VariableDefinition(navigationType); b.Variables.Add(nav);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    var chooseRes = Instruction.Create(OpCodes.Nop);
    var selected = Instruction.Create(OpCodes.Nop);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, fpsButton); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionModeButtonField); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, vsyncButtonField); il.Emit(OpCodes.Brfalse, ret);

    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Ldc_I4_5); il.Emit(OpCodes.Callvirt, dictGetItem); il.Emit(OpCodes.Callvirt, goGetActiveSelf); il.Emit(OpCodes.Brfalse, chooseRes);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionModeButtonField); il.Emit(OpCodes.Stloc, prev); il.Emit(OpCodes.Br, selected);
    il.Append(chooseRes);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Stloc, prev);
    il.Append(selected);

    // prev.selectOnDown = fps
    il.Emit(OpCodes.Ldloc, prev); il.Emit(OpCodes.Callvirt, selectableGetNav); il.Emit(OpCodes.Stloc, nav);
    il.Emit(OpCodes.Ldloca, nav); il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, fpsButton); il.Emit(OpCodes.Call, navSetDown);
    il.Emit(OpCodes.Ldloc, prev); il.Emit(OpCodes.Ldloc, nav); il.Emit(OpCodes.Callvirt, selectableSetNav);

    // fps.selectOnUp = prev; fps.selectOnDown = null (stop at the bottom row)
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, fpsButton); il.Emit(OpCodes.Callvirt, selectableGetNav); il.Emit(OpCodes.Stloc, nav);
    il.Emit(OpCodes.Ldloca, nav); il.Emit(OpCodes.Ldloc, prev); il.Emit(OpCodes.Call, navSetUp);
    il.Emit(OpCodes.Ldloca, nav); il.Emit(OpCodes.Ldnull); il.Emit(OpCodes.Call, navSetDown);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, fpsButton); il.Emit(OpCodes.Ldloc, nav); il.Emit(OpCodes.Callvirt, selectableSetNav);

    // vsync.selectOnUp = null (stop at the top row)
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, vsyncButtonField); il.Emit(OpCodes.Callvirt, selectableGetNav); il.Emit(OpCodes.Stloc, nav);
    il.Emit(OpCodes.Ldloca, nav); il.Emit(OpCodes.Ldnull); il.Emit(OpCodes.Call, navSetUp);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, vsyncButtonField); il.Emit(OpCodes.Ldloc, nav); il.Emit(OpCodes.Callvirt, selectableSetNav);
    il.Append(ret);
}

// Map the Android Select button (Unity JoystickButton11) to Rewired's Pause (map) and UI_Back actions.
MethodReference rwGetButtonDown = null;
foreach (var t in mod.GetTypes())
{
    foreach (var m in t.Methods)
    {
        if (!m.HasBody) continue;
        foreach (var i in m.Body.Instructions)
            if (i.Operand is MethodReference r && r.DeclaringType.FullName == "Rewired.Player" && r.Name == "GetButtonDown" &&
                r.Parameters.Count == 1 && r.Parameters[0].ParameterType.FullName == "System.Int32")
            { rwGetButtonDown = r; break; }
        if (rwGetButtonDown != null) break;
    }
    if (rwGetButtonDown != null) break;
}
if (rwGetButtonDown == null) throw new Exception("Rewired.Player.GetButtonDown(int) not found");
var shimsType = mod.GetType("PortHubShims") ?? throw new Exception("PortHubShims not found");
var inputGetKeyDown = CoreM("UnityEngine.Input", "GetKeyDown", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "UnityEngine.KeyCode");
var rwHelper = new MethodDefinition("RewiredGetButtonDown", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, boolType);
rwHelper.Parameters.Add(new ParameterDefinition("player", ParameterAttributes.None, rwGetButtonDown.DeclaringType));
rwHelper.Parameters.Add(new ParameterDefinition("action", ParameterAttributes.None, intType));
shimsType.Methods.Add(rwHelper);
{
    var il = rwHelper.Body.GetILProcessor();
    var falseLbl = Instruction.Create(OpCodes.Ldc_I4_0);
    var trueLbl = Instruction.Create(OpCodes.Ldc_I4_1);
    var checkSel = Instruction.Create(OpCodes.Nop);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Brfalse, falseLbl);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Callvirt, rwGetButtonDown); il.Emit(OpCodes.Brtrue, trueLbl);
    il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Ldc_I4, 10); il.Emit(OpCodes.Beq, checkSel);
    il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Ldc_I4, 51); il.Emit(OpCodes.Bne_Un, falseLbl);
    il.Append(checkSel);
    il.Emit(OpCodes.Ldc_I4, 330 + 11); il.Emit(OpCodes.Call, inputGetKeyDown); il.Emit(OpCodes.Brtrue, trueLbl);
    il.Append(falseLbl); il.Emit(OpCodes.Ret);
    il.Append(trueLbl); il.Emit(OpCodes.Ret);
}
int selectMapCalls = 0;
foreach (var t in mod.GetTypes())
{
    foreach (var m in t.Methods)
    {
        if (!m.HasBody) continue;
        var ins = m.Body.Instructions;
        for (int i = 0; i < ins.Count; i++)
        {
            if (ins[i].Operand is MethodReference r && r.FullName == rwGetButtonDown.FullName && (ins[i].OpCode == OpCodes.Callvirt || ins[i].OpCode == OpCodes.Call))
            {
                int action = -1;
                for (int j = i - 1; j >= 0 && j >= i - 5; j--)
                {
                    if (ins[j].OpCode == OpCodes.Ldc_I4_S && ins[j].Operand is sbyte sb) { action = sb; break; }
                    if (ins[j].OpCode == OpCodes.Ldc_I4 && ins[j].Operand is int iv) { action = iv; break; }
                }
                if (action == 10 || action == 51)
                {
                    ins[i].OpCode = OpCodes.Call;
                    ins[i].Operand = rwHelper;
                    selectMapCalls++;
                }
            }
        }
    }
}
Console.WriteLine("mapped Select to Rewired actions at " + selectMapCalls + " callsites");

// ---------------------------------------------------------------- PortHubSetupFpsRow
var setupM = NewInstance("PortHubSetupFpsRow", voidType);
{
    var b = setupM.Body; b.InitLocals = true;
    var lLabel = new VariableDefinition(goType); b.Variables.Add(lLabel);
    var lData = new VariableDefinition(goType); b.Variables.Add(lData);
    var lBtn = new VariableDefinition(eventsButtonType); b.Variables.Add(lBtn);
    var lSelParent = new VariableDefinition(transformType); b.Variables.Add(lSelParent);
    var lSrc = new VariableDefinition(goType); b.Variables.Add(lSrc);
    var lRect = new VariableDefinition(rectTransformType); b.Variables.Add(lRect);
    var lResModeRect = new VariableDefinition(rectTransformType); b.Variables.Add(lResModeRect);
    var lPos = new VariableDefinition(vector2Type); b.Variables.Add(lPos);
    var lNewY = new VariableDefinition(mod.TypeSystem.Single); b.Variables.Add(lNewY);
    var lText = new VariableDefinition(textType); b.Variables.Add(lText);
    var lComp = new VariableDefinition(componentType); b.Variables.Add(lComp);
    var lBeh = new VariableDefinition(behaviourType); b.Variables.Add(lBeh);
    var lTmpTr = new VariableDefinition(transformType); b.Variables.Add(lTmpTr);
    var lKeepFocus = new VariableDefinition(keepFocusType); b.Variables.Add(lKeepFocus);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    var setupGo = Instruction.Create(OpCodes.Nop);
    var afterLabelText = Instruction.Create(OpCodes.Nop);
    var setLabelText = Instruction.Create(OpCodes.Ldloc, lText);
    var afterDataText = Instruction.Create(OpCodes.Nop);
    var setDataText = Instruction.Create(OpCodes.Ldloc, lText);
    var afterHideSel = Instruction.Create(OpCodes.Nop);

    // already set up?
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, fpsButton); il.Emit(OpCodes.Brfalse, setupGo);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Stsfld, fpsOwner);
    il.Emit(OpCodes.Br, ret);

    il.Append(setupGo);
    // guards
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionModeButtonField); il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Ldc_I4_3); il.Emit(OpCodes.Callvirt, dictContainsKey); il.Emit(OpCodes.Brfalse, ret);

    // clone label row
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Callvirt, compGetTransform); il.Emit(OpCodes.Callvirt, transformGetParent); il.Emit(OpCodes.Callvirt, compGetGameObject); il.Emit(OpCodes.Stloc, lSrc);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Callvirt, compGetTransform); il.Emit(OpCodes.Callvirt, transformGetParent); il.Emit(OpCodes.Callvirt, transformGetParent); il.Emit(OpCodes.Stloc, lSelParent);
    il.Emit(OpCodes.Ldloc, lSrc); il.Emit(OpCodes.Ldloc, lSelParent); il.Emit(OpCodes.Call, objectInstantiate); il.Emit(OpCodes.Castclass, goType); il.Emit(OpCodes.Stloc, lLabel);
    il.Emit(OpCodes.Ldloc, lLabel); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Callvirt, transformSetAsLastSibling);

    // label position below ResolutionMode row
    il.Emit(OpCodes.Ldloc, lLabel); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Castclass, rectTransformType); il.Emit(OpCodes.Stloc, lRect);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionModeButtonField); il.Emit(OpCodes.Callvirt, compGetTransform); il.Emit(OpCodes.Callvirt, transformGetParent); il.Emit(OpCodes.Castclass, rectTransformType); il.Emit(OpCodes.Stloc, lResModeRect);
    il.Emit(OpCodes.Ldloc, lResModeRect); il.Emit(OpCodes.Callvirt, rectGetAnchored); il.Emit(OpCodes.Stloc, lPos);
    il.Emit(OpCodes.Ldloca, lPos); il.Emit(OpCodes.Ldfld, vector2Y); il.Emit(OpCodes.Ldc_R4, 24.37f); il.Emit(OpCodes.Sub); il.Emit(OpCodes.Stloc, lNewY);
    il.Emit(OpCodes.Ldloc, lRect); il.Emit(OpCodes.Callvirt, rectGetAnchored); il.Emit(OpCodes.Stloc, lPos);
    il.Emit(OpCodes.Ldloca, lPos); il.Emit(OpCodes.Ldloc, lNewY); il.Emit(OpCodes.Stfld, vector2Y);
    il.Emit(OpCodes.Ldloc, lRect); il.Emit(OpCodes.Ldloc, lPos); il.Emit(OpCodes.Callvirt, rectSetAnchored);

    // label text -> "FPS", disable Localize
    il.Emit(OpCodes.Ldloc, lLabel); il.Emit(OpCodes.Ldtoken, textType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Callvirt, goGetComponentInChildrenType); il.Emit(OpCodes.Castclass, textType); il.Emit(OpCodes.Stloc, lText);
    il.Emit(OpCodes.Ldloc, lText); il.Emit(OpCodes.Brfalse, afterLabelText);
    il.Emit(OpCodes.Ldloc, lText); il.Emit(OpCodes.Ldtoken, localizeType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Callvirt, compGetComponentType); il.Emit(OpCodes.Stloc, lComp);
    il.Emit(OpCodes.Ldloc, lComp); il.Emit(OpCodes.Brfalse, setLabelText);
    il.Emit(OpCodes.Ldloc, lComp); il.Emit(OpCodes.Isinst, behaviourType); il.Emit(OpCodes.Stloc, lBeh);
    il.Emit(OpCodes.Ldloc, lBeh); il.Emit(OpCodes.Brfalse, setLabelText);
    il.Emit(OpCodes.Ldloc, lBeh); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Callvirt, behaviourSetEnabled);
    il.Append(setLabelText);
    il.Emit(OpCodes.Ldstr, "FPS"); il.Emit(OpCodes.Callvirt, textSetText);
    il.Append(afterLabelText);

    // clone data row
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Ldc_I4_3); il.Emit(OpCodes.Callvirt, dictGetItem); il.Emit(OpCodes.Stloc, lSrc);
    il.Emit(OpCodes.Ldloc, lSrc);
    il.Emit(OpCodes.Ldloc, lSrc); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Callvirt, transformGetParent);
    il.Emit(OpCodes.Call, objectInstantiate); il.Emit(OpCodes.Castclass, goType); il.Emit(OpCodes.Stloc, lData);
    il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Callvirt, transformSetAsLastSibling);

    // data position below ResolutionMode data row
    il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Castclass, rectTransformType); il.Emit(OpCodes.Stloc, lRect);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Ldc_I4_5); il.Emit(OpCodes.Callvirt, dictGetItem); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Castclass, rectTransformType); il.Emit(OpCodes.Stloc, lResModeRect);
    il.Emit(OpCodes.Ldloc, lResModeRect); il.Emit(OpCodes.Callvirt, rectGetAnchored); il.Emit(OpCodes.Stloc, lPos);
    il.Emit(OpCodes.Ldloca, lPos); il.Emit(OpCodes.Ldfld, vector2Y); il.Emit(OpCodes.Ldc_R4, 24.37f); il.Emit(OpCodes.Sub); il.Emit(OpCodes.Stloc, lNewY);
    il.Emit(OpCodes.Ldloc, lRect); il.Emit(OpCodes.Callvirt, rectGetAnchored); il.Emit(OpCodes.Stloc, lPos);
    il.Emit(OpCodes.Ldloca, lPos); il.Emit(OpCodes.Ldloc, lNewY); il.Emit(OpCodes.Stfld, vector2Y);
    il.Emit(OpCodes.Ldloc, lRect); il.Emit(OpCodes.Ldloc, lPos); il.Emit(OpCodes.Callvirt, rectSetAnchored);

    // hide cloned Selection arrows
    il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Ldstr, "Selection"); il.Emit(OpCodes.Callvirt, transformFind); il.Emit(OpCodes.Stloc, lTmpTr);
    il.Emit(OpCodes.Ldloc, lTmpTr); il.Emit(OpCodes.Brfalse, afterHideSel);
    il.Emit(OpCodes.Ldloc, lTmpTr); il.Emit(OpCodes.Callvirt, compGetGameObject); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Callvirt, goSetActive);
    il.Append(afterHideSel);

    // data text -> "60", disable Localize
    il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Ldtoken, textType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Callvirt, goGetComponentInChildrenType); il.Emit(OpCodes.Castclass, textType); il.Emit(OpCodes.Stloc, lText);
    il.Emit(OpCodes.Ldloc, lText); il.Emit(OpCodes.Brfalse, afterDataText);
    il.Emit(OpCodes.Ldloc, lText); il.Emit(OpCodes.Ldtoken, localizeType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Callvirt, compGetComponentType); il.Emit(OpCodes.Stloc, lComp);
    il.Emit(OpCodes.Ldloc, lComp); il.Emit(OpCodes.Brfalse, setDataText);
    il.Emit(OpCodes.Ldloc, lComp); il.Emit(OpCodes.Isinst, behaviourType); il.Emit(OpCodes.Stloc, lBeh);
    il.Emit(OpCodes.Ldloc, lBeh); il.Emit(OpCodes.Brfalse, setDataText);
    il.Emit(OpCodes.Ldloc, lBeh); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Callvirt, behaviourSetEnabled);
    il.Append(setDataText);
    il.Emit(OpCodes.Call, displayM); il.Emit(OpCodes.Callvirt, textSetText);
    il.Append(afterDataText);

    // register dictionary key 7
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, videoField); il.Emit(OpCodes.Ldc_I4_7); il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Callvirt, dictAdd);

    // find EventsButton
    il.Emit(OpCodes.Ldloc, lLabel); il.Emit(OpCodes.Ldtoken, eventsButtonType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Callvirt, goGetComponentInChildrenType); il.Emit(OpCodes.Castclass, eventsButtonType); il.Emit(OpCodes.Stloc, lBtn);
    il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Brfalse, ret);

    // register the cloned button in KeepFocus.allowedObjects so KeepFocus does not bounce focus back
    var afterKeepFocus = Instruction.Create(OpCodes.Nop);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldfld, resolutionButtonField); il.Emit(OpCodes.Ldtoken, keepFocusType); il.Emit(OpCodes.Call, getTypeFromHandle); il.Emit(OpCodes.Callvirt, compGetComponentInParentType); il.Emit(OpCodes.Castclass, keepFocusType); il.Emit(OpCodes.Stloc, lKeepFocus);
    il.Emit(OpCodes.Ldloc, lKeepFocus); il.Emit(OpCodes.Brfalse, afterKeepFocus);
    il.Emit(OpCodes.Ldloc, lKeepFocus); il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Callvirt, compGetGameObject); il.Emit(OpCodes.Callvirt, keepFocusAllowM);
    il.Append(afterKeepFocus);

    // btn.onSelected.RemoveAllListeners(); btn.onSelected.AddListener(new UnityAction(null, ldftn PortHubFpsOnSelected));
    il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Callvirt, getOnSelected); il.Emit(OpCodes.Callvirt, removeAllListeners);
    il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Callvirt, getOnSelected);
    il.Emit(OpCodes.Ldnull); il.Emit(OpCodes.Ldftn, onSelM); il.Emit(OpCodes.Newobj, unityActionCtor); il.Emit(OpCodes.Callvirt, addListener);

    // btn.onClick.RemoveAllListeners(); btn.onClick.AddListener(new UnityAction(null, ldftn PortHubFpsOnClick));
    il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Callvirt, getOnClick); il.Emit(OpCodes.Callvirt, removeAllListeners);
    il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Callvirt, getOnClick);
    il.Emit(OpCodes.Ldnull); il.Emit(OpCodes.Ldftn, onClickM); il.Emit(OpCodes.Newobj, unityActionCtor); il.Emit(OpCodes.Callvirt, addListener);

    // store fields
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, lLabel); il.Emit(OpCodes.Stfld, fpsLabelRow);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, lData); il.Emit(OpCodes.Stfld, fpsDataRow);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, lBtn); il.Emit(OpCodes.Stfld, fpsButton);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Stsfld, fpsOwner);
    il.Append(ret);
}

// ---------------------------------------------------------------- hooks
void InsertCallsAtStart(MethodDefinition m, params MethodReference[] calls)
{
    var il = m.Body.GetILProcessor();
    var first = m.Body.Instructions[0];
    var seq = calls.Select(c => il.Create(OpCodes.Call, c)).ToArray();
    foreach (var x in seq) il.InsertBefore(first, x);
    foreach (var ins in m.Body.Instructions)
        if (ins.Operand is Instruction t && t == first) ins.Operand = seq[0];
}
void InsertCallsBeforeRets(MethodDefinition m, params MethodReference[] calls)
{
    var il = m.Body.GetILProcessor();
    foreach (var r in m.Body.Instructions.Where(i => i.OpCode == OpCodes.Ret).ToList())
    {
        var seq = calls.Select(c => il.Create(OpCodes.Call, c)).ToArray();
        foreach (var x in seq) il.InsertBefore(r, x);
        // Las ramas que iban directas al ret también deben ejecutar los hooks.
        foreach (var ins in m.Body.Instructions)
            if (ins.Operand is Instruction target && target == r) ins.Operand = seq[0];
    }
}

var onShowM = Opt.Methods.First(m => m.Name == "OnShow");
{
    var il = onShowM.Body.GetILProcessor();
    var first = onShowM.Body.Instructions[0];
    var call = il.Create(OpCodes.Ldarg_0);
    var call2 = il.Create(OpCodes.Call, setupM);
    il.InsertBefore(first, call); il.InsertBefore(first, call2);
    Console.WriteLine("patched OnShow");
}
InsertCallsAtStart(Opt.Methods.First(m => m.Name == "ReadOptionsFromFile"), loadM, applyM); Console.WriteLine("patched ReadOptionsFromFile");
InsertCallsAtStart(Opt.Methods.First(m => m.Name == "GetCurrentVideoSettings"), loadM, applyM); Console.WriteLine("patched GetCurrentVideoSettings");
InsertCallsBeforeRets(Opt.Methods.First(m => m.Name == "Option_AcceptVideoOptions"), applyM, saveM); Console.WriteLine("patched Option_AcceptVideoOptions");

// UpdateInputVideoOptions: option 7 handled before switch (right=false -> +1, left=true -> -1)
{
    var m = Opt.Methods.First(x => x.Name == "UpdateInputVideoOptions");
    var il = m.Body.GetILProcessor();
    var first = m.Body.Instructions[0];
    var leftLbl = Instruction.Create(OpCodes.Ldc_I4_M1);
    var callLbl = Instruction.Create(OpCodes.Call, cycleM);
    var seq = new List<Instruction>
    {
        il.Create(OpCodes.Ldarg_0),
        il.Create(OpCodes.Ldfld, optionLastVideo),
        il.Create(OpCodes.Ldc_I4_7),
        il.Create(OpCodes.Bne_Un, first),
        il.Create(OpCodes.Ldarg_1),
        il.Create(OpCodes.Brtrue, leftLbl),
        il.Create(OpCodes.Ldc_I4_1),
        Instruction.Create(OpCodes.Br, callLbl),
        leftLbl,
        callLbl,
        il.Create(OpCodes.Ldarg_0),
        il.Create(OpCodes.Call, showVideoValues),
        il.Create(OpCodes.Ret),
    };
    foreach (var x in seq) il.InsertBefore(first, x);
    Console.WriteLine("patched UpdateInputVideoOptions");
}

    // ShowVideoValues: set videoElements[7] text + relink navigation before return
{
    var m = showVideoValues;
    var il = m.Body.GetILProcessor();
    var ret = m.Body.Instructions.First(i => i.OpCode == OpCodes.Ret);
    var skipText = Instruction.Create(OpCodes.Ldarg_0);
    var seq = new List<Instruction>
    {
        il.Create(OpCodes.Ldarg_0),
        il.Create(OpCodes.Ldfld, videoField),
        il.Create(OpCodes.Ldc_I4_7),
        il.Create(OpCodes.Callvirt, dictContainsKey),
        il.Create(OpCodes.Brfalse, skipText),
        il.Create(OpCodes.Ldarg_0),
        il.Create(OpCodes.Ldfld, videoField),
        il.Create(OpCodes.Ldc_I4_7),
        il.Create(OpCodes.Callvirt, dictGetItem),
        il.Create(OpCodes.Ldtoken, textType),
        il.Create(OpCodes.Call, getTypeFromHandle),
        il.Create(OpCodes.Ldc_I4_1),
        il.Create(OpCodes.Callvirt, goGetComponentInChildrenType),
        il.Create(OpCodes.Castclass, textType),
        il.Create(OpCodes.Call, displayM),
        il.Create(OpCodes.Callvirt, textSetText),
        skipText,
        il.Create(OpCodes.Call, navFixM),
        il.Create(OpCodes.Ret),
    };
    // redirect any branches that went to original ret
    foreach (var ins in m.Body.Instructions)
        if (ins.Operand is Instruction t && t == ret) ins.Operand = seq[0];
    foreach (var x in seq) il.InsertBefore(ret, x);
    il.Remove(ret);
    Console.WriteLine("patched ShowVideoValues");
}

// FpsLimiter: use PortHubTargetFps; refresh field/delta in LateUpdate
{
    foreach (var nm in new[] { "Start", "Update" })
    {
        var m = Lim.Methods.First(x => x.Name == nm);
        int n = 0;
        foreach (var ins in m.Body.Instructions)
        {
            if ((ins.OpCode == OpCodes.Ldc_I4_S && ins.Operand is sbyte sb && sb == 60) ||
                (ins.OpCode == OpCodes.Ldc_I4 && ins.Operand is int iv && iv == 60))
            {
                ins.OpCode = OpCodes.Ldsfld; ins.Operand = limTarget; n++;
            }
        }
        Console.WriteLine($"FpsLimiter.{nm}: replaced {n} fps constants");
    }
    var late = Lim.Methods.First(x => x.Name == "LateUpdate");
    var callForce = late.Body.Instructions.First(i => i.Operand is MethodReference r && r.Name == "ForceDeltaTimeDelay");
    int ci = late.Body.Instructions.IndexOf(callForce);
    var argThis = late.Body.Instructions[ci - 1];
    if (argThis.OpCode != OpCodes.Ldarg_0) throw new Exception("LateUpdate unexpected before ForceDeltaTimeDelay");
    var targetFpsField = Lim.Fields.First(f => f.Name == "TargetFrameRate");
    var updateDelta = Lim.Methods.First(m => m.Name == "UpdateTargetDeltaTime");
    var lil = late.Body.GetILProcessor();
    var ins0 = lil.Create(OpCodes.Ldarg_0);
    var ins1 = lil.Create(OpCodes.Ldsfld, limTarget);
    var ins2 = lil.Create(OpCodes.Stfld, targetFpsField);
    var ins3 = lil.Create(OpCodes.Ldarg_0);
    var ins4 = lil.Create(OpCodes.Call, updateDelta);
    lil.InsertBefore(argThis, ins0);
    lil.InsertBefore(argThis, ins1);
    lil.InsertBefore(argThis, ins2);
    lil.InsertBefore(argThis, ins3);
    lil.InsertBefore(argThis, ins4);
    foreach (var bi in late.Body.Instructions)
        if (bi.Operand is Instruction t && t == argThis) bi.Operand = ins0;
    Console.WriteLine("patched FpsLimiter LateUpdate");
}

// LevelManager.GetPlatformName: los datos convertidos conservan las escenas Preload_Linux/Windows/OSX del build de
// escritorio, no Preload_Android; LevelScene.Load busca "Preload_" + GetPlatformName(). Devolver "Linux" hace que
// cargue Preload_Linux (como en el port antiguo) y evita que "Nuevo juego" se quede cargando en negro.
{
    var lm = mod.GetType("Framework.Managers.LevelManager") ?? throw new Exception("LevelManager not found");
    var m = lm.Methods.FirstOrDefault(x => x.Name == "GetPlatformName" && x.HasBody) ?? throw new Exception("LevelManager.GetPlatformName not found");
    m.Body.Instructions.Clear(); m.Body.ExceptionHandlers.Clear(); m.Body.Variables.Clear();
    var il = m.Body.GetILProcessor();
    il.Emit(OpCodes.Ldstr, "Linux"); il.Emit(OpCodes.Ret);
    Console.WriteLine("patched LevelManager.GetPlatformName -> Linux");
}

// Bloqueo de orientación desde el splash (Team17): Unity 2017 permite girar a vertical hasta que el juego fija
// Screen.orientation; PortHubFpsApply se ejecuta después (al leer opciones), así que se fija LandscapeLeft en
// BlasphemousSplashScreen.Awake antes de preparar el VideoPlayer del logo.
{
    var splash = StageSupport.FindType(mod, "BlasphemousSplashScreen");
    var awake = StageSupport.FindMethod(splash, "Awake", m => m.HasBody);
    var il = awake.Body.GetILProcessor();
    var first = awake.Body.Instructions[0];
    var seq = new[]
    {
        il.Create(OpCodes.Ldc_I4_3),
        il.Create(OpCodes.Call, screenSetOrientation),
    };
    foreach (var x in seq) il.InsertBefore(first, x);
    foreach (var ins in awake.Body.Instructions)
        if (ins.Operand is Instruction t && t == first) ins.Operand = seq[0];
    Console.WriteLine("patched BlasphemousSplashScreen.Awake: Screen.orientation = LandscapeLeft");
}

// VersionNumber.Start() muestra "v. " + Application.version; en Android Application.version es el versionName del
// APK de plantilla ("1.0"), no la versión de los datos del juego. Se muestra la versión real de estos datos:
// 4.0.67 - DLC3 (capítulo final Wounds of Eventide), igual que en el build de PC.
{
    var versionNumber = StageSupport.FindType(mod, "VersionNumber");
    var start = StageSupport.FindMethod(versionNumber, "Start", m => m.HasBody);
    if (start.Body.Instructions.Any(i => i.OpCode == OpCodes.Ldstr && (i.Operand as string) == "4.0.67 - DLC3"))
    {
        Console.WriteLine("VersionNumber.Start: already shows 4.0.67 - DLC3, skipping");
    }
    else
    {
        var versionCall = start.Body.Instructions.FirstOrDefault(i => i.Operand is MethodReference r &&
            r.DeclaringType.FullName == "UnityEngine.Application" && r.Name == "get_version")
            ?? throw new Exception("VersionNumber.Start: Application.get_version not found");
        versionCall.OpCode = OpCodes.Ldstr;
        versionCall.Operand = "4.0.67 - DLC3";
        Console.WriteLine("patched VersionNumber.Start -> 4.0.67 - DLC3");
    }
}

Console.WriteLine("Writing " + path);
StageSupport.WriteAtomic(asm, path);

    }
}
