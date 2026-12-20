using Mono.Cecil;
using Mono.Cecil.Cil;

namespace PortHubBlasphemous;

/**
 * Integra en Assembly-CSharp la lógica del mod "Blasphemous Ultrawide and Wider" de Rose (v2.2)
 * sin necesitar BepInEx en Android:
 *  - ScreenManager.FitScreenCamera (postfix): si la pantalla es más ancha que 16:9, recrea la
 *    RenderTexture de la cámara principal con el tamaño actual de pantalla y ensancha el quad
 *    "GameQuad" para cubrir todo el ancho (el juego deja de tener barras laterales).
 *  - Igual que UIPatch del mod (UIspanToWidth=true): ensancha también la RenderTexture de la UI
 *    y el quad "UIQuad", de modo que menús y pantalla de carga ocupan todo el ancho.
 *  - Snake.IsRightHeadVisible / IsLeftHeadVisible: en ultrawide calcula la visibilidad de las
 *    cabezas del jefe Sierpes con el frustum 16:9 original, como hace el mod.
 * En pantallas 16:9 o más estrechas no se activa y el juego queda intacto.
 */
static class UltrawideStage
{
    const float BaseAr = 16f / 9f;
    // Margen pequeño para no activar por redondeos en pantallas exactamente 16:9.
    const float MinUltrawideAr = BaseAr + 0.01f;

    public static void Run(string[] args)
    {
if (args.Length < 1) { Console.Error.WriteLine("usage: UltrawideStage <Assembly-CSharp.dll>"); return; }
var path = args[0];
var (managedDir, refsDir) = StageSupport.ResolveDirs(path);
var resolver = StageSupport.CreateResolver(managedDir, refsDir);
var asm = StageSupport.ReadAssembly(path, resolver);
var mod = asm.MainModule;
var shims = StageSupport.FindType(mod, "PortHubShims");
if (StageSupport.AlreadyPatched(shims.Methods.Any(m => m.Name == "PortHubUltraWideFitUI"), "UltrawideStage")) return;

using var coreAsm = StageSupport.LoadReference(managedDir, refsDir, resolver, "UnityEngine.CoreModule.dll");
var coreMod = coreAsm.MainModule;
TypeDefinition CoreTd(string full) => StageSupport.FindType(coreMod, full);
MethodReference CoreM(string typeFull, string name, Func<MethodDefinition, bool>? pred = null) =>
    mod.ImportReference(StageSupport.FindMethod(CoreTd(typeFull), name, pred));

var floatType = mod.TypeSystem.Single;
var intType = mod.TypeSystem.Int32;
var boolType = mod.TypeSystem.Boolean;
var voidType = mod.TypeSystem.Void;

var cameraType = mod.ImportReference(CoreTd("UnityEngine.Camera"));
var renderTextureType = mod.ImportReference(CoreTd("UnityEngine.RenderTexture"));
var descriptorType = mod.ImportReference(CoreTd("UnityEngine.RenderTextureDescriptor"));
var rendererType = mod.ImportReference(CoreTd("UnityEngine.Renderer"));
var materialType = mod.ImportReference(CoreTd("UnityEngine.Material"));
var gameObjectType = mod.ImportReference(CoreTd("UnityEngine.GameObject"));
var transformType = mod.ImportReference(CoreTd("UnityEngine.Transform"));
var vector3Type = mod.ImportReference(CoreTd("UnityEngine.Vector3"));
var matrixType = mod.ImportReference(CoreTd("UnityEngine.Matrix4x4"));
var planeType = mod.ImportReference(CoreTd("UnityEngine.Plane"));
var planeArrayType = new ArrayType(planeType);
var planeBufferField = new FieldDefinition("PortHubUltraWidePlaneBuffer", FieldAttributes.Private | FieldAttributes.Static, planeArrayType);
shims.Fields.Add(planeBufferField);

var screenGetW = CoreM("UnityEngine.Screen", "get_width");
var screenGetH = CoreM("UnityEngine.Screen", "get_height");
var cameraMain = CoreM("UnityEngine.Camera", "get_main");
var camGetTarget = CoreM("UnityEngine.Camera", "get_targetTexture");
var camSetTarget = CoreM("UnityEngine.Camera", "set_targetTexture", m => m.Parameters.Count == 1);
var camGetOrtho = CoreM("UnityEngine.Camera", "get_orthographicSize");
var camGetNear = CoreM("UnityEngine.Camera", "get_nearClipPlane");
var camGetFar = CoreM("UnityEngine.Camera", "get_farClipPlane");
var camGetW2C = CoreM("UnityEngine.Camera", "get_worldToCameraMatrix");
var rtGetDescriptor = CoreM("UnityEngine.RenderTexture", "get_descriptor");
var descGetW = CoreM("UnityEngine.RenderTextureDescriptor", "get_width");
var descGetH = CoreM("UnityEngine.RenderTextureDescriptor", "get_height");
var descSetW = CoreM("UnityEngine.RenderTextureDescriptor", "set_width", m => m.Parameters.Count == 1);
var descSetH = CoreM("UnityEngine.RenderTextureDescriptor", "set_height", m => m.Parameters.Count == 1);
var rtCtorDesc = CoreM("UnityEngine.RenderTexture", ".ctor", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "UnityEngine.RenderTextureDescriptor");
var textureGetFilter = CoreM("UnityEngine.Texture", "get_filterMode");
var textureSetFilter = CoreM("UnityEngine.Texture", "set_filterMode", m => m.Parameters.Count == 1);
var objectGetName = CoreM("UnityEngine.Object", "get_name");
var objectSetName = CoreM("UnityEngine.Object", "set_name", m => m.Parameters.Count == 1);
var objectDestroy = CoreM("UnityEngine.Object", "Destroy", m => m.Parameters.Count == 1);
var goGetTransform = CoreM("UnityEngine.GameObject", "get_transform");
var goFind = CoreM("UnityEngine.GameObject", "Find", m => m.Parameters.Count == 1);
var transformGetLocalScale = CoreM("UnityEngine.Transform", "get_localScale");
var transformSetLocalScale = CoreM("UnityEngine.Transform", "set_localScale", m => m.Parameters.Count == 1);
var rendererGetMaterial = CoreM("UnityEngine.Renderer", "get_material");
var rendererGetBounds = CoreM("UnityEngine.Renderer", "get_bounds");
var materialSetTexture = CoreM("UnityEngine.Material", "SetTexture", m => m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.Int32");
var shaderPropertyToId = CoreM("UnityEngine.Shader", "PropertyToID", m => m.Parameters.Count == 1);
var geometryCalc = CoreM("UnityEngine.GeometryUtility", "CalculateFrustumPlanes", m => m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "UnityEngine.Matrix4x4");
var geometryTest = CoreM("UnityEngine.GeometryUtility", "TestPlanesAABB", m => m.Parameters.Count == 2);
var matrixOrtho = CoreM("UnityEngine.Matrix4x4", "Ortho", m => m.Parameters.Count == 6);
var matrixMultiply = CoreM("UnityEngine.Matrix4x4", "op_Multiply", m => m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "UnityEngine.Matrix4x4" && m.Parameters[1].ParameterType.FullName == "UnityEngine.Matrix4x4");
var mathfRoundToInt = CoreM("UnityEngine.Mathf", "RoundToInt", m => m.Parameters.Count == 1);
var vector3X = mod.ImportReference(CoreTd("UnityEngine.Vector3").Fields.First(f => f.Name == "x"));
var rectTransformType = mod.ImportReference(CoreTd("UnityEngine.RectTransform"));
var vector2Type = mod.ImportReference(CoreTd("UnityEngine.Vector2"));
var vector2X = mod.ImportReference(CoreTd("UnityEngine.Vector2").Fields.First(f => f.Name == "x"));
var vector2Y = mod.ImportReference(CoreTd("UnityEngine.Vector2").Fields.First(f => f.Name == "y"));
var transformGetChildCount = CoreM("UnityEngine.Transform", "get_childCount", m => m.Parameters.Count == 0);
var transformGetChild = CoreM("UnityEngine.Transform", "GetChild", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.Int32");
var transformFind = CoreM("UnityEngine.Transform", "Find", m => m.Parameters.Count == 1 && m.Parameters[0].ParameterType.FullName == "System.String");
var rtGetSizeDelta = CoreM("UnityEngine.RectTransform", "get_sizeDelta", m => m.Parameters.Count == 0);
var rtSetSizeDelta = CoreM("UnityEngine.RectTransform", "set_sizeDelta", m => m.Parameters.Count == 1);
var rtGetAnchorMin = CoreM("UnityEngine.RectTransform", "get_anchorMin", m => m.Parameters.Count == 0);
var rtGetAnchorMax = CoreM("UnityEngine.RectTransform", "get_anchorMax", m => m.Parameters.Count == 0);

var coreType = mod.GetType("Framework.Managers.Core") ?? throw new Exception("Core not found");
var logicType = mod.GetType("Framework.Managers.LogicManager") ?? throw new Exception("LogicManager not found");
var screenManagerType = mod.GetType("Framework.Managers.ScreenManager") ?? throw new Exception("ScreenManager not found");
var cameraManagerType = mod.GetType("Gameplay.GameControllers.Camera.CameraManager") ?? throw new Exception("CameraManager not found");
var coreGetLogic = coreType.Methods.First(m => m.Name == "get_Logic" && m.IsStatic && m.Parameters.Count == 0);
var coreGetScreen = coreType.Methods.First(m => m.Name == "get_Screen" && m.IsStatic && m.Parameters.Count == 0);
var logicGetCameraManager = logicType.Methods.First(m => m.Name == "get_CameraManager" && m.Parameters.Count == 0);
var screenManagerGetUiCamera = screenManagerType.Methods.First(m => m.Name == "get_UICamera" && m.Parameters.Count == 0);
var cameraManagerGameQuad = cameraManagerType.Fields.First(f => f.Name == "gameQuadRenderer");
var cameraManagerUiQuad = cameraManagerType.Fields.First(f => f.Name == "uiQuadRenderer");
var stringTypeDef = new TypeReference("System", "String", mod, mod.TypeSystem.CoreLibrary).Resolve() ?? throw new Exception("cannot resolve System.String");
var stringOpEquality = mod.ImportReference(stringTypeDef.Methods.First(m => m.Name == "op_Equality" && m.Parameters.Count == 2 && m.Parameters[0].ParameterType.FullName == "System.String" && m.Parameters[1].ParameterType.FullName == "System.String"));

// ---------------------------------------------------------------- PortHubUltraWideAspect
var aspectM = new MethodDefinition("PortHubUltraWideAspect", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, floatType);
shims.Methods.Add(aspectM);
{
    var b = aspectM.Body; b.InitLocals = true;
    var vH = new VariableDefinition(intType); b.Variables.Add(vH);
    var il = b.GetILProcessor();
    var zeroLbl = Instruction.Create(OpCodes.Ldc_R4, 0f);
    il.Emit(OpCodes.Call, screenGetH); il.Emit(OpCodes.Stloc, vH);
    il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Ble, zeroLbl);
    il.Emit(OpCodes.Call, screenGetW); il.Emit(OpCodes.Conv_R4);
    il.Emit(OpCodes.Ldloc, vH); il.Emit(OpCodes.Conv_R4);
    il.Emit(OpCodes.Div);
    il.Emit(OpCodes.Ret);
    il.Append(zeroLbl); il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- PortHubUltraWideActive
var activeM = new MethodDefinition("PortHubUltraWideActive", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, boolType);
shims.Methods.Add(activeM);
{
    var il = activeM.Body.GetILProcessor();
    il.Emit(OpCodes.Call, aspectM);
    il.Emit(OpCodes.Ldc_R4, MinUltrawideAr);
    il.Emit(OpCodes.Cgt);
    il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- PortHubUltraWideFit
// Equivale al postfix FixCam del mod: ajusta la RenderTexture del juego y el quad GameQuad.
var fitM = new MethodDefinition("PortHubUltraWideFit", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, voidType);
shims.Methods.Add(fitM);
{
    var b = fitM.Body; b.InitLocals = true;
    var vArDiff = new VariableDefinition(floatType); b.Variables.Add(vArDiff);
    var vCam = new VariableDefinition(cameraType); b.Variables.Add(vCam);
    var vOldRt = new VariableDefinition(renderTextureType); b.Variables.Add(vOldRt);
    var vDesc = new VariableDefinition(descriptorType); b.Variables.Add(vDesc);
    var vTargetW = new VariableDefinition(intType); b.Variables.Add(vTargetW);
    var vTargetH = new VariableDefinition(intType); b.Variables.Add(vTargetH);
    var vNewRt = new VariableDefinition(renderTextureType); b.Variables.Add(vNewRt);
    var vLogic = new VariableDefinition(logicType); b.Variables.Add(vLogic);
    var vCameraManager = new VariableDefinition(cameraManagerType); b.Variables.Add(vCameraManager);
    var vRenderer = new VariableDefinition(rendererType); b.Variables.Add(vRenderer);
    var vMat = new VariableDefinition(materialType); b.Variables.Add(vMat);
    var vQuad = new VariableDefinition(gameObjectType); b.Variables.Add(vQuad);
    var vScale = new VariableDefinition(vector3Type); b.Variables.Add(vScale);
    var vTransform = new VariableDefinition(transformType); b.Variables.Add(vTransform);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    var afterCam = Instruction.Create(OpCodes.Nop);
    var afterRt = Instruction.Create(OpCodes.Nop);
    var doResize = Instruction.Create(OpCodes.Nop);
    var afterMaterialSet = Instruction.Create(OpCodes.Nop);

    // Solo en pantallas más anchas que 16:9; en el resto no se toca nada.
    il.Emit(OpCodes.Call, activeM);
    il.Emit(OpCodes.Brfalse, ret);

    // ARDifference = aspecto actual / 16:9.
    il.Emit(OpCodes.Call, aspectM);
    il.Emit(OpCodes.Ldc_R4, BaseAr);
    il.Emit(OpCodes.Div);
    il.Emit(OpCodes.Stloc, vArDiff);

    // Cámara principal y su RenderTexture (gameRenderTexture).
    il.Emit(OpCodes.Call, cameraMain);
    il.Emit(OpCodes.Stloc, vCam);
    il.Emit(OpCodes.Ldloc, vCam);
    il.Emit(OpCodes.Brfalse, afterCam);
    il.Emit(OpCodes.Ldloc, vCam);
    il.Emit(OpCodes.Callvirt, camGetTarget);
    il.Emit(OpCodes.Stloc, vOldRt);
    il.Emit(OpCodes.Ldloc, vOldRt);
    il.Emit(OpCodes.Brfalse, afterCam);

    il.Emit(OpCodes.Ldloc, vOldRt);
    il.Emit(OpCodes.Callvirt, rtGetDescriptor);
    il.Emit(OpCodes.Stloc, vDesc);
    // Se usa el tamaño lógico actual de pantalla (respeta la resolución elegida en Opciones).
    il.Emit(OpCodes.Call, screenGetW);
    il.Emit(OpCodes.Stloc, vTargetW);
    il.Emit(OpCodes.Call, screenGetH);
    il.Emit(OpCodes.Stloc, vTargetH);

    // if (desc.width != Screen.width || desc.height != Screen.height) -> recrear.
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Call, descGetW);
    il.Emit(OpCodes.Ldloc, vTargetW);
    il.Emit(OpCodes.Bne_Un, doResize);
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Call, descGetH);
    il.Emit(OpCodes.Ldloc, vTargetH);
    il.Emit(OpCodes.Beq, afterRt);

    il.Append(doResize);
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Ldloc, vTargetW); il.Emit(OpCodes.Call, descSetW);
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Ldloc, vTargetH); il.Emit(OpCodes.Call, descSetH);
    il.Emit(OpCodes.Ldloc, vDesc); il.Emit(OpCodes.Newobj, rtCtorDesc); il.Emit(OpCodes.Stloc, vNewRt);
    il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Callvirt, textureGetFilter); il.Emit(OpCodes.Callvirt, textureSetFilter);
    il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Callvirt, objectGetName); il.Emit(OpCodes.Callvirt, objectSetName);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Callvirt, camSetTarget);

    // Actualizar _MainTex del material del quad de juego si existe.
    il.Emit(OpCodes.Call, coreGetLogic);
    il.Emit(OpCodes.Stloc, vLogic);
    il.Emit(OpCodes.Ldloc, vLogic);
    il.Emit(OpCodes.Brfalse, afterRt);
    il.Emit(OpCodes.Ldloc, vLogic);
    il.Emit(OpCodes.Callvirt, logicGetCameraManager);
    il.Emit(OpCodes.Stloc, vCameraManager);
    il.Emit(OpCodes.Ldloc, vCameraManager);
    il.Emit(OpCodes.Brfalse, afterRt);
    il.Emit(OpCodes.Ldloc, vCameraManager);
    il.Emit(OpCodes.Ldfld, cameraManagerGameQuad);
    il.Emit(OpCodes.Stloc, vRenderer);
    il.Emit(OpCodes.Ldloc, vRenderer);
    il.Emit(OpCodes.Brfalse, afterRt);
    il.Emit(OpCodes.Ldloc, vRenderer);
    il.Emit(OpCodes.Callvirt, rendererGetMaterial);
    il.Emit(OpCodes.Stloc, vMat);
    il.Emit(OpCodes.Ldloc, vMat);
    il.Emit(OpCodes.Brfalse, afterRt);
    il.Emit(OpCodes.Ldloc, vMat);
    il.Emit(OpCodes.Ldstr, "_MainTex");
    il.Emit(OpCodes.Call, shaderPropertyToId);
    il.Emit(OpCodes.Ldloc, vNewRt);
    il.Emit(OpCodes.Callvirt, materialSetTexture);
    il.Emit(OpCodes.Ldloc, vOldRt);
    il.Emit(OpCodes.Call, objectDestroy);
    il.Append(afterMaterialSet);

    il.Append(afterRt);
    il.Append(afterCam);

    // GameQuad: x = 640 * ARDifference (se recalcula si cambia el aspecto).
    il.Emit(OpCodes.Ldstr, "GameQuad");
    il.Emit(OpCodes.Call, goFind);
    il.Emit(OpCodes.Stloc, vQuad);
    il.Emit(OpCodes.Ldloc, vQuad);
    il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Ldloc, vQuad);
    il.Emit(OpCodes.Callvirt, goGetTransform);
    il.Emit(OpCodes.Stloc, vTransform);
    il.Emit(OpCodes.Ldloc, vTransform);
    il.Emit(OpCodes.Callvirt, transformGetLocalScale);
    il.Emit(OpCodes.Stloc, vScale);
    il.Emit(OpCodes.Ldloca, vScale);
    il.Emit(OpCodes.Ldc_R4, 640f);
    il.Emit(OpCodes.Ldloc, vArDiff);
    il.Emit(OpCodes.Mul);
    il.Emit(OpCodes.Stfld, vector3X);
    il.Emit(OpCodes.Ldloc, vTransform);
    il.Emit(OpCodes.Ldloc, vScale);
    il.Emit(OpCodes.Callvirt, transformSetLocalScale);

    il.Append(ret);
}

// ---------------------------------------------------------------- PortHubUltraWideFixLayout
// Los menús/popups de Blasphemous son raíces fijas de 640x360 centradas. Al ensanchar el canvas
// (780x360) quedan en el centro con la escena visible a los lados; se ensanchan esas raíces y
// fondos a 780 para que cubran todo el ancho, dejando el contenido centrado.
var layoutM = new MethodDefinition("PortHubUltraWideFixLayout", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, voidType);
layoutM.Parameters.Add(new ParameterDefinition("node", ParameterAttributes.None, transformType));
layoutM.Parameters.Add(new ParameterDefinition("targetWidth", ParameterAttributes.None, floatType));
shims.Methods.Add(layoutM);
{
    var b = layoutM.Body; b.InitLocals = true;
    var vRt = new VariableDefinition(rectTransformType); b.Variables.Add(vRt);
    var vSize = new VariableDefinition(vector2Type); b.Variables.Add(vSize);
    var vMin = new VariableDefinition(vector2Type); b.Variables.Add(vMin);
    var vMax = new VariableDefinition(vector2Type); b.Variables.Add(vMax);
    var vCount = new VariableDefinition(intType); b.Variables.Add(vCount);
    var vIndex = new VariableDefinition(intType); b.Variables.Add(vIndex);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    var afterNode = Instruction.Create(OpCodes.Nop);

    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Brfalse, ret);
    // El menú principal se deja tal cual (16:9 centrado); no se ensancha ni se recorre su subárbol.
    var notMainMenu = Instruction.Create(OpCodes.Nop);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Callvirt, objectGetName);
    il.Emit(OpCodes.Ldstr, "UI_MAINMENU"); il.Emit(OpCodes.Call, stringOpEquality);
    il.Emit(OpCodes.Brfalse, notMainMenu);
    il.Emit(OpCodes.Ret);
    il.Append(notMainMenu);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Isinst, rectTransformType); il.Emit(OpCodes.Stloc, vRt);
    il.Emit(OpCodes.Ldloc, vRt); il.Emit(OpCodes.Brfalse, afterNode);

    // Solo rects centrados de 640x360 (los menús/popups 16:9 originales).
    il.Emit(OpCodes.Ldloc, vRt); il.Emit(OpCodes.Callvirt, rtGetSizeDelta); il.Emit(OpCodes.Stloc, vSize);
    il.Emit(OpCodes.Ldloca, vSize); il.Emit(OpCodes.Ldfld, vector2X); il.Emit(OpCodes.Ldc_R4, 640f); il.Emit(OpCodes.Bne_Un, afterNode);
    il.Emit(OpCodes.Ldloca, vSize); il.Emit(OpCodes.Ldfld, vector2Y); il.Emit(OpCodes.Ldc_R4, 360f); il.Emit(OpCodes.Bne_Un, afterNode);
    il.Emit(OpCodes.Ldloc, vRt); il.Emit(OpCodes.Callvirt, rtGetAnchorMin); il.Emit(OpCodes.Stloc, vMin);
    il.Emit(OpCodes.Ldloc, vRt); il.Emit(OpCodes.Callvirt, rtGetAnchorMax); il.Emit(OpCodes.Stloc, vMax);
    il.Emit(OpCodes.Ldloca, vMin); il.Emit(OpCodes.Ldfld, vector2X); il.Emit(OpCodes.Ldc_R4, 0.5f); il.Emit(OpCodes.Bne_Un, afterNode);
    il.Emit(OpCodes.Ldloca, vMin); il.Emit(OpCodes.Ldfld, vector2Y); il.Emit(OpCodes.Ldc_R4, 0.5f); il.Emit(OpCodes.Bne_Un, afterNode);
    il.Emit(OpCodes.Ldloca, vMax); il.Emit(OpCodes.Ldfld, vector2X); il.Emit(OpCodes.Ldc_R4, 0.5f); il.Emit(OpCodes.Bne_Un, afterNode);
    il.Emit(OpCodes.Ldloca, vMax); il.Emit(OpCodes.Ldfld, vector2Y); il.Emit(OpCodes.Ldc_R4, 0.5f); il.Emit(OpCodes.Bne_Un, afterNode);

    il.Emit(OpCodes.Ldloca, vSize); il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Stfld, vector2X);
    il.Emit(OpCodes.Ldloc, vRt); il.Emit(OpCodes.Ldloc, vSize); il.Emit(OpCodes.Callvirt, rtSetSizeDelta);

    il.Append(afterNode);
    // Recorrer todos los hijos, activos o no.
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Callvirt, transformGetChildCount); il.Emit(OpCodes.Stloc, vCount);
    il.Emit(OpCodes.Ldc_I4_0); il.Emit(OpCodes.Stloc, vIndex);
    var check = il.Create(OpCodes.Ldloc, vIndex);
    var body = il.Create(OpCodes.Nop);
    var next = il.Create(OpCodes.Ldloc, vIndex);
    il.Emit(OpCodes.Br, check);
    il.Append(body);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Ldloc, vIndex); il.Emit(OpCodes.Callvirt, transformGetChild);
    il.Emit(OpCodes.Ldarg_1); il.Emit(OpCodes.Call, layoutM);
    il.Append(next); il.Emit(OpCodes.Ldc_I4_1); il.Emit(OpCodes.Add); il.Emit(OpCodes.Stloc, vIndex);
    il.Append(check); il.Emit(OpCodes.Ldloc, vCount); il.Emit(OpCodes.Blt, body);
    il.Append(ret);
}

// ---------------------------------------------------------------- PortHubUltraWideFitUI
// Equivale a UIPatch.FixUI del mod: adapta la UI (UICamera/uiRenderTexture/UIQuad) al ancho actual.
var fitUiM = new MethodDefinition("PortHubUltraWideFitUI", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, voidType);
shims.Methods.Add(fitUiM);
{
    var b = fitUiM.Body; b.InitLocals = true;
    var vAspect = new VariableDefinition(floatType); b.Variables.Add(vAspect);
    var vArDiff = new VariableDefinition(floatType); b.Variables.Add(vArDiff);
    var vScreen = new VariableDefinition(screenManagerType); b.Variables.Add(vScreen);
    var vCam = new VariableDefinition(cameraType); b.Variables.Add(vCam);
    var vOldRt = new VariableDefinition(renderTextureType); b.Variables.Add(vOldRt);
    var vDesc = new VariableDefinition(descriptorType); b.Variables.Add(vDesc);
    var vTargetW = new VariableDefinition(intType); b.Variables.Add(vTargetW);
    var vNewRt = new VariableDefinition(renderTextureType); b.Variables.Add(vNewRt);
    var vLogic = new VariableDefinition(logicType); b.Variables.Add(vLogic);
    var vCameraManager = new VariableDefinition(cameraManagerType); b.Variables.Add(vCameraManager);
    var vRenderer = new VariableDefinition(rendererType); b.Variables.Add(vRenderer);
    var vMat = new VariableDefinition(materialType); b.Variables.Add(vMat);
    var vQuad = new VariableDefinition(gameObjectType); b.Variables.Add(vQuad);
    var vScale = new VariableDefinition(vector3Type); b.Variables.Add(vScale);
    var vTransform = new VariableDefinition(transformType); b.Variables.Add(vTransform);
    var il = b.GetILProcessor();
    var ret = Instruction.Create(OpCodes.Ret);
    var afterCam = Instruction.Create(OpCodes.Nop);
    var afterResize = Instruction.Create(OpCodes.Nop);
    var afterUiCam = Instruction.Create(OpCodes.Nop);
    var afterUiQuad = Instruction.Create(OpCodes.Nop);
    var afterLayout = Instruction.Create(OpCodes.Nop);

    il.Emit(OpCodes.Call, activeM);
    il.Emit(OpCodes.Brfalse, ret);
    il.Emit(OpCodes.Call, aspectM); il.Emit(OpCodes.Stloc, vAspect);
    il.Emit(OpCodes.Ldloc, vAspect); il.Emit(OpCodes.Ldc_R4, BaseAr); il.Emit(OpCodes.Div); il.Emit(OpCodes.Stloc, vArDiff);

    // Camera de UI desde Core.Screen.UICamera (la misma que encontró ScreenManager con el tag UICamera).
    il.Emit(OpCodes.Call, coreGetScreen); il.Emit(OpCodes.Stloc, vScreen);
    il.Emit(OpCodes.Ldloc, vScreen); il.Emit(OpCodes.Brfalse, afterUiCam);
    il.Emit(OpCodes.Ldloc, vScreen); il.Emit(OpCodes.Callvirt, screenManagerGetUiCamera); il.Emit(OpCodes.Stloc, vCam);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Brfalse, afterUiCam);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Callvirt, camGetTarget); il.Emit(OpCodes.Stloc, vOldRt);
    il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Brfalse, afterUiCam);

    il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Callvirt, rtGetDescriptor); il.Emit(OpCodes.Stloc, vDesc);
    // targetW = RoundToInt(desc.height * aspect); si ya coincide no se recrea nada.
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Call, descGetH); il.Emit(OpCodes.Conv_R4);
    il.Emit(OpCodes.Ldloc, vAspect); il.Emit(OpCodes.Mul);
    il.Emit(OpCodes.Call, mathfRoundToInt); il.Emit(OpCodes.Stloc, vTargetW);
    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Call, descGetW);
    il.Emit(OpCodes.Ldloc, vTargetW);
    il.Emit(OpCodes.Beq, afterResize);

    il.Emit(OpCodes.Ldloca, vDesc); il.Emit(OpCodes.Ldloc, vTargetW); il.Emit(OpCodes.Call, descSetW);
    il.Emit(OpCodes.Ldloc, vDesc); il.Emit(OpCodes.Newobj, rtCtorDesc); il.Emit(OpCodes.Stloc, vNewRt);
    il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Callvirt, textureGetFilter); il.Emit(OpCodes.Callvirt, textureSetFilter);
    il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Callvirt, objectGetName); il.Emit(OpCodes.Callvirt, objectSetName);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Callvirt, camSetTarget);

    // _MainTex del material de UIQuad.
    il.Emit(OpCodes.Call, coreGetLogic); il.Emit(OpCodes.Stloc, vLogic);
    il.Emit(OpCodes.Ldloc, vLogic); il.Emit(OpCodes.Brfalse, afterResize);
    il.Emit(OpCodes.Ldloc, vLogic); il.Emit(OpCodes.Callvirt, logicGetCameraManager); il.Emit(OpCodes.Stloc, vCameraManager);
    il.Emit(OpCodes.Ldloc, vCameraManager); il.Emit(OpCodes.Brfalse, afterResize);
    il.Emit(OpCodes.Ldloc, vCameraManager); il.Emit(OpCodes.Ldfld, cameraManagerUiQuad); il.Emit(OpCodes.Stloc, vRenderer);
    il.Emit(OpCodes.Ldloc, vRenderer); il.Emit(OpCodes.Brfalse, afterResize);
    il.Emit(OpCodes.Ldloc, vRenderer); il.Emit(OpCodes.Callvirt, rendererGetMaterial); il.Emit(OpCodes.Stloc, vMat);
    il.Emit(OpCodes.Ldloc, vMat); il.Emit(OpCodes.Brfalse, afterResize);
    il.Emit(OpCodes.Ldloc, vMat); il.Emit(OpCodes.Ldstr, "_MainTex"); il.Emit(OpCodes.Call, shaderPropertyToId);
    il.Emit(OpCodes.Ldloc, vNewRt); il.Emit(OpCodes.Callvirt, materialSetTexture);
    il.Emit(OpCodes.Ldloc, vOldRt); il.Emit(OpCodes.Call, objectDestroy);

    il.Append(afterResize);
    il.Append(afterUiCam);

    // UIQuad: x = 640 * ARDifference (se recalcula si cambia el aspecto).
    il.Emit(OpCodes.Ldstr, "UIQuad"); il.Emit(OpCodes.Call, goFind); il.Emit(OpCodes.Stloc, vQuad);
    il.Emit(OpCodes.Ldloc, vQuad); il.Emit(OpCodes.Brfalse, afterUiQuad);
    il.Emit(OpCodes.Ldloc, vQuad); il.Emit(OpCodes.Callvirt, goGetTransform); il.Emit(OpCodes.Stloc, vTransform);
    il.Emit(OpCodes.Ldloc, vTransform); il.Emit(OpCodes.Callvirt, transformGetLocalScale); il.Emit(OpCodes.Stloc, vScale);
    il.Emit(OpCodes.Ldloca, vScale); il.Emit(OpCodes.Ldc_R4, 640f); il.Emit(OpCodes.Ldloc, vArDiff); il.Emit(OpCodes.Mul); il.Emit(OpCodes.Stfld, vector3X);
    il.Emit(OpCodes.Ldloc, vTransform); il.Emit(OpCodes.Ldloc, vScale); il.Emit(OpCodes.Callvirt, transformSetLocalScale);
    il.Append(afterUiQuad);

    // Menús/popups 640x360 centrados: ensanchar sus raíces y fondos como el canvas.
    il.Emit(OpCodes.Ldstr, "Game UI"); il.Emit(OpCodes.Call, goFind); il.Emit(OpCodes.Stloc, vQuad);
    il.Emit(OpCodes.Ldloc, vQuad); il.Emit(OpCodes.Brfalse, afterLayout);
    il.Emit(OpCodes.Ldloc, vQuad); il.Emit(OpCodes.Callvirt, goGetTransform);
    il.Emit(OpCodes.Ldstr, "Content"); il.Emit(OpCodes.Callvirt, transformFind);
    il.Emit(OpCodes.Stloc, vTransform);
    il.Emit(OpCodes.Ldloc, vTransform); il.Emit(OpCodes.Brfalse, afterLayout);
    il.Emit(OpCodes.Ldloc, vTransform);
    il.Emit(OpCodes.Ldc_R4, 640f); il.Emit(OpCodes.Ldloc, vArDiff); il.Emit(OpCodes.Mul);
    il.Emit(OpCodes.Call, layoutM);
    il.Append(afterLayout);

    il.Append(ret);
}

// ---------------------------------------------------------------- PortHubUltraWideVisible
// Equivale al CalculateCustomFrustumPlanes + IsVisibleWithAspect del mod para las cabezas de Sierpes:
// prueba el AABB del renderer contra el frustum ortográfico con aspecto 16:9.
var visibleM = new MethodDefinition("PortHubUltraWideVisible", MethodAttributes.Public | MethodAttributes.Static | MethodAttributes.HideBySig, boolType);
visibleM.Parameters.Add(new ParameterDefinition("renderer", ParameterAttributes.None, rendererType));
shims.Methods.Add(visibleM);
{
    var b = visibleM.Body; b.InitLocals = true;
    var vCam = new VariableDefinition(cameraType); b.Variables.Add(vCam);
    var vOrtho = new VariableDefinition(floatType); b.Variables.Add(vOrtho);
    var vHalfWidth = new VariableDefinition(floatType); b.Variables.Add(vHalfWidth);
    var vProjection = new VariableDefinition(matrixType); b.Variables.Add(vProjection);
    var vWorldToCamera = new VariableDefinition(matrixType); b.Variables.Add(vWorldToCamera);
    var vMatrix = new VariableDefinition(matrixType); b.Variables.Add(vMatrix);
    var vPlanes = new VariableDefinition(planeArrayType); b.Variables.Add(vPlanes);
    var il = b.GetILProcessor();
    var falseLbl = Instruction.Create(OpCodes.Ldc_I4_0);

    il.Emit(OpCodes.Ldarg_0);
    il.Emit(OpCodes.Brfalse, falseLbl);
    il.Emit(OpCodes.Call, cameraMain);
    il.Emit(OpCodes.Stloc, vCam);
    il.Emit(OpCodes.Ldloc, vCam);
    il.Emit(OpCodes.Brfalse, falseLbl);

    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Callvirt, camGetOrtho); il.Emit(OpCodes.Stloc, vOrtho);
    il.Emit(OpCodes.Ldloc, vOrtho); il.Emit(OpCodes.Ldc_R4, BaseAr); il.Emit(OpCodes.Mul); il.Emit(OpCodes.Stloc, vHalfWidth);

    il.Emit(OpCodes.Ldloc, vHalfWidth); il.Emit(OpCodes.Neg);
    il.Emit(OpCodes.Ldloc, vHalfWidth);
    il.Emit(OpCodes.Ldloc, vOrtho); il.Emit(OpCodes.Neg);
    il.Emit(OpCodes.Ldloc, vOrtho);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Callvirt, camGetNear);
    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Callvirt, camGetFar);
    il.Emit(OpCodes.Call, matrixOrtho);
    il.Emit(OpCodes.Stloc, vProjection);

    il.Emit(OpCodes.Ldloc, vCam); il.Emit(OpCodes.Callvirt, camGetW2C); il.Emit(OpCodes.Stloc, vWorldToCamera);
    il.Emit(OpCodes.Ldloc, vProjection); il.Emit(OpCodes.Ldloc, vWorldToCamera); il.Emit(OpCodes.Call, matrixMultiply); il.Emit(OpCodes.Stloc, vMatrix);

    // Buffer estático de 6 planos (como el mod): evita una asignación por consulta de Sierpes.
    var havePlanes = Instruction.Create(OpCodes.Nop);
    il.Emit(OpCodes.Ldsfld, planeBufferField); il.Emit(OpCodes.Stloc, vPlanes);
    il.Emit(OpCodes.Ldloc, vPlanes); il.Emit(OpCodes.Brtrue, havePlanes);
    il.Emit(OpCodes.Ldc_I4_6); il.Emit(OpCodes.Newarr, planeType);
    il.Emit(OpCodes.Dup); il.Emit(OpCodes.Stsfld, planeBufferField); il.Emit(OpCodes.Stloc, vPlanes);
    il.Append(havePlanes);
    il.Emit(OpCodes.Ldloc, vMatrix); il.Emit(OpCodes.Ldloc, vPlanes); il.Emit(OpCodes.Call, geometryCalc);

    il.Emit(OpCodes.Ldloc, vPlanes);
    il.Emit(OpCodes.Ldarg_0); il.Emit(OpCodes.Callvirt, rendererGetBounds);
    il.Emit(OpCodes.Call, geometryTest);
    il.Emit(OpCodes.Ret);

    il.Append(falseLbl); il.Emit(OpCodes.Ret);
}

// ---------------------------------------------------------------- Hook en ScreenManager.FitScreenCamera
{
    var screenManager = mod.GetType("Framework.Managers.ScreenManager") ?? throw new Exception("ScreenManager not found");
    var fit = screenManager.Methods.FirstOrDefault(m => m.Name == "FitScreenCamera" && m.HasBody) ?? throw new Exception("ScreenManager.FitScreenCamera not found");
    var il = fit.Body.GetILProcessor();
    foreach (var ret in fit.Body.Instructions.Where(i => i.OpCode == OpCodes.Ret).ToList())
    {
        var callGame = il.Create(OpCodes.Call, fitM);
        var callUi = il.Create(OpCodes.Call, fitUiM);
        il.InsertBefore(ret, callGame);
        il.InsertBefore(ret, callUi);
        // Las ramas que iban directas al ret también deben pasar por los postfix.
        foreach (var ins in fit.Body.Instructions)
            if (ins.Operand is Instruction target && target == ret) ins.Operand = callGame;
    }
    Console.WriteLine("patched ScreenManager.FitScreenCamera -> PortHubUltraWideFit + PortHubUltraWideFitUI");
}

// ---------------------------------------------------------------- Hook en Snake (jefe Sierpes)
{
    var snake = mod.GetType("Gameplay.GameControllers.Bosses.Snake.Snake") ?? throw new Exception("Snake not found");
    void PatchHead(string methodName, string fieldName)
    {
        var m = snake.Methods.FirstOrDefault(x => x.Name == methodName && x.HasBody) ?? throw new Exception("Snake." + methodName + " not found");
        var field = snake.Fields.FirstOrDefault(f => f.Name == fieldName) ?? throw new Exception("Snake." + fieldName + " not found");
        if (m.Body.Instructions.Any(i => i.Operand is MethodReference r && r.Name == "PortHubUltraWideActive"))
        {
            Console.WriteLine("UltrawideStage: Snake." + methodName + " already patched");
            return;
        }
        var il = m.Body.GetILProcessor();
        var first = m.Body.Instructions[0];
        var seq = new List<Instruction>
        {
            il.Create(OpCodes.Call, activeM),
            il.Create(OpCodes.Brfalse, first),
            il.Create(OpCodes.Ldarg_0),
            il.Create(OpCodes.Ldfld, field),
            il.Create(OpCodes.Call, visibleM),
            il.Create(OpCodes.Ret),
        };
        foreach (var x in seq) il.InsertBefore(first, x);
        Console.WriteLine("patched Snake." + methodName + " -> PortHubUltraWideVisible");
    }
    PatchHead("get_IsRightHeadVisible", "HeadRightSprite");
    PatchHead("get_IsLeftHeadVisible", "HeadLeftSprite");
}

Console.WriteLine("Writing " + path);
StageSupport.WriteAtomic(asm, path);
    }
}
