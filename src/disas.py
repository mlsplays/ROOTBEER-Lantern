import sys, struct
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM

path = sys.argv[1]
want = set(sys.argv[2:])
d = open(path, 'rb').read()

e = struct.unpack_from('<16sHHIQQQIHHHHHH', d, 0)
(_, etype, emach, ever, entry, phoff, shoff, flags, ehsize, phentsize, phnum, shentsize, shnum, shstrndx) = e
sh = []
for i in range(shnum):
    off = shoff + i * shentsize
    name, typ, fl, addr, offset, size, link, info, align, entsize = struct.unpack_from('<IIQQQQIIQQ', d, off)
    sh.append(dict(name=name, typ=typ, addr=addr, off=offset, size=size, link=link, entsize=entsize))
shstr = sh[shstrndx]
def sname(n):
    s = shstr['off'] + n; e2 = d.index(b'\0', s); return d[s:e2].decode('latin1')
for s in sh:
    s['sname'] = sname(s['name'])

# find symtab
syms = {}
for s in sh:
    if s['sname'] == '.symtab':
        strtab = sh[s['link']]
        st = d[strtab['off']:strtab['off'] + strtab['size']]
        n = s['size'] // s['entsize']
        for j in range(n):
            no, info, other, shndx, val, sz = struct.unpack_from('<IBBHQQ', d, s['off'] + j * s['entsize'])
            try:
                e2 = st.index(b'\0', no)
            except ValueError:
                continue
            nm = st[no:e2].decode('latin1')
            if nm:
                syms[nm] = (val, sz, shndx)

def sec_of(addr):
    for s in sh:
        if s['addr'] <= addr < s['addr'] + s['size'] and s['typ'] in (1, 2):
            return s
    return None

md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
md.detail = False

def disas(name):
    if name not in syms:
        print('!! missing', name); return
    val, sz, shndx = syms[name]
    s = sec_of(val)
    print('\n===== %s  @0x%x size=%d =====' % (name, val, sz))
    if not s:
        print('  (no section)'); return
    base = s['off'] + (val - s['addr'])
    code = d[base:base + (sz if sz else 256)]
    for ins in md.disasm(code, val):
        print('  %08x  %-8s %s' % (ins.address, ins.mnemonic, ins.op_str))

for n in sys.argv[2:]:
    disas(n)
