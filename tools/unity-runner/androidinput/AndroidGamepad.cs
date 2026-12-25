// PortHub.AndroidInput: gamepad support for Unity Input System games built for the desktop.
//
// A desktop build's copy of the Input System has its Android support compiled out, so the controllers that Unity's
// Android player reports (interface "Android", class "AndroidGameController") match no layout and never appear.
// This registers a Gamepad layout that reads the player's Android controller state: a 'AGC ' block of key bits
// indexed by Android key code (7 uints), followed by 48 floats indexed by Android motion axis.
// The patcher calls Register() at the end of InputSystem.PerformDefaultPluginInitialization.
using System.Text.RegularExpressions;
using UnityEngine;
using UnityEngine.InputSystem;
using UnityEngine.InputSystem.Layouts;
using UnityEngine.InputSystem.LowLevel;

namespace PortHub.AndroidInput
{
    public static class AndroidGamepad
    {
        const string Layout = "PortHubAndroidGamepad";
        const string HatLayout = "PortHubAndroidGamepadHat";

        // Android key codes: DPAD_UP 19 (then DOWN, LEFT, RIGHT), BUTTON_A 96, B 97, X 99, Y 100, L1 102, R1 103,
        // THUMBL 106, THUMBR 107, START 108, SELECT 109. Axes start at byte 28: X 0, Y 1, Z 11, RZ 14, HAT_X 15,
        // HAT_Y 16, LTRIGGER 17, RTRIGGER 18 (offset = 28 + 4 * axis). Android's Y axes point down.
        const string Json = @"{
  ""name"": ""PortHubAndroidGamepad"", ""extend"": ""Gamepad"", ""format"": ""AGC "",
  ""controls"": [
    { ""name"": ""dpad"", ""offset"": 0, ""bit"": 19, ""sizeInBits"": 4 },
    { ""name"": ""buttonSouth"", ""offset"": 0, ""bit"": 96 },
    { ""name"": ""buttonEast"", ""offset"": 0, ""bit"": 97 },
    { ""name"": ""buttonWest"", ""offset"": 0, ""bit"": 99 },
    { ""name"": ""buttonNorth"", ""offset"": 0, ""bit"": 100 },
    { ""name"": ""leftShoulder"", ""offset"": 0, ""bit"": 102 },
    { ""name"": ""rightShoulder"", ""offset"": 0, ""bit"": 103 },
    { ""name"": ""leftStickPress"", ""offset"": 0, ""bit"": 106 },
    { ""name"": ""rightStickPress"", ""offset"": 0, ""bit"": 107 },
    { ""name"": ""start"", ""offset"": 0, ""bit"": 108 },
    { ""name"": ""select"", ""offset"": 0, ""bit"": 109 },
    { ""name"": ""leftStick"", ""offset"": 28, ""format"": ""VEC2"" },
    { ""name"": ""leftStick/y"", ""parameters"": ""invert"" },
    { ""name"": ""leftStick/up"", ""parameters"": ""invert,clamp=1,clampMin=-1.0,clampMax=0.0"" },
    { ""name"": ""leftStick/down"", ""parameters"": ""invert=false,clamp=1,clampMin=0,clampMax=1.0"" },
    { ""name"": ""rightStick"", ""offset"": 72, ""format"": ""VEC2"", ""sizeInBits"": 64 },
    { ""name"": ""rightStick/y"", ""offset"": 12, ""parameters"": ""invert"" },
    { ""name"": ""rightStick/up"", ""parameters"": ""invert,clamp=1,clampMin=-1.0,clampMax=0.0"" },
    { ""name"": ""rightStick/down"", ""parameters"": ""invert=false,clamp=1,clampMin=0,clampMax=1.0"" },
    { ""name"": ""leftTrigger"", ""offset"": 96, ""format"": ""FLT"", ""parameters"": ""clamp=1,clampMin=0,clampMax=1.0"" },
    { ""name"": ""rightTrigger"", ""offset"": 100, ""format"": ""FLT"", ""parameters"": ""clamp=1,clampMin=0,clampMax=1.0"" },
    { ""name"": ""porthubStateEnd"", ""layout"": ""Axis"", ""offset"": 216, ""format"": ""FLT"", ""noisy"": true }
  ]
}";

        // Controllers that report hat axes send the d-pad there instead of as keys.
        const string HatJson = @"{
  ""name"": ""PortHubAndroidGamepadHat"", ""extend"": ""PortHubAndroidGamepad"",
  ""controls"": [
    { ""name"": ""dpad"", ""offset"": 88, ""bit"": 0, ""format"": ""VEC2"", ""sizeInBits"": 64 },
    { ""name"": ""dpad/right"", ""offset"": 0, ""bit"": 0, ""sizeInBits"": 32, ""format"": ""FLT"", ""parameters"": ""clamp=3,clampConstant=0,clampMin=0,clampMax=1"" },
    { ""name"": ""dpad/left"", ""offset"": 0, ""bit"": 0, ""sizeInBits"": 32, ""format"": ""FLT"", ""parameters"": ""clamp=3,clampConstant=0,clampMin=-1,clampMax=0,invert"" },
    { ""name"": ""dpad/up"", ""offset"": 4, ""bit"": 0, ""sizeInBits"": 32, ""format"": ""FLT"", ""parameters"": ""clamp=3,clampConstant=0,clampMin=-1,clampMax=0,invert"" },
    { ""name"": ""dpad/down"", ""offset"": 4, ""bit"": 0, ""sizeInBits"": 32, ""format"": ""FLT"", ""parameters"": ""clamp=3,clampConstant=0,clampMin=0,clampMax=1"" }
  ]
}";

        static bool s_Registered;

        public static void Register()
        {
            if (s_Registered || Application.platform != RuntimePlatform.Android) return;
            s_Registered = true;
            InputSystem.onFindLayoutForDevice += FindLayout;
            InputSystem.RegisterLayout(HatJson, HatLayout);
            InputSystem.RegisterLayout(Json, Layout,
                new InputDeviceMatcher().WithInterface("Android").WithDeviceClass("AndroidGameController"));
        }

        static string FindLayout(ref InputDeviceDescription description, string matchedLayout,
            InputDeviceExecuteCommandDelegate executeDeviceCommand)
        {
            if (description.interfaceName != "Android" || description.deviceClass != "AndroidGameController") return null;
            var caps = description.capabilities ?? "";
            var axes = Regex.Match(caps, @"""motionAxes""\s*:\s*\[([^\]]*)\]").Groups[1].Value;
            bool hat = Regex.IsMatch(axes, @"(^|[,\s])15([,\s]|$)") && Regex.IsMatch(axes, @"(^|[,\s])16([,\s]|$)");
            Debug.Log("[PortHub] Android controller '" + description.product + "': " + (hat ? "hat d-pad" : "key d-pad"));
            return hat ? HatLayout : Layout;
        }
    }
}
