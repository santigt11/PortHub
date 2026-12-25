// Reference stub of Unity's Input System package (Unity.InputSystem): only the names PortHub.AndroidInput calls, with
// the package's signatures, so it can be compiled without the game's files. Never shipped or loaded: at run time the
// game's own Unity.InputSystem is used (not strong-named, so its version doesn't have to match).
namespace UnityEngine.InputSystem.LowLevel
{
    public struct InputDeviceCommand { }
    public delegate long InputDeviceExecuteCommandDelegate(ref InputDeviceCommand command);

    public struct GamepadState
    {
        public uint buttons;
        public UnityEngine.Vector2 leftStick, rightStick;
        public float leftTrigger, rightTrigger;
    }
}

namespace UnityEngine.InputSystem.Layouts
{
    public struct InputDeviceDescription
    {
        public string interfaceName { get { return null; } }
        public string deviceClass { get { return null; } }
        public string product { get { return null; } }
        public string capabilities { get { return null; } }
    }

    public struct InputDeviceMatcher
    {
        public InputDeviceMatcher WithInterface(string pattern, bool supportRegex = true) { return this; }
        public InputDeviceMatcher WithDeviceClass(string pattern, bool supportRegex = true) { return this; }
    }

    public delegate string InputDeviceFindControlLayoutDelegate(ref InputDeviceDescription description, string matchedLayout,
        LowLevel.InputDeviceExecuteCommandDelegate executeDeviceCommand);
}

namespace UnityEngine.InputSystem
{
    public class InputDevice { }
    public class Gamepad : InputDevice { }

    public static class InputSystem
    {
        public static event Layouts.InputDeviceFindControlLayoutDelegate onFindLayoutForDevice { add { } remove { } }
        public static event System.Action onBeforeUpdate { add { } remove { } }
        public static void RegisterLayout(string json, string name = null, Layouts.InputDeviceMatcher? matches = null) { }
        public static T AddDevice<T>(string name = null) where T : InputDevice, new() { return null; }
        public static InputDevice AddDevice(string layout, string name = null) { return null; }
        public static void QueueStateEvent<T>(InputDevice device, T state, double time) where T : unmanaged { }
    }
}
