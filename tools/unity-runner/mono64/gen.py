# Writes forward.S: every il2cpp_* function the engine looks up (api.txt) that bridge.c doesn't define is a
# jump to the Mono function that does the same. gen.py <api list> <names Mono exports> <bridge.c> <out>
import re, sys
api, mono = (open(p).read().split() for p in sys.argv[1:3])
src = open(sys.argv[3]).read(); mono = set(mono)
own = {m.group(1) for m in re.finditer(r'EXPORT [^;{]*?\b(il2cpp_\w+)\(', src)} | {'il2cpp_' + n for n in re.findall(r'NONE\((\w+)\)', src)}
out, missing = [], []
for n in api:
    if n in own: continue
    b = n[7:]
    t = next((p + b for p in ('mono_', 'mono_unity_', 'unity_mono_') if p + b in mono), None)
    if not t: missing.append(n); continue
    out.append(f'.globl {n}\n.type {n}, %function\n{n}: b {t}\n')
open(sys.argv[4], 'w', newline='\n').write('.text\n' + ''.join(out) + '.section .note.GNU-stack,"",%progbits\n')
print(f'{len(api)} functions: {len(own & set(api))} written, {len(out)} forwarded' + (f', MISSING {missing}' if missing else ''))
sys.exit(bool(missing))
