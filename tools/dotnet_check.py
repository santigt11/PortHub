#!/usr/bin/env python3
"""Tells which framework a .NET game is made with, and what native libraries it calls, from its own files.

    python tools/dotnet_check.py <game folder, or a folder with games> [...] [--json]

FNA and MonoGame for OpenGL can run on Android with a .NET runner. XNA and MonoGame for DirectX only work on Windows; such a game
sometimes has another build that doesn't (a Linux or macOS one, or a beta branch). Native libraries have to exist for Android too.
The app does the same check before a setup (DotNetFile.kt).

Only reads the files. Standard library only.
"""
import argparse, json, os, struct
from concurrent.futures import ThreadPoolExecutor

ORDER = ["FNA", "MonoGame for OpenGL", "MonoGame for DirectX", "XNA"]


def parse(p):
    """The metadata of a .NET program or library (ECMA-335, II.24); None for anything else."""
    with open(p,'rb') as f:
        if f.read(2)!=b'MZ': return None
        f.seek(0x3c); pe=struct.unpack('<I',f.read(4))[0]; f.seek(pe); h=f.read(24)
        if h[:4]!=b'PE\0\0': return None
        mach,ns=struct.unpack_from('<HH',h,4); osz=struct.unpack_from('<H',h,20)[0]; opt=f.read(osz)
        if len(opt)<2: return None
        plus=struct.unpack_from('<H',opt)[0]==0x20b; dd=112 if plus else 96
        if len(opt)<dd+15*8: return None
        clr=struct.unpack_from('<II',opt,dd+14*8)
        secs=[struct.unpack_from('<8sIIII',f.read(40)) for _ in range(ns)]
        if not clr[0]: return None
        def off(r):
            for _,vs,va,rs,ro in secs:
                if va<=r<va+max(vs,rs): return ro+r-va
        f.seek(off(clr[0])); cli=f.read(72); mr,ms,fl=struct.unpack_from('<III',cli,8)
        f.seek(off(mr)); m=f.read(ms)
    vl=struct.unpack_from('<I',m,12)[0]; q=16+vl; n=struct.unpack_from('<H',m,q+2)[0]; q+=4; st={}
    for _ in range(n):
        o,s=struct.unpack_from('<II',m,q); e=m.index(b'\0',q+8); st[m[q+8:e].decode()]=(o,s); q=q+8+((e-q-8)//4+1)*4
    S=m[st['#Strings'][0]:][:st['#Strings'][1]]
    name=lambda i:S[i:S.index(b'\0',i)].decode('utf8','replace')
    t=st.get('#~') or st['#-']; b=m[t[0]:t[0]+t[1]]; hs=b[6]; valid=struct.unpack_from('<Q',b,8)[0]; q=24; rows={}
    for i in range(64):
        if valid>>i&1: rows[i]=struct.unpack_from('<I',b,q)[0]; q+=4
    if hs&0x40: q+=4
    s=4 if hs&1 else 2; g=4 if hs&2 else 2; bl=4 if hs&4 else 2
    R=lambda i:rows.get(i,0); ix=lambda i:4 if R(i)>65535 else 2
    cx=lambda bits,*ts:4 if max(R(x) for x in ts)>=1<<(16-bits) else 2
    tdr=cx(2,2,1,27); hca=cx(5,6,4,1,2,8,9,10,0,14,23,20,17,26,27,32,35,38,39,40,42,44,43); 
    W={0:2+s+3*g,1:cx(2,0,26,35,1)+2*s,2:4+2*s+tdr+ix(4)+ix(6),3:ix(4),4:2+s+bl,5:ix(6),6:8+s+bl+ix(8),7:ix(8),8:4+s,9:ix(2)+tdr,
       10:cx(3,2,1,26,6,27)+s+bl,11:2+cx(2,4,8,23)+bl,12:hca+cx(3,6,10)+bl,13:cx(1,4,8)+bl,14:2+cx(2,2,6,32)+bl,15:6+ix(2),16:4+ix(4),17:bl,
       18:ix(2)+ix(20),19:ix(20),20:2+s+tdr,21:ix(2)+ix(23),22:ix(23),23:2+s+bl,24:2+ix(6)+cx(1,20,23),25:ix(2)+2*cx(1,6,10),26:s,27:bl,
       28:2+cx(1,4,6)+s+ix(26),29:4+ix(4),30:8,31:4,32:16+bl+2*s,33:4,34:12,35:12+2*bl+2*s}
    at={}
    for i in sorted(rows):
        if i>35: break
        at[i]=q; q+=W[i]*rows[i]
    get=lambda o,w:struct.unpack_from('<I' if w==4 else '<H',b,o)[0]
    refs=[(name(get(at[35]+k*W[35]+12+bl,s)),'.'.join(map(str,struct.unpack_from('<HHHH',b,at[35]+k*W[35])))) for k in range(R(35))]
    mods=[name(get(at[26]+k*W[26],s)) for k in range(R(26))]
    kind='x64' if plus and mach==0x8664 else 'arm64' if mach==0xaa64 else 'x86' if fl&2 and not fl&0x20000 else 'any'
    return dict(kind=kind,il=bool(fl&1),refs=refs,mods=sorted(set(mods)))


def safe(path):
    try:
        return parse(path)
    except (OSError, ValueError, struct.error, KeyError, IndexError, TypeError):
        return None


def check(folder):
    names = {n.lower(): n for n in os.listdir(folder) if os.path.isfile(os.path.join(folder, n))}
    get = lambda low: safe(os.path.join(folder, names[low])) if low in names else None
    found = []
    for low in sorted(n for n in names if n.endswith(".exe")):
        # Newer .NET games have a small program next to a library of the same name with the game in it.
        a = get(low) or get(low[:-4] + ".dll")
        if not a:
            continue
        uses = {n for n, _ in a["refs"]}
        mono = next((n for n in uses if n.startswith("MonoGame.Framework")), None)
        if "FNA" in uses:
            kind = "FNA"
        elif mono:
            lib = get(mono.lower() + ".dll")
            dx = ".Windows" in mono or lib and any(n.startswith("SharpDX") for n, _ in lib["refs"])
            kind = "MonoGame for DirectX" if dx else "MonoGame for OpenGL"
        elif any(n.startswith("Microsoft.Xna.Framework") for n in uses):
            kind = "FNA" if "fna.dll" in names else "XNA"
        else:
            continue
        found.append((ORDER.index(kind), kind, names[low], a))
    if not found:
        return None
    _, kind, program, a = min(found, key=lambda f: f[0])
    native = set(a["mods"])
    for low in names:
        if low.endswith(".dll") and not low.startswith(("system.", "microsoft.")):
            b = get(low)
            native |= set(b["mods"]) if b else set()
    return {"game": os.path.basename(os.path.normpath(folder)), "framework": kind, "program": program, "machine code": not a["il"], "native": sorted(native)}


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("folders", nargs="+")
    p.add_argument("--json", action="store_true")
    args = p.parse_args()
    games = []
    for f in args.folders:
        inside = [e.path for e in os.scandir(f) if e.is_dir()]
        games += [f] if check(f) else inside
    with ThreadPoolExecutor(8) as pool:
        results = [r for r in pool.map(check, games) if r]
    if args.json:
        print(json.dumps(results, indent=1))
        return
    for r in results:
        print(f"{r['game']}: {r['framework']} ({r['program']})" + (", with machine code of its own" if r["machine code"] else ""))
        if r["native"]:
            print("  native: " + ", ".join(r["native"]))


if __name__ == "__main__":
    main()
