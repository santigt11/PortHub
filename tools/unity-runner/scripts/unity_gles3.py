# Add OpenGL ES 3 programs to Unity 2021/2022 shaders that only have Direct3D 11 ones (Windows builds).
#
# usage: unity_gles3.py <shaderxlat.exe> <work dir> <serialized file or asset bundle> [more files...]
#
# For every Shader object with D3D11 programs (platform 4) and no GLES3 programs (platform 9), each pass's
# D3D11 vertex and fragment programs are translated to GLSL ES 3.0 with Unity's HLSLcc (tools/unity-runner/
# shaderxlat) and stored the way Unity's own GLES3 shaders are: one combined program per keyword variant in
# the vertex program list, and a parameter table with every constant as a plain uniform in "$Globals".
# Unity strips the reflection chunk (RDEF) from its DXBC; it is rebuilt here from Unity's parameter tables.
# Set UNITY_VERSION for files with a stripped version (default 2022.3.4f1). Files are rewritten in place.
import os, sys, struct, subprocess, json, re, itertools
import lz4.block, UnityPy

UnityPy.config.FALLBACK_UNITY_VERSION = os.environ.get('UNITY_VERSION', '2022.3.4f1')
VERSION = 202012090
D3D11, GLES3 = 4, 9
VS_TYPES, PS_TYPES = (15, 16), (17, 18)   # DX11VertexSM40/50, DX11PixelSM40/50
GLES3_TYPE = 4
MAX_PAIRS = 4096                          # cap on vertex x fragment variant pairs per pass


# ---- blob entries -------------------------------------------------------------------------------------------
def read_entries(t, plat):
    pi = t['platforms'].index(plat); blob = bytes(t['compressedBlob'])
    segs = [lz4.block.decompress(blob[o:o + c], uncompressed_size=d)
            for o, c, d in zip(t['offsets'][pi], t['compressedLengths'][pi], t['decompressedLengths'][pi])]
    n = struct.unpack_from('<i', segs[0], 0)[0]
    return [segs[s][o:o + l] for o, l, s in (struct.unpack_from('<3i', segs[0], 4 + 12 * i) for i in range(n))]


def pack_entries(entries, seg_limit=8 << 20):
    # entries -> list of segments; segment 0 starts with the index table (offset, length, segment)
    table_len = 4 + 12 * len(entries)
    segs, idx, cur, cur_seg = [bytearray()], [], table_len, 0
    for e in entries:
        if cur > table_len * (cur_seg == 0) and cur + len(e) > seg_limit:
            segs.append(bytearray()); cur_seg += 1; cur = 0
        idx.append((cur, len(e), cur_seg)); segs[cur_seg] += e; cur += len(e)
    head = struct.pack('<i', len(entries)) + b''.join(struct.pack('<3i', *x) for x in idx)
    segs[0] = bytearray(head) + segs[0]
    return [bytes(s) for s in segs]


def rstr(b, p):
    n = struct.unpack_from('<i', b, p)[0]; s = b[p + 4:p + 4 + n].decode('utf-8', 'replace')
    return s, (p + 4 + n + 3) & ~3


def wstr(s):
    b = s.encode(); return struct.pack('<i', len(b)) + b + b'\0' * ((-len(b)) % 4)


def parse_prog(b):
    ver, ptype, *stats, nkw = struct.unpack_from('<7i', b, 0); p = 28; kws = []
    for _ in range(nkw): s, p = rstr(b, p); kws.append(s)
    cl = struct.unpack_from('<i', b, p)[0]; code = b[p + 4:p + 4 + cl]; p = (p + 4 + cl + 3) & ~3
    return ptype, kws, code, b[p:]


def write_prog(ptype, kws, code, tail):
    out = struct.pack('<7i', VERSION, ptype, 0, 0, 0, 0, len(kws)) + b''.join(wstr(k) for k in kws)
    return out + struct.pack('<i', len(code)) + code + b'\0' * ((-len(code)) % 4) + tail


# Parameter entry: groups (constant buffers; group 0 has no name) and bindings.
# param = dict(name, type, rows, cols, matrix, array, offset); binding = dict(name, kind, index, sampler, dim)
def parse_params(b):
    p = 4; ng = struct.unpack_from('<i', b, p)[0]; p += 4; groups = []
    for _ in range(ng):
        name, p = rstr(b, p); size, np_ = struct.unpack_from('<2i', b, p); p += 8; params = []
        for _ in range(np_):
            pn, p = rstr(b, p); ty, rows, cols, mat, arr, off = struct.unpack_from('<6i', b, p); p += 24
            params.append(dict(name=pn, type=ty, rows=rows, cols=cols, matrix=mat, array=arr, offset=off))
        ns = struct.unpack_from('<i', b, p)[0]; p += 4
        if ns: raise ValueError('struct params not supported')
        groups.append(dict(name=name, size=size, params=params))
    nb = struct.unpack_from('<i', b, p)[0]; p += 4; binds = []
    for _ in range(nb):
        bn, p = rstr(b, p); kind, index = struct.unpack_from('<2i', b, p); p += 8
        d = dict(name=bn, kind=kind, index=index, sampler=0, dim=0)
        if kind == 0: d['sampler'], d['dim'] = struct.unpack_from('<2i', b, p); p += 8
        else: d['sampler'] = struct.unpack_from('<i', b, p)[0]; p += 4
        binds.append(d)
    return groups, binds


def write_params(groups, binds):
    out = struct.pack('<2i', VERSION, len(groups))
    for g in groups:
        out += wstr(g['name']) + struct.pack('<2i', g['size'], len(g['params']))
        for q in g['params']:
            out += wstr(q['name']) + struct.pack('<6i', q['type'], q['rows'], q['cols'], q['matrix'], q['array'], q['offset'])
        out += struct.pack('<i', 0)
    out += struct.pack('<i', len(binds))
    for d in binds:
        out += wstr(d['name']) + struct.pack('<2i', d['kind'], d['index'])
        out += struct.pack('<2i', d['sampler'], d['dim']) if d['kind'] == 0 else struct.pack('<i', d['sampler'])
    return out


# ---- reflection (RDEF) from Unity's parameters ------------------------------------------------------------
SVT = {0: 3, 1: 2, 2: 1, 3: 3, 4: 2, 5: 19}          # Unity param type -> D3D_SHADER_VARIABLE_TYPE
TEXDIM = {2: 4, 3: 8, 4: 9, 5: 5, 6: 10}             # Unity TextureDimension -> D3D_SRV_DIMENSION


def stage_params(entry, common, names):
    # Everything a stage's code can reference: its parameter entry plus the pass's common parameters.
    groups, binds = parse_params(entry)
    cbs = {g['name']: dict(size=g['size'], vars={q['name']: q for q in g['params']}) for g in groups if g['name']}
    cbbind = {d['name']: d['index'] for d in binds if d['kind'] == 1}
    tex = {d['name']: d for d in binds if d['kind'] == 0}
    for cb in common['m_ConstantBuffers']:
        n = names[cb['m_NameIndex']]; c = cbs.setdefault(n, dict(size=cb['m_Size'], vars={}))
        c['size'] = max(c['size'], cb['m_Size'])
        for v in cb['m_VectorParams']:
            c['vars'].setdefault(names[v['m_NameIndex']], dict(name=names[v['m_NameIndex']], type=v['m_Type'], rows=1,
                                 cols=v['m_Dim'], matrix=0, array=v['m_ArraySize'], offset=v['m_Index']))
        for v in cb['m_MatrixParams']:
            c['vars'].setdefault(names[v['m_NameIndex']], dict(name=names[v['m_NameIndex']], type=v['m_Type'],
                                 rows=v['m_RowCount'], cols=v.get('m_ColumnCount', 4), matrix=1, array=v['m_ArraySize'], offset=v['m_Index']))
    for b in common['m_ConstantBufferBindings']: cbbind.setdefault(names[b['m_NameIndex']], b['m_Index'])
    for tp in common['m_TextureParams']:
        n = names[tp['m_NameIndex']]
        tex.setdefault(n, dict(name=n, kind=0, index=tp['m_Index'], sampler=tp['m_SamplerIndex'],
                               dim=(tp['m_Dim'] << 1) | int(tp['m_MultiSampled'])))
    samplers = common.get('m_Samplers', [])   # inline sampler states; unused for GLSL
    return cbs, cbbind, tex, samplers


def build_rdef(cbs, cbbind, tex, samplers, major):
    cbl = [(n, c) for n, c in cbs.items() if n in cbbind]
    strings = bytearray(); soff = {}

    def s(x):
        if x not in soff: soff[x] = len(strings); strings.extend(x.encode() + b'\0')
        return soff[x]
    binds = []
    used_samplers = set()
    for n, d in sorted(tex.items(), key=lambda kv: kv[1]['index']):
        dim, ms = d['dim'] >> 1, d['dim'] & 1
        rd = 6 if (dim == 2 and ms) else TEXDIM.get(dim, 4)
        binds.append((n, 2, 5, rd, 0xFFFFFFFF if not ms else 0, d['index'], 1, 0xC))
        si = d['sampler']
        if 0 <= si < 16 and si not in used_samplers:
            used_samplers.add(si); binds.append(('sampler' + n, 3, 0, 0, 0, si, 1, 0))
    for n, c in cbl: binds.append((n, 0, 0, 0, 0, cbbind[n], 1, 1))
    var_words = 10 if major >= 5 else 6
    # layout: header(28) | bindings | cbs | vars | types | strings
    hdr = 28; boff = hdr; coff = boff + 32 * len(binds); voff = coff + 24 * len(cbl)
    nvars = sum(len(c['vars']) for _, c in cbl); toff = voff + 4 * var_words * nvars
    ntypes = nvars; stroff = toff + 16 * ntypes
    out_b = bytearray(); out_c = bytearray(); out_v = bytearray(); out_t = bytearray()
    for b in binds:
        out_b += struct.pack('<8I', stroff + s(b[0]), *b[1:])
    vi = 0
    for n, c in cbl:
        vs = sorted(c['vars'].values(), key=lambda q: q['offset'])
        out_c += struct.pack('<6I', stroff + s(n), len(vs), voff + 4 * var_words * vi, c['size'], 0, 0)
        for q in vs:
            rows, cols = (q['rows'], q['cols'])
            elems = max(q['array'], 0)
            if q['matrix']: cls = 3; regs = cols; size = 16 * regs * max(elems, 1)
            else: cls = 1 if cols > 1 else 0; size = 16 * (max(elems, 1) - 1) + 4 * cols
            ti = toff + 16 * vi
            out_v += struct.pack('<6I', stroff + s(q['name']), q['offset'], size, 2, ti, 0)
            if var_words == 10: out_v += struct.pack('<4I', 0xFFFFFFFF, 0, 0xFFFFFFFF, 0)
            out_t += struct.pack('<6HI', cls, SVT.get(q['type'], 3), rows, cols, elems, 0, 0)
            vi += 1
    body = struct.pack('<7I', len(cbl), coff if cbl else 0, len(binds), boff, 0, 0x100, stroff + s('shaderxlat'))
    body += out_b + out_c + out_v + out_t + strings
    body += b'\0' * ((-len(body)) % 4)
    return bytes(body)


def dxbc_with_rdef(code, rdef):
    i = code.find(b'DXBC'); size = struct.unpack_from('<I', code, i + 24)[0]; d = code[i:i + size]
    n = struct.unpack_from('<I', d, 28)[0]
    chunks = []
    for k in range(n):
        o = struct.unpack_from('<I', d, 32 + 4 * k)[0]; tag = d[o:o + 4]; ln = struct.unpack_from('<I', d, o + 4)[0]
        if tag != b'RDEF': chunks.append((tag, d[o + 8:o + 8 + ln]))
    chunks.insert(0, (b'RDEF', rdef))
    major = 4
    for tag, body in chunks:
        if tag in (b'SHDR', b'SHEX'): major = (struct.unpack_from('<I', body, 0)[0] >> 4) & 0xF
    head = 32 + 4 * len(chunks); out = bytearray(); offs = []
    for tag, body in chunks:
        offs.append(head + len(out)); out += tag + struct.pack('<I', len(body)) + body
    total = head + len(out)
    return d[:4] + d[4:20] + struct.pack('<III', 1, total, len(chunks)) + b''.join(struct.pack('<I', o) for o in offs) + bytes(out), major


UNSUPPORTED_OPS = {0x9C, 0x9D, 0x9E, 0x9F, 0xA0, 0xA1, 0xA2}   # UAVs, raw/structured buffers, TGSM


def check_supported(code):
    # Structured/raw buffers and UAVs need GLES 3.1 storage buffers; HLSLcc also needs reflection Unity
    # does not keep for them. Such variants are left out.
    i = code.find(b'DXBC'); d = code[i:]
    n = struct.unpack_from('<I', d, 28)[0]
    for k in range(n):
        o = struct.unpack_from('<I', d, 32 + 4 * k)[0]
        if d[o:o + 4] not in (b'SHDR', b'SHEX'): continue
        ln = struct.unpack_from('<I', d, o + 4)[0]; toks = struct.unpack_from(f'<{ln // 4}I', d, o + 8)
        p = 2
        while p < min(len(toks), toks[1]):
            t = toks[p]; op = t & 0x7FF
            if op in UNSUPPORTED_OPS: raise ValueError(f'unsupported declaration 0x{op:x}')
            size = toks[p + 1] if op == 0x35 else (t >> 24) & 0x7F
            if size == 0: break
            p += size


def shader_major(code):
    i = code.find(b'DXBC'); d = code[i:]
    n = struct.unpack_from('<I', d, 28)[0]
    for k in range(n):
        o = struct.unpack_from('<I', d, 32 + 4 * k)[0]
        if d[o:o + 4] in (b'SHDR', b'SHEX'): return (struct.unpack_from('<I', d, o + 8)[0] >> 4) & 0xF
    return 4


# ---- per shader --------------------------------------------------------------------------------------------
def choose(variants, state):
    # variant whose keyword set is the largest subset of the state (Unity picks the closest match)
    best = None
    for v in variants:
        k = set(v['m_KeywordIndices'])
        if k <= state and (best is None or len(k) > len(set(best['m_KeywordIndices']))): best = v
    return best


class ShaderJob:
    def __init__(self, obj, work, tag):
        self.obj = obj; self.t = obj.read_typetree(); self.work = work; self.tag = tag
        self.pairs = {}       # (vs blob, ps blob, pass key) -> job prefix
        self.passes = []      # (pass dict, [(state, vsub, psub)])
        self.reasons = {}     # why variants were left out -> count
        self.skipped = set()  # job prefixes left out before translation

    def plan(self, jobs):
        t = self.t
        if D3D11 not in t['platforms'] or GLES3 in t['platforms']: return False
        self.e4 = read_entries(t, D3D11)
        pf = t['m_ParsedForm']
        for si, ss in enumerate(pf['m_SubShaders']):
            for pj, p in enumerate(ss['m_Passes']):
                pv, pfr = p['progVertex'], p['progFragment']
                if any(p[k]['m_PlayerSubPrograms'] and any(p[k]['m_PlayerSubPrograms']) for k in ('progGeometry', 'progHull', 'progDomain')):
                    continue
                vlist = [(i, s) for i, s in enumerate(pv['m_PlayerSubPrograms'][3] if pv['m_PlayerSubPrograms'] else []) if s['m_GpuProgramType'] in VS_TYPES]
                plist = [(i, s) for i, s in enumerate(pfr['m_PlayerSubPrograms'][3] if pfr['m_PlayerSubPrograms'] else []) if s['m_GpuProgramType'] in PS_TYPES]
                if not vlist or not plist: continue
                vs_vars = [s for _, s in vlist]; ps_vars = [s for _, s in plist]
                states = {frozenset(s['m_KeywordIndices']) for s in vs_vars} | {frozenset(s['m_KeywordIndices']) for s in ps_vars}
                if len(vs_vars) * len(ps_vars) <= MAX_PAIRS:
                    states |= {frozenset(a['m_KeywordIndices']) | frozenset(b['m_KeywordIndices']) for a in vs_vars for b in ps_vars}
                vpbi = dict(zip(range(len(pv['m_PlayerSubPrograms'][3])), pv['m_ParameterBlobIndices'][3]))
                ppbi = dict(zip(range(len(pfr['m_PlayerSubPrograms'][3])), pfr['m_ParameterBlobIndices'][3]))
                vidx = {id(s): i for i, s in vlist}; pidx = {id(s): i for i, s in plist}
                combos = []; seen = set()
                for st in sorted(states, key=lambda x: (len(x), sorted(x))):
                    v = choose(vs_vars, set(st)); f = choose(ps_vars, set(st))
                    if v is None or f is None: continue
                    key = (v['m_BlobIndex'], f['m_BlobIndex'], vpbi[vidx[id(v)]], ppbi[pidx[id(f)]])
                    eff = frozenset(v['m_KeywordIndices']) | frozenset(f['m_KeywordIndices'])
                    if (eff, key) in seen: continue
                    seen.add((eff, key)); combos.append((sorted(eff), v, f, key))
                ctx = dict(names=dict((n, i) for n, i in p['m_NameIndices']))
                names = {i: n for n, i in p['m_NameIndices']}
                for eff, v, f, key in combos:
                    if key in self.pairs: continue
                    pre = os.path.join(self.work, f'{self.tag}_{len(self.pairs)}')
                    self.pairs[key] = pre
                    vcode = parse_prog(self.e4[v['m_BlobIndex']])[2]; fcode = parse_prog(self.e4[f['m_BlobIndex']])[2]
                    try:
                        for code, entry, common, suffix in ((vcode, self.e4[key[2]], pv['m_CommonParameters'], '.vs'),
                                                            (fcode, self.e4[key[3]], pfr['m_CommonParameters'], '.ps')):
                            check_supported(code)
                            sp = stage_params(entry, common, names)
                            dx, _ = dxbc_with_rdef(code, build_rdef(*sp, shader_major(code)))
                            open(pre + suffix, 'wb').write(dx)
                    except ValueError as e:
                        # struct parameters (GPU instancing) or storage buffers: left out, counted as failed
                        self.reasons[str(e)] = self.reasons.get(str(e), 0) + 1
                        self.skipped.add(pre)
                        continue
                    jobs.append(f'{pre}.vs\t{pre}.ps\t{pre}')
                self.passes.append((p, combos))
        return bool(self.passes)

    def finish(self):
        t = self.t; pf = t['m_ParsedForm']; kwnames = pf['m_KeywordNames']
        entries = []; param_ix = {}; failed = 0; made = 0
        for p, combos in self.passes:
            pv, pfr = p['progVertex'], p['progFragment']
            subs = []
            for eff, v, f, key in combos:
                pre = self.pairs[key]
                if not os.path.exists(pre + '.glsl'):
                    failed += 1
                    if pre in self.skipped: continue
                    err = open(pre + '.err', errors='replace').read().strip().splitlines()[:1] if os.path.exists(pre + '.err') else []
                    r = 'translator: ' + (err[0][:120] if err else 'no output')
                    self.reasons[r] = self.reasons.get(r, 0) + 1
                    continue
                glsl = open(pre + '.glsl', 'rb').read()
                if FLIP_Y.search(pf['m_Name']): glsl = flip_y(glsl)
                glsl = fix_shadow_caster(glsl)
                glsl = match_interpolation(glsl)
                if pf['m_Name'] == COLLECTOR: glsl = fix_shadow_collector(glsl)
                glsl = fix_grab_uv(glsl)
                refl = json.load(open(pre + '.json'))
                params = gles_params(refl, glsl.decode('utf-8', 'replace'))
                if params not in param_ix: param_ix[params] = len(entries); entries.append(params)
                tail = parse_prog(self.e4[v['m_BlobIndex']])[3]
                mask = struct.unpack_from('<i', tail, 0)[0] if len(tail) >= 4 else 0
                prog = write_prog(GLES3_TYPE, [kwnames[k] for k in eff], glsl, struct.pack('<2i', mask, 0))
                entries.append(prog)
                subs.append((dict(m_BlobIndex=len(entries) - 1, m_KeywordIndices=list(eff),
                                  m_ShaderRequirements=v['m_ShaderRequirements'] | f['m_ShaderRequirements'],
                                  m_GpuProgramType=GLES3_TYPE), param_ix[params]))
                made += 1
            for sub, pix in subs:
                pv['m_PlayerSubPrograms'][3].append(sub); pv['m_ParameterBlobIndices'][3].append(pix)
            if subs:
                # The program's common parameters are merged into every subprogram, GLES3 ones included, and hold
                # D3D11 constant buffers, which make the player reject the GLES3 parameters. Unity's own
                # multi-platform shaders keep them empty. Clearing them leaves the D3D11 programs incomplete,
                # which does not matter on Android.
                for k in pv['m_CommonParameters']: pv['m_CommonParameters'][k] = []
                # Unity 2022 keeps a keyword mask per stage, and the combined GLES3 program (in the vertex list) needs
                # both. Unity 2021 has one mask per pass, which already covers every stage.
                if 'm_SerializedKeywordStateMask' in pv:
                    m = sorted(set(pv['m_SerializedKeywordStateMask']) | set(pfr['m_SerializedKeywordStateMask']))
                    pv['m_SerializedKeywordStateMask'] = m
                if GLES3 not in p['m_Platforms']:
                    p['m_Platforms'].append(GLES3)
                    p['m_EditorDataHash'].append({f'bytes[{i}]': 0 for i in range(16)})
        if not made: return 0, failed
        segs = pack_entries(entries); blob = bytearray(t['compressedBlob']); offs, cls, dls = [], [], []
        for sg in segs:
            c = lz4.block.compress(sg, store_size=False, mode='high_compression')
            offs.append(len(blob)); cls.append(len(c)); dls.append(len(sg)); blob += c
        t['platforms'].append(GLES3); t['offsets'].append(offs); t['compressedLengths'].append(cls)
        t['decompressedLengths'].append(dls); t['compressedBlob'] = list(blob) if isinstance(t['compressedBlob'], list) else bytes(blob)
        t['stageCounts'].append(1)
        self.obj.save_typetree(t)
        return made, failed


# Unity's Post Processing package flips texture coordinates in its full-screen passes when compiled for D3D
# (UNITY_UV_STARTS_AT_TOP), which turns the picture upside down on GL. Flipping the output position in the
# vertex stage as well makes every pass consistent again. FLIP_Y_SHADERS (a regex) overrides which shaders.
# Passes that take their flip from _UVTransform (Uber, FinalPass) get it from the running player, which already
# knows GL does not flip, so they are left alone.
FLIP_Y = re.compile(os.environ.get('FLIP_Y_SHADERS', r'^Hidden/PostProcessing/'))


def flip_y(glsl):
    v0 = glsl.index(b'#ifdef VERTEX'); v1 = glsl.index(b'#endif\n#ifdef FRAGMENT')
    vs = glsl[v0:v1]
    if b'_UVTransform' in vs: return glsl
    vs = vs.replace(b'void main()', b'void xlat_main()', 1)
    vs += b'void main()\n{\n    xlat_main();\n    gl_Position.y = -gl_Position.y;\n}\n'
    return glsl[:v0] + vs + glsl[v1:]


# Shadow casters compiled for D3D (reversed depth) keep the depth bias only when it is negative and clamp depth
# towards +w (UnityApplyLinearShadowBias). The GL player sends a positive bias and its near plane is -w, so the
# bias is lost (shadow acne) and nothing is clamped. This rewrites both to the GL form: clamp(bias / w, 0, 1) and
# max(-w, z).
SHADOW_BIAS = re.compile(rb'(= unity_LightShadowBias\.x / \w+\.w;\s*(\w+)\.x = )min\(\2\.x, 0\.0\);\s*\2\.x = max\(\2\.x, -1\.0\);')
SHADOW_PANCAKE = re.compile(rb'= min\((\w+)\.w, (\w+(?:\.z)?)\);')


# HLSLcc writes the interpolation qualifier (flat, centroid) only on the fragment input; GLSL ES needs the vertex
# output to carry the same one, or the program fails to link ("interpolation mismatch"). Copy it over.
INTERP_IN = re.compile(rb'^((?:flat|centroid)(?: (?:flat|centroid))*) in ((?:\w+ )*?)(\w+);', re.M)


def match_interpolation(glsl):
    v0 = glsl.index(b'#ifdef VERTEX'); f0 = glsl.index(b'#ifdef FRAGMENT')
    vs, fs = glsl[v0:f0], glsl[f0:]
    for m in INTERP_IN.finditer(fs):
        qual, name = m.group(1), m.group(3)
        vs = re.sub(rb'^(?!' + re.escape(qual) + rb' )out ((?:\w+ )*?' + re.escape(name) + rb';)', lambda v: qual + b' out ' + v.group(1), vs, flags=re.M)
    return glsl[:v0] + vs + fs


def fix_shadow_caster(glsl):
    v0 = glsl.index(b'#ifdef VERTEX'); v1 = glsl.index(b'#endif\n#ifdef FRAGMENT')
    vs = glsl[v0:v1]
    if b'gl_Position.z = unity_LightShadowBias.y' not in vs: return glsl
    vs = SHADOW_BIAS.sub(rb'\1clamp(\2.x, 0.0, 1.0);', vs)
    vs, n = SHADOW_PANCAKE.subn(rb'= max(-\1.w, \2);', vs)
    if n != 1: print('  warning: shadow caster depth clamp not found once (%d)' % n)
    return glsl[:v0] + vs + glsl[v1:]


# GrabPass/screen UVs compiled for D3D use ComputeGrabScreenPos, which scales Y by -1 when UNITY_UV_STARTS_AT_TOP
# is set (baked at compile time). On GL that samples the grabbed picture upside down: BlendModes' Grab/UnifiedGrab
# shaders compute it in the fragment, Sprite Color FX and BlendModes' Extra shaders in the vertex, and the
# glass/refraction variants flip a ComputeScreenPos result with (1, -1) + (0, 1). Only shaders that sample the
# grab texture (_GrabTexture, or BlendModes' shared _BmSharedGT) are touched.
GRAB_FLIP_FRAG = re.compile(rb'(\w+)\.z = \(-\1\.y\) \* 0\.5 \+ 1\.0;')
GRAB_FLIP_VERT = re.compile(rb'(\w+)\.xy = (\w+)\.xy \* vec2\(1\.0, -1\.0\) \+ \2\.ww;')
GRAB_FLIP_SCREEN = re.compile(rb'(\w+)\.xy = (vs_TEXCOORD\d+)\.xy \* vec2\(1\.0, -1\.0\) \+ vec2\(0\.0, 1\.0\);')


def fix_grab_uv(glsl):
    if b'_GrabTexture' not in glsl and b'_BmSharedGT' not in glsl: return glsl
    glsl = GRAB_FLIP_FRAG.sub(rb'\1.z = \1.y * 0.5;', glsl)
    glsl = GRAB_FLIP_VERT.sub(rb'\1.xy = \2.xy * vec2(1.0, 1.0) + \2.ww;', glsl)
    return GRAB_FLIP_SCREEN.sub(rb'\1.xy = \2.xy;', glsl)


# The screen-space shadow pass compiled for D3D also assumes reversed depth in two places: an orthographic
# camera's depth is read as 1 - depth, and a point outside every cascade is pushed to z + 1 so it counts as lit.
# On GL both put points at the wrong depth or in shadow. This switches both to the GL form.
COLLECTOR = 'Hidden/Internal-ScreenSpaceShadows'
NO_CASCADE = re.compile(rb'(\w+) = \(-\w+(?:\.x)?\) \+ (\w+\.z);\s*\1 = \1 \+ 1\.0;')


def fix_shadow_collector(glsl):
    f0 = glsl.index(b'#ifdef FRAGMENT'); fs = glsl[f0:]
    m = re.search(rb'(\w+) = texture(?:Lod)?\(_CameraDepthTexture,', fs)
    if not m: return glsl
    d = re.escape(m.group(1))
    fs = re.sub(rb'= \(-' + d + rb'\.x\) \+ 1\.0;', rb'= ' + m.group(1) + rb'.x;', fs)
    fs = NO_CASCADE.sub(rb'\1 = \2;', fs)
    return glsl[:f0] + fs


def gles_params(refl, glsl):
    # One "$Globals" group with every constant the GLSL declares as a uniform; textures by UNITY_LOCATION.
    consts = {}; texs = {}
    for r in refl:
        if r['k'] == 'const':
            n = r['name']
            if n in consts: continue
            if not re.search(r'uniform\s+(?:\w+\s+)*(?:hlslcc_mtx\d+x\d+)?' + re.escape(n) + r'\b', glsl): continue
            consts[n] = r
        elif r['k'] == 'tex':
            texs.setdefault(r['name'], r)
    params = []; off = 0
    order = sorted(consts.values(), key=lambda r: (not r['matrix'], r['name']))
    for r in order:
        arr = r['array']; n_el = max(arr, 1)
        ty = {3: 0, 2: 5, 19: 5, 1: 2}.get(r['type'], 0)
        params.append(dict(name=r['name'], type=ty, rows=r['rows'], cols=r['cols'], matrix=r['matrix'], array=arr, offset=off))
        off += (16 * max(r['rows'], r['cols']) if r['matrix'] else 16) * n_el
    groups = [dict(name='', size=0, params=[]), dict(name='$Globals', size=off, params=params)]
    binds = [dict(name=n, kind=0, index=r['index'], sampler=r['index'], dim=texdim_unity(r['dim'], r['ms'])) for n, r in sorted(texs.items(), key=lambda kv: kv[1]['index'])]
    binds.append(dict(name='$Globals', kind=1, index=0, sampler=0, dim=0))
    return write_params(groups, binds)


def texdim_unity(hdim, ms):
    # HLSLCC_TEX_DIMENSION -> Unity TextureDimension
    d = {2: 2, 3: 3, 4: 4, 5: 2, 6: 5, 7: 6}.get(hdim, 2)
    return (d << 1) | ms


def run_jobs(exe, jf, jobs):
    # HLSLcc can crash on bytecode it does not expect; the job it died on is skipped and the rest run again.
    while jobs:
        open(jf, 'w').write('\n'.join(jobs) + '\n')
        r = subprocess.run([exe, jf], capture_output=True, text=True)
        if r.stdout.strip(): print(r.stdout.strip()); return
        done = [os.path.exists(j.split('\t')[2] + '.glsl') or os.path.exists(j.split('\t')[2] + '.err') for j in jobs]
        k = done.index(False) if False in done else len(jobs)
        if k == len(jobs): return
        print('  translator crashed on', os.path.basename(jobs[k].split('\t')[2]))
        open(jobs[k].split('\t')[2] + '.err', 'w').write('translator crashed\n')
        jobs = jobs[k + 1:]


def disable_instancing(env):
    # GPU-instancing variants keep their per-instance data in constant buffers of structs, which the translation
    # can't lay out for GLES yet, so none of them get GLES3 programs. An instanced material would then draw its
    # instances with the plain variant (wrong or missing objects). Such materials are switched to normal drawing.
    n = 0
    for o in env.objects:
        if o.type.name != 'Material': continue
        t = o.read_typetree()
        if t.get('m_EnableInstancingVariants'):
            t['m_EnableInstancingVariants'] = False; o.save_typetree(t); n += 1
    return n


def retarget_bundle(bf):
    # The player refuses bundles built for another target; the serialized files inside are marked Android (13).
    n = 0
    for f in bf.files.values():
        if getattr(f, '_m_target_platform', 13) != 13:
            f._m_target_platform = 13; f.mark_changed(); n += 1
    return n


def main():
    exe, work = sys.argv[1], sys.argv[2]; os.makedirs(work, exist_ok=True)
    for fi, path in enumerate(sys.argv[3:]):
        env = UnityPy.load(path); jobs = []; sj = []
        top = list(env.files.values())[0]
        bundle = type(top).__name__ == 'BundleFile'
        for oi, o in enumerate(o for o in env.objects if o.type.name == 'Shader'):
            j = ShaderJob(o, work, f'f{fi}_{oi}_{o.path_id & 0xffffffff:x}')
            if j.plan(jobs): sj.append(j)
        retargeted = retarget_bundle(top) if bundle else 0
        uninstanced = disable_instancing(env)
        if not sj and not retargeted and not uninstanced: print(path, ': no D3D11-only shaders'); continue
        if jobs: run_jobs(exe, os.path.join(work, f'jobs{fi}.txt'), jobs)
        tot = bad = 0
        for j in sj:
            made, failed = j.finish(); tot += made; bad += failed
            if failed or j.reasons:
                print('  ', j.t['m_ParsedForm']['m_Name'], ':', failed, 'variants failed;',
                      '; '.join(f'{r} x{n}' for r, n in sorted(j.reasons.items(), key=lambda kv: -kv[1])))
        # Bundles are written back LZ4-compressed in chunks (directory and blocks at the start, aligned), which
        # the player can load straight from storage.
        data = top.save(packer=(0x242, 2)) if bundle else top.save()
        open(path, 'wb').write(data)
        print(path, ':', len(sj), 'shaders,', tot, 'GLES3 variants,', bad, 'failed', '(bundle retargeted)' if retargeted else '',
              f'({uninstanced} materials without GPU instancing)' if uninstanced else '')
        if not os.environ.get('KEEP_WORK'):   # KEEP_WORK=1 keeps the DXBC/GLSL files for debugging
            for f in os.listdir(work):
                if f.startswith(f'f{fi}_'): os.remove(os.path.join(work, f))


if __name__ == '__main__':
    main()
