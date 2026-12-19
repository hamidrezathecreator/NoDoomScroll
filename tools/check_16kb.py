#!/usr/bin/env python3
"""Fail if any 64-bit native library in an APK/AAB has a LOAD segment aligned below 16 KB.
Also looks inside libpybundle.so, the tar archive where p4a packs Python extension modules."""
import io
import struct
import sys
import tarfile
import zipfile


def bad_alignment(data):
    if data[:4] != b"\x7fELF" or data[4] != 2:  # 64-bit ELF only
        return False
    phoff = struct.unpack_from("<Q", data, 32)[0]
    size, count = struct.unpack_from("<HH", data, 54)
    for i in range(count):
        base = phoff + i * size
        if struct.unpack_from("<I", data, base)[0] == 1:  # PT_LOAD
            if struct.unpack_from("<Q", data, base + 48)[0] < 16384:
                return True
    return False


def libraries(path):
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if not name.endswith(".so"):
                continue
            data = z.read(name)
            if data[:4] == b"\x7fELF":
                yield name, data
                continue
            with tarfile.open(fileobj=io.BytesIO(data)) as tar:
                for m in tar:
                    if m.isfile() and ".so" in m.name:
                        yield f"{name}!{m.name}", tar.extractfile(m).read()


def main(path):
    found = list(libraries(path))
    bad = [n for n, d in found if bad_alignment(d)]
    for n in bad:
        print("NOT 16 KB:", n)
    print(f"{len(found)} libraries checked, {len(bad)} failed")
    return 1 if bad or not found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
