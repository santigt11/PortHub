// PortHub.AndroidInput: gamepad support for Unity Input System games built for the desktop.
//
// A desktop build's copy of the Input System has its Android support compiled out, so the controllers that Unity's
// Android player reports (interface "Android", class "AndroidGameController") match no layout and never appear.
// This registers a Gamepad layout that reads the player's Android controller state: a 'AGC ' block of key bits
// indexed by Android key code (7 uints), followed by 48 floats indexed by Android motion axis.
// The patcher calls Register() at the end of InputSystem.PerformDefaultPluginInitialization.
using System;
using System.Runtime.InteropServices;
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

        // The canonical virtual Xbox pad (dev.porthub.touch.VirtualXboxPad), published by PortHub's touch
        // overlay and read natively by libporthub_virtpad. PORTHUB_VIRTPAD=1 is set by the template when
        // the game was built with touch controls.
        [DllImport("porthub_virtpad")] static extern int porthub_pad_buttons();
        [DllImport("porthub_virtpad")] static extern float porthub_pad_axis(int i);
        [DllImport("porthub_virtpad")] static extern int porthub_pad_connected();

        static InputDevice s_virtualPad;

        public static void Register()
        {
            if (s_Registered || Application.platform != RuntimePlatform.Android) return;
            s_Registered = true;
            InputSystem.onFindLayoutForDevice += FindLayout;
            InputSystem.RegisterLayout(HatJson, HatLayout);
            InputSystem.RegisterLayout(Json, Layout,
                new InputDeviceMatcher().WithInterface("Android").WithDeviceClass("AndroidGameController"));
            if (Environment.GetEnvironmentVariable("PORTHUB_VIRTPAD") != "1") return;
            try
            {
                s_virtualPad = CreateVirtualDevice();
                InputSystem.onBeforeUpdate += QueueVirtualState;
                Debug.Log("[PortHub] virtual Xbox pad created");
            }
            catch (Exception e) { Debug.LogWarning("[PortHub] virtual pad not created: " + e.Message); }
        }

        static InputDevice CreateVirtualDevice()
        {
            try { return InputSystem.AddDevice<Gamepad>("Xbox 360 Controller"); }
            catch (Exception) { return InputSystem.AddDevice("Gamepad", "Xbox 360 Controller"); }
        }

        static bool Bit(int n) { return (porthub_pad_buttons() & (1 << n)) != 0; }

        static void QueueVirtualState()
        {
            try { QueueVirtualStateCore(); }
            catch (Exception) { /* an Input System without the expected signatures must not break its update loop */ }
        }

        static void QueueVirtualStateCore()
        {
            if (s_virtualPad == null || porthub_pad_connected() == 0) return;
            // GamepadState.buttons bitfield (from its InputControl attributes): dpad 0-3 (up/down/left/right),
            // North 4, East 5, South 6, West 7, stick presses 8/9, shoulders 10/11, Start 12, Select 13.
            uint buttons = 0;
            if (Bit(0)) buttons |= 1u << 6;    // A / South
            if (Bit(1)) buttons |= 1u << 5;    // B / East
            if (Bit(2)) buttons |= 1u << 7;    // X / West
            if (Bit(3)) buttons |= 1u << 4;    // Y / North
            if (Bit(4)) buttons |= 1u << 13;   // Select
            if (Bit(6)) buttons |= 1u << 12;   // Start
            if (Bit(7)) buttons |= 1u << 8;    // L3
            if (Bit(8)) buttons |= 1u << 9;    // R3
            if (Bit(9)) buttons |= 1u << 10;   // LB
            if (Bit(10)) buttons |= 1u << 11;  // RB
            if (Bit(11)) buttons |= 1u << 0;   // D-pad up
            if (Bit(12)) buttons |= 1u << 1;   // D-pad down
            if (Bit(13)) buttons |= 1u << 2;   // D-pad left
            if (Bit(14)) buttons |= 1u << 3;   // D-pad right
            var state = new GamepadState
            {
                buttons = buttons,
                leftTrigger = porthub_pad_axis(4), rightTrigger = porthub_pad_axis(5),
                // Android stick Y points down; the Gamepad layout wants up positive.
                leftStick = new Vector2(porthub_pad_axis(0), -porthub_pad_axis(1)),
                rightStick = new Vector2(porthub_pad_axis(2), -porthub_pad_axis(3)),
            };
            InputSystem.QueueStateEvent(s_virtualPad, state, -1.0);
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
