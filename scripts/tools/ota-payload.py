#!/usr/bin/env python3
"""Read an A/B OTA payload (payload.bin, or an OTA zip holding one). Standard library only.

  ota-payload.py list    <ota.zip|payload.bin>
      every partition: size and SHA-256 of the image the update writes
  ota-payload.py extract <ota.zip|payload.bin> <out dir> [partition ...]
      write the images of a FULL payload (REPLACE/REPLACE_BZ/REPLACE_XZ/ZERO/DISCARD operations)
      and check each against the SHA-256 the payload itself carries
  ota-payload.py check   <ota.zip|payload.bin> <dir with <partition>.img> [partition ...]
      exit 1 unless each named partition (default: every .img in dir) is in the payload with
      exactly that image's size and SHA-256

Used for the stock firmware (lk, tee, md1img...): extracted from Bigme's own full OTA, and checked
in every update zip we build, so an update always writes a complete slot (docs/lessons-learned.md).
"""
import bz2
import hashlib
import lzma
import os
import struct
import sys
import zipfile

# update_engine/update_metadata.proto (only the fields read here)
REPLACE, REPLACE_BZ, ZERO, DISCARD, REPLACE_XZ = 0, 1, 6, 7, 8
CHUNK = 1024 * 1024
OP_NAMES = {0: "REPLACE", 1: "REPLACE_BZ", 2: "MOVE", 3: "BSDIFF", 4: "SOURCE_COPY",
            5: "SOURCE_BSDIFF", 6: "ZERO", 7: "DISCARD", 8: "REPLACE_XZ", 9: "PUFFDIFF",
            10: "BROTLI_BSDIFF", 11: "ZUCCHINI", 12: "LZ4DIFF_BSDIFF", 13: "LZ4DIFF_PUFFDIFF",
            14: "REPLACE_ZSTD"}


def varint(b, i):
    v = s = 0
    while True:
        c = b[i]
        i += 1
        v |= (c & 0x7F) << s
        s += 7
        if c < 0x80:
            return v, i


def fields(b):
    """Protobuf wire format -> list of (field number, value). Length-delimited values are bytes."""
    out, i = [], 0
    while i < len(b):
        key, i = varint(b, i)
        f, t = key >> 3, key & 7
        if t == 0:
            v, i = varint(b, i)
        elif t == 1:
            v, i = b[i:i + 8], i + 8
        elif t == 2:
            n, i = varint(b, i)
            v, i = b[i:i + n], i + n
        elif t == 5:
            v, i = b[i:i + 4], i + 4
        else:
            raise ValueError(f"unsupported wire type {t}")
        out.append((f, v))
    return out


def one(fs, n, default=None):
    for f, v in fs:
        if f == n:
            return v
    return default


def many(fs, n):
    return [v for f, v in fs if f == n]


class Payload:
    def __init__(self, path):
        self._zip = None
        if zipfile.is_zipfile(path):
            self._zip = zipfile.ZipFile(path)
            info = self._zip.getinfo("payload.bin")
            if info.compress_type != zipfile.ZIP_STORED:
                raise ValueError("payload.bin is compressed inside the zip")
            self._f = open(path, "rb")
            self._f.seek(info.header_offset)
            hdr = self._f.read(30)
            n, m = struct.unpack("<HH", hdr[26:30])
            self._base = info.header_offset + 30 + n + m
        else:
            self._f = open(path, "rb")
            self._base = 0
        self._f.seek(self._base)
        magic, version, manifest_size = struct.unpack(">4sQQ", self._f.read(20))
        if magic != b"CrAU" or version != 2:
            raise ValueError(f"not a version 2 payload ({magic!r}, {version})")
        sig_size, = struct.unpack(">I", self._f.read(4))
        manifest = fields(self._f.read(manifest_size))
        self.block_size = one(manifest, 3, 4096)
        self.data_start = self._base + 24 + manifest_size + sig_size
        self.partitions = {}
        for p in many(manifest, 13):
            pf = fields(p)
            name = one(pf, 1).decode()
            new = fields(one(pf, 7, b""))
            self.partitions[name] = {
                "size": one(new, 1, 0),
                "sha256": (one(new, 2, b"") or b"").hex(),
                "delta": one(pf, 6) is not None,
                "ops": [fields(o) for o in many(pf, 8)],
            }

    def read(self, off, n):
        self._f.seek(self.data_start + off)
        return self._f.read(n)

    def extract(self, name, out_path):
        p = self.partitions[name]
        if p["delta"]:
            raise ValueError(f"{name}: delta partition, only full payloads can be extracted")
        bs = self.block_size
        with open(out_path, "wb") as out:
            out.truncate(p["size"])
            for op in p["ops"]:
                t = one(op, 1, 0)
                extents = [fields(e) for e in many(op, 6)]
                if t in (ZERO, DISCARD):
                    zeros = memoryview(b"\0" * CHUNK)
                    for e in extents:
                        out.seek(one(e, 1, 0) * bs)
                        rem = one(e, 2, 0) * bs
                        while rem > 0:
                            step = min(rem, CHUNK)
                            out.write(zeros[:step])
                            rem -= step
                    continue
                if t not in (REPLACE, REPLACE_BZ, REPLACE_XZ):
                    raise ValueError(f"{name}: operation {OP_NAMES.get(t, t)} not supported")
                blob = self.read(one(op, 2, 0), one(op, 3, 0))
                want = one(op, 8)
                if want is not None and hashlib.sha256(blob).digest() != want:
                    raise ValueError(f"{name}: operation data hash mismatch")
                data = blob if t == REPLACE else bz2.decompress(blob) if t == REPLACE_BZ else lzma.decompress(blob)
                pos = 0
                for e in extents:
                    n = one(e, 2, 0) * bs
                    out.seek(one(e, 1, 0) * bs)
                    out.write(data[pos:pos + n])
                    pos += n
        got = sha256_file(out_path)
        if got != p["sha256"]:
            raise ValueError(f"{name}: extracted image hash {got} != payload's {p['sha256']}")
        return got


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(CHUNK), b""):
            h.update(chunk)
    return h.hexdigest()


def main(argv):
    if len(argv) < 2 or argv[0] not in ("list", "extract", "check") or (
        argv[0] in ("extract", "check") and len(argv) < 3
    ):
        print(__doc__, file=sys.stderr, end="")
        return 2
    cmd, pl = argv[0], Payload(argv[1])
    if cmd == "list":
        for name, p in pl.partitions.items():
            kind = "delta" if p["delta"] else "full"
            print(f"{name:20} {p['size']:>12} {kind:5} {p['sha256']}")
        return 0
    out = argv[2]
    names = argv[3:]
    if cmd == "extract":
        os.makedirs(out, exist_ok=True)
        for name in names or list(pl.partitions):
            print(f"{name}.img {pl.extract(name, os.path.join(out, name + '.img'))}")
        return 0
    names = names or sorted(f[:-4] for f in os.listdir(out) if f.endswith(".img"))
    bad = 0
    for name in names:
        img = os.path.join(out, name + ".img")
        p = pl.partitions.get(name)
        if p is None:
            print(f"FAIL {name}: not in the payload")
            bad = 1
        else:
            got_sz = os.path.getsize(img)
            got_sha = sha256_file(img)
            if p["size"] != got_sz or p["sha256"] != got_sha:
                print(f"FAIL {name}: payload has {p['size']} bytes {p['sha256']}, expected "
                      f"{got_sz} bytes {got_sha}")
                bad = 1
            else:
                print(f"ok {name} {p['sha256']}")
    return bad


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
