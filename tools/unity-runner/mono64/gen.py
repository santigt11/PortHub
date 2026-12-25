# Writes forward.S: every il2cpp_* function the engine looks up (api.txt) that bridge.c doesn't define is a
# jump to the Mono function that does the same. gen.py <api list> <names Mono exports> <bridge.c> <out> [--optional]
# With --optional (the 2017 runtime), a function this Mono lacks becomes a stub that returns 0 instead of failing:
# the 2017 player does not call the newer API it is missing.
import re, sys
args = sys.argv[1:]
optional = '--optional' in args
args = [a for a in args if a != '--optional']
api, mono = (open(p).read().split() for p in args[0:2])
src = open(args[2]).read(); mono = set(mono)
own = {m.group(1) for m in re.finditer(r'EXPORT [^;{]*?\b(il2cpp_\w+)\(', src)} | {'il2cpp_' + n for n in re.findall(r'NONE\((\w+)\)', src)}
out, missing = [], []
for n in api:
    if n in own: continue
    b = n[7:]
    t = next((p + b for p in ('mono_', 'mono_unity_', 'unity_mono_') if p + b in mono), None)
    if not t:
        if optional: out.append(f'.globl {n}\n.type {n}, %function\n{n}: mov x0, #0\n\tret\n'); continue
        missing.append(n); continue
    out.append(f'.globl {n}\n.type {n}, %function\n{n}: b {t}\n')
open(args[3], 'w', newline='\n').write('.text\n' + ''.join(out) + '.section .note.GNU-stack,"",%progbits\n')
print(f'{len(api)} functions: {len(own & set(api))} written, {len(out)} forwarded' + (f', MISSING {missing}' if missing else ''))
sys.exit(bool(missing))
