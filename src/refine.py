import struct, sys, collections

PAGE = 4096

def read_pages(path):
    data = open(path, 'rb').read()
    return [data[i:i+PAGE] for i in range(0, len(data) - PAGE + 1, PAGE)]

def u32(b, o): return struct.unpack_from('<I', b, o)[0]
def u64(b, o): return struct.unpack_from('<Q', b, o)[0]

def page_data(p):
    commit = u64(p, 8)
    if commit == 0: return b''
    area = p[16:PAGE]
    if commit <= len(area): return area[:commit]
    return area + area[:commit - len(area)]

def records(path):
    out = []
    for pg in read_pages(path):
        d = page_data(pg)
        o = 0
        while o + 4 <= len(d):
            hdr = u32(d, o); tl = hdr & 31; td = hdr >> 5
            if tl == 29:
                if td == 0: break
                total = 4 + u32(d, o+4); data = False
            elif tl in (30, 31):
                total = 8; data = False
            elif tl == 0:
                total = 4 + u32(d, o+4); data = True
            else:
                total = 4 + tl*4; data = True
            if total < 4 or o + total > len(d): break
            if data and total >= 8:
                p = o + 4
                typ = u32(d, p) & 0xffff
                pid = struct.unpack_from('<i', d, p+4)[0]
                out.append((typ, pid, total, d, p))
            o += total
    return out

def fields(d, p):
    return u64(d,p+8), u64(d,p+16), u64(d,p+24), u64(d,p+32)

def analyzer(path):
    recs = records(path)
    print(f'== {path} ==')
    # per pid/site/size groups
    groups = collections.defaultdict(list)
    for typ, pid, total, d, p in recs:
        if total == 52:
            site, ptr, req, alloc = fields(d, p)
            groups[(pid, site, req, alloc)].append(ptr)
    for (pid, site, req, alloc), ptrs in sorted(groups.items(), key=lambda kv:-len(kv[1]))[:6]:
        for mask, label in ((0x1fff, '8K/order1'), (0x3fff, '16K/order2'), (0xfff, '4K/order0')):
            cnt = collections.Counter(p & ~mask for p in ptrs)
            hist = collections.Counter(cnt.values())
            print(f'  pid={pid} site={site:#x} req={req:#x} alloc={alloc:#x} n={len(ptrs)} '
                  f'{label}: max_obj={max(cnt.values())} hist={dict(sorted(hist.items()))}')
        print(f'    ptr range {min(ptrs):#x} .. {max(ptrs):#x}')

    # walk sequentially, last page_alloc pfn, and report base for the FIRST timer alloc after each alloc
    last_pfn = None; last_order = None
    bases = collections.Counter(); order_hist = collections.Counter()
    prev_was_palloc = False
    for typ, pid, total, d, p in recs:
        if total == 36:
            pfn = u64(d,p+8); order = u32(d,p+16)
            last_pfn = pfn; last_order = order; prev_was_palloc = True; order_hist[order]+=1
        elif total == 52:
            site, ptr, req, alloc = fields(d,p)
            if req >= 0x100 and prev_was_palloc and last_pfn is not None:
                mask = (PAGE << last_order) - 1
                base = (ptr & ~mask) - (last_pfn << 12)
                bases[(base, last_order)] += 1
                prev_was_palloc = False
    print('  first-alloc-after-page_alloc bases:')
    for (base, order), n in bases.most_common(6):
        print(f'    base={base:#x} order={order} n={n}')
    print(f'  page_alloc order hist: {dict(order_hist)}')

for p in sys.argv[1:]:
    analyzer(p)
