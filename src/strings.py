import re, sys

keys = [b'magisk', b'selinux', b'enforce', b'permissive', b'mount', b'cap_',
        b'cred', b'exploit', b'cheese', b'pancake', b'fugu', b'zygote',
        b'/data/adb', b'setuid', b'setgid', b'nsenter', b'insmod']

for path in sys.argv[1:]:
    print('=====', path)
    data = open(path, 'rb').read()
    done = set()
    for m in re.finditer(rb'[\x20-\x7e]{5,}', data):
        t = m.group().decode('latin1')
        low = t.lower()
        if any(k.decode() in low for k in keys) and t not in done:
            done.add(t)
            print(t)
