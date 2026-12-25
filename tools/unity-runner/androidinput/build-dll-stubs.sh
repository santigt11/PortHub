#!/bin/sh
# Builds PortHub.AndroidInput.dll without any game or Unity files: Unity's engine and the Input System package are
# replaced by PortHub's reference stubs (stubs/), and the framework by .NET Framework 4.x reference assemblies (same
# names, versions and keys as the Mono profile of Unity 2019+). This is the build PortHub ships.
# usage: build-dll-stubs.sh <dir with mscorlib.dll, System.dll> <out.dll>
#   e.g. "C:/Program Files (x86)/Reference Assemblies/Microsoft/Framework/.NETFramework/v4.7.1", or the
#   "build/.NETFramework/v4.7.1" folder of the Microsoft.NETFramework.ReferenceAssemblies.net471 NuGet package
set -e
FW="$1"; OUT="$2"; HERE="$(cd "$(dirname "$0")" && pwd)"
CSC="$(ls -d "$(dirname "$(command -v dotnet)")"/sdk/*/Roslyn/bincore/csc.dll | tail -1)"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
cs() { dotnet "$CSC" -nologo -nostdlib -noconfig -optimize+ -langversion:7.3 -nowarn:1701,1702 -r:"$FW/mscorlib.dll" "$@"; }
cs -target:library -out:"$TMP/UnityEngine.CoreModule.dll" "$HERE/stubs/CoreModule.cs"
cs -target:library -out:"$TMP/Unity.InputSystem.dll" -r:"$TMP/UnityEngine.CoreModule.dll" "$HERE/stubs/InputSystem.cs"
cs -target:library -out:"$OUT" -r:"$FW/System.dll" -r:"$TMP/UnityEngine.CoreModule.dll" -r:"$TMP/Unity.InputSystem.dll" \
  "$HERE"/*.cs
