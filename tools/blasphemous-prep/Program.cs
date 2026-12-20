using PortHubBlasphemous;

if (args.Length < 1)
{
    Console.Error.WriteLine("usage: blasphemous-prep <Managed dir>");
    return 1;
}
var managed = Path.GetFullPath(args[0]);
var dll = Path.Combine(managed, "Assembly-CSharp.dll");
if (!File.Exists(dll)) throw new Exception("Assembly-CSharp.dll not found in " + managed);
Environment.SetEnvironmentVariable("BLASPHEMOUS_MANAGED_REFS", managed);
BlasphemousStage.Run(new[] { dll });
UltrawideStage.Run(new[] { dll });
RefreshStage.Run(new[] { dll, managed });
return 0;
