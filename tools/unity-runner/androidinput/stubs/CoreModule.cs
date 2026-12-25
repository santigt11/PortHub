// Reference stub of UnityEngine.CoreModule: only the names PortHub.AndroidInput calls, so it can be compiled without
// Unity's or the game's files. Never shipped or loaded: at run time the game's real UnityEngine.CoreModule is used.
namespace UnityEngine
{
    public enum RuntimePlatform { Android = 11 }

    public sealed class Application
    {
        public static RuntimePlatform platform { get { return 0; } }
    }

    public sealed class Debug
    {
        public static void Log(object message) { }
        public static void LogWarning(object message) { }
    }

    public struct Vector2
    {
        public float x, y;
        public Vector2(float x, float y) { this.x = x; this.y = y; }
    }
}
