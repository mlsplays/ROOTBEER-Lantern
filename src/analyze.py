import struct, sys, collections

PAGE = 4096

def read_pages(path):
    data = open(path, 'rb').read()
    return [data[i:i+PAGE] for i in range(0, len(data) - PAGE + 1, PAGE)]

def u32(b, o):
    return struct.unpack_from('<I', b, o)[0]

def u64(b, o):
    return struct.unpack_from('<Q', b, o)[0]

def page_data(p):
    commit = u64(p, 8)
    if commit == 0:
        return b''
    area = p[16:PAGE]
    if commit <= len(area):
        return area[:commit]
    # wrapped within the page
    rem = commit - len(area)
    return area + area[:rem]

def records(path):
    out = []
    for pg in read_pages(path):
        d = page_data(pg)
        o = 0
        while o + 4 <= len(d):
            hdr = u32(d, o)
            tl = hdr & 31
            td = hdr >> 5
            if tl == 29:
                if td == 0:
                    break
                total = 4 + u32(d, o+4)
                data = False
            elif tl == 30 or tl == 31:
                total = 8
                data = False
            elif tl == 0:
                total = 4 + u32(d, o+4)
                data = True
            else:
                total = 4 + tl*4
                data = True
            if total < 4 or o + total > len(d):
                break
            if data and total >= 8:
                p = o + 4
                typ = u32(d, p) & 0xffff
                pid = struct.unpack_from('<i', d, p+4)[0]
                out.append((typ, pid, total, d, p))
            o += total
    return out

def fields(d, p):
    # kmem_cache_alloc payload
    site = u64(d, p+8)
    ptr = u64(d, p+16)
    req = u64(d, p+24)
    alloc = u64(d, p+32)
    gfp = u32(d, p+40)
    return site, ptr, req, alloc, gfp

def page_fields(d, p):
    pfn = u64(d, p+8)
    order = u32(d, p+16)
    gfp = u32(d, p+20)
    mig = u32(d, p+24)
    return pfn, order, gfp, mig

def main(path):
    recs = records(path)
    print(f'== {path}: {len(recs)} records ==')
    hl = collections.Counter()
    for typ, pid, total, d, p in recs:
        hl[(typ, total)] += 1
    for (typ, total), n in hl.most_common(12):
        print(f'  type={typ:5d} len={total:3d} n={n}')
    print('  -- kmem_cache_alloc groups --')
    groups = collections.defaultdict(list)
    for typ, pid, total, d, p in recs:
        if total == 52:
            site, ptr, req, alloc, gfp = fields(d, p)
            groups[(site, req, alloc)].append((pid, ptr, gfp))
    for (site, req, alloc), v in sorted(groups.items(), key=lambda kv: -len(kv[1]))[:12]:
        print(f'  site={site:#x} low21={site & 0x1fffff:#x} req={req:#x} alloc={alloc:#x} n={len(v)} pid={v[0][0]} ptr0={v[0][1]:#x} ptrN={v[-1][1]:#x}')
    print('  -- page alloc/free orders --')
    for want_len, name in ((36, 'alloc'), (28, 'free')):
        cnt = collections.Counter()
        for typ, pid, total, d, p in recs:
            if total == want_len:
                pfn, order, gfp, mig = page_fields(d, p)
                cnt[(order, gfp & 0xffffff)] += 1
        for (order, gfp), n in cnt.most_common(10):
            print(f'  {name}: order={order} gfp={gfp:#x} n={n}')

    # calibration: pair each 52-byte alloc with the last few page-allocs
    recent = []
    hist = collections.Counter()
    for typ, pid, total, d, p in recs:
        if total == 36:
            pfn, order, gfp, mig = page_fields(d, p)
            recent.append((pfn, order))
            if len(recent) > 8:
                recent.pop(0)
        elif total == 52:
            site, ptr, req, alloc, gfp = fields(d, p)
            if req >= 0x100:  # likely k_itimer, not sigqueue
                for pfn, order in recent:
                    slab_mask = (PAGE << order) - 1
                    base = (ptr & ~slab_mask) - (pfn << 12)
                    hist[(base, order)] += 1
    print('  -- base calibration (req>=0x100) --')
    for (base, order), n in hist.most_common(10):
        print(f'  base={base:#x} order={order} n={n}')

if __name__ == '__main__':
    for p in sys.argv[1:]:
        main(p)
