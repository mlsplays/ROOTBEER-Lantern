import zipfile, sys

path = sys.argv[1]
z = zipfile.ZipFile(path)
names = z.namelist()
print('entries', len(names))
for n in names:
    i = z.getinfo(n)
    if any(k in n.lower() for k in ('libmagisk', 'libbusybox', 'stub.apk',
                                    'androidmanifest', 'meta-inf/', 'assets/')):
        print('%10d  %s' % (i.file_size, n))
