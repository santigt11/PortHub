# blasphemous-prep

Patcher gestionado de Blasphemous para PortHub (NativeAOT Android, `libporthub_blasphemous.so`).
Se ejecuta sobre una copia de `Managed` después del parcher genérico de PortHub
(`tools/unity-runner/patcher`) y aplica estas etapas (idempotentes):

- `BlasphemousStage.cs`: parches de `Assembly-CSharp.dll` (menú FPS en Opciones → Vídeo,
  `PortHubFpsApply`, `FpsLimiter`, navegación de opciones, Rewired Select/Back,
  `LevelManager.GetPlatformName() -> "Linux"` para que `LevelScene.Load` use `Preload_Linux`
  en vez de la inexistente `Preload_Android`, y `Screen.orientation = LandscapeLeft` al inicio
  de `BlasphemousSplashScreen.Awake` para que el splash de Team17 no gire a vertical). También
  fija el texto de `VersionNumber.Start` a `v. 4.0.67 - DLC3` (la versión real de los datos del
  juego, capítulo final Wounds of Eventide); en Android `Application.version` devuelve el
  `versionName` del APK de plantilla (`1.0`), no la versión del contenido.
- `UltrawideStage.cs`: integra la lógica del mod "Blasphemous Ultrawide and Wider" de Rose
  (v2.2) sin BepInEx: solo en pantallas más anchas que 16:9 redimensiona las RenderTexture de
  juego y UI al ancho actual, ensancha `GameQuad`/`UIQuad`, adapta las raíces de menús de
  640×360 (sin tocar el menú principal) y corrige la visibilidad de las cabezas de Sierpes con
  el frustum 16:9 original usando un buffer de planos cacheado.
- `RefreshStage.cs`: añade `PortHubShims.SetPreferredRefreshRate(float)` y sustituye
  `SetResolution` para pedir tamaño horizontal y reintentar una sola vez con el orden opuesto
  si `Screen` queda vertical (sin logs de diagnóstico).
- `Tokens.cs`/`StageSupport.cs`: lectura en `ReadingMode.Deferred` por defecto y `Tokens.Fix` rellena el
  `PublicKeyToken` (SHA-1 gestionado) del ensamblado y de todas sus `AssemblyReferences`, evitando el
  fallo de BoringSSL (`Cannot get required symbol a2d_ASN1_OBJECT from libssl`).
- `StageSupport.cs`: resolución de referencias, lectura con `TokenResolver` y escritura atómica
  compartidas por todos los stages.

La receta `blasphemous-unity` aporta además:

- `stubLibs`: `steam_api`, `sdkencryptedappticket`, `EOSSDK-UnknownPlatform-Shipping`;
- `dataPathInShared`, `noPadFallbackKeys`, `noPadKeyboardKeys` y `resolutions`;
- asset `app/src/main/assets/unity/blasphemous/unity_builtin_extra` (shader de vídeo corregido
  para ANGLE real), copiado en la fase `video` de `UnityBuilder.buildMono64`.

Build del binario Android:

```bash
export PATH="$HOME/.local/share/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin:$HOME/.dotnet10:$PATH"
export DOTNET_ROOT="$HOME/.dotnet10"
dotnet publish -c Release -r linux-bionic-arm64 -o out \
  -p:PublishAot=true -p:DisableUnsupportedError=true -p:PublishAotUsingRuntimePack=true -p:StripSymbols=true
cp out/blasphemous-prep ../../app/src/main/jniLibs/arm64-v8a/libporthub_blasphemous.so
```

Notas: el proyecto independiente `~/Proyectos/Blasphemous-Port` sigue teniendo el port antiguo y
su propio registro en `docs/PROBLEMAS-Y-PARCHES.md`.
