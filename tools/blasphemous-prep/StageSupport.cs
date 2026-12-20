using Mono.Cecil;

namespace PortHubBlasphemous;

/** Utilidades comunes de los stages: rutas de referencias, resolución segura y escritura atómica. */
static class StageSupport
{
    public static (string ManagedDir, string RefsDir) ResolveDirs(string dllPath)
    {
        var managed = Path.GetDirectoryName(Path.GetFullPath(dllPath))!;
        var refs = Environment.GetEnvironmentVariable("BLASPHEMOUS_MANAGED_REFS");
        if (string.IsNullOrEmpty(refs)) refs = managed;
        return (managed, Path.GetFullPath(refs));
    }

    public static TokenResolver CreateResolver(string managedDir, string refsDir)
    {
        var resolver = new TokenResolver();
        resolver.AddSearchDirectory(managedDir);
        if (!string.Equals(managedDir, refsDir, StringComparison.Ordinal)) resolver.AddSearchDirectory(refsDir);
        return resolver;
    }

    public static string RefPath(string managedDir, string refsDir, string name)
    {
        var path = Path.Combine(managedDir, name);
        return File.Exists(path) ? path : Path.Combine(refsDir, name);
    }

    public static AssemblyDefinition ReadAssembly(string path, TokenResolver resolver, bool deferred = true)
    {
        var parameters = new ReaderParameters
        {
            AssemblyResolver = resolver,
            ReadingMode = deferred ? ReadingMode.Deferred : ReadingMode.Immediate,
        };
        return Tokens.Fix(AssemblyDefinition.ReadAssembly(path, parameters));
    }

    public static AssemblyDefinition LoadReference(string managedDir, string refsDir, TokenResolver resolver, string name, bool deferred = true)
    {
        var path = RefPath(managedDir, refsDir, name);
        if (!File.Exists(path)) throw new FileNotFoundException("managed reference not found: " + name, path);
        return ReadAssembly(path, resolver, deferred);
    }

    public static void WriteAtomic(AssemblyDefinition assembly, string path)
    {
        var tmp = path + ".new";
        assembly.Write(tmp);
        assembly.Dispose();
        File.Move(tmp, path, true);
    }

    public static TypeDefinition FindType(ModuleDefinition module, string fullName) =>
        module.GetType(fullName) ?? module.GetTypes().FirstOrDefault(t => t.FullName == fullName)
        ?? throw new Exception("type not found: " + fullName);

    public static MethodDefinition FindMethod(TypeDefinition type, string name, Func<MethodDefinition, bool>? pred = null) =>
        type.Methods.FirstOrDefault(m => m.Name == name && (pred == null || pred(m)))
        ?? throw new Exception($"method not found: {type.FullName}::{name}");

    /** Falla pronto si se intenta reaplicar un stage sobre una DLL ya parcheada. */
    public static bool AlreadyPatched(bool marker, string stage)
    {
        if (marker) Console.WriteLine(stage + ": already patched, skipping");
        return marker;
    }
}
