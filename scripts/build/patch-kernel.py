#!/usr/bin/env python3
"""Apply reproducible binary patches to the prebuilt HiBreak Pro 4.19.191 kernel (Image.gz).

Patches:
  1. Remove redundant 20 ms cold-start spin-wait in update_and_active_soft_pipe
     (0x7ca280: b.gt 0x7ca2b8 -> b 0x7ca2b8, cc010054 -> 0e000014).
     papyrus_hw_power_req() already polls TPS65185 PWR_GOOD == 0xfa until all 5 HV rails
     regulate before returning, so this 20 ms busy-wait only added ~19 ms cold-start latency
     to every wake-from-idle e-ink update (tap, scroll start, page turn) without affecting
     waveform drive or ghosting.

Usage:
  patch-kernel.py <kernel-in> [-o <kernel-out>] [--check] [--revert]
"""

import argparse
import gzip
import io
import os
import sys
import tempfile
import zlib

# ARM64 Linux kernel Image header magic at offset 0x38 ("ARM\x64" / little-endian 0x644d5241).
ARM64_IMAGE_MAGIC_OFF = 0x38
ARM64_IMAGE_MAGIC = b"ARMd"

# (offset_in_Image, pre_context, original_bytes, patched_bytes, post_context, description)
PATCHES = [
    (
        0x7CA280,
        bytes.fromhex("f70300aa1f0900712a0d0054ff4e00f1"),
        bytes.fromhex("cc010054"),  # b.gt 0x7ca2b8 (skip 20 ms __delay only if >= 20 ms elapsed)
        bytes.fromhex("0e000014"),  # b    0x7ca2b8 (always skip redundant 20 ms spin-wait)
        bytes.fromhex("1afe8352f75200d119af00f01a00a872"),
        "update_and_active_soft_pipe: skip redundant 20 ms cold-start spin-wait",
    ),
]


def compress_image(image: bytes) -> bytes:
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, compresslevel=9, mtime=0) as gz:
        gz.write(image)
    return buf.getvalue()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("input", help="Input prebuilt gzipped kernel (Image.gz)")
    ap.add_argument("-o", "--output", help="Output path (default: modify input in place)")
    ap.add_argument("--check", action="store_true", help="Verify patch state without writing")
    ap.add_argument("--revert", action="store_true", help="Revert patches back to stock bytes")
    args = ap.parse_args()

    out_path = args.output or args.input
    with open(args.input, "rb") as f:
        raw_in = f.read()

    if raw_in[:2] != b"\x1f\x8b":
        sys.exit(f"patch-kernel: {args.input} is not gzip-compressed (Image.gz)")

    try:
        image = bytearray(gzip.decompress(raw_in))
    except (OSError, EOFError, zlib.error) as e:
        sys.exit(f"patch-kernel: failed to decompress {args.input}: {e}")

    if len(image) < ARM64_IMAGE_MAGIC_OFF + 4 or image[ARM64_IMAGE_MAGIC_OFF : ARM64_IMAGE_MAGIC_OFF + 4] != ARM64_IMAGE_MAGIC:
        sys.exit(f"patch-kernel: {args.input} does not contain an ARM64 Linux Image (missing ARMd magic at 0x38)")

    changed = 0
    already = 0
    for off, pre, orig, patched, post, desc in PATCHES:
        src, dst = (patched, orig) if args.revert else (orig, patched)
        if off < len(pre) or off + len(src) + len(post) > len(image):
            sys.exit(f"patch-kernel: offset 0x{off:x} out of bounds for Image ({len(image)} bytes)")
        cur_pre = bytes(image[off - len(pre) : off])
        cur_post = bytes(image[off + len(src) : off + len(src) + len(post)])
        if cur_pre != pre or cur_post != post:
            sys.exit(
                f"patch-kernel: surrounding context mismatch at 0x{off:x} ({desc}): "
                f"wrong kernel build? pre={cur_pre.hex()} post={cur_post.hex()}"
            )
        cur = bytes(image[off : off + len(src)])
        if cur == dst:
            already += 1
        elif cur == src:
            image[off : off + len(src)] = dst
            changed += 1
        else:
            sys.exit(
                f"patch-kernel: unexpected bytes at 0x{off:x} ({desc}): "
                f"got {cur.hex()}, expected {src.hex()} or {dst.hex()}"
            )

    if args.check:
        state = "reverted" if args.revert else "patched"
        print(f"patch-kernel: {args.input}: {already}/{len(PATCHES)} already {state}, {changed} to apply")
        return 0 if changed == 0 else 1

    # Preserve existing output without touching mtime if it already contains the exact target Image.
    if os.path.exists(out_path):
        with open(out_path, "rb") as f:
            existing = f.read()
        if existing[:2] == b"\x1f\x8b":
            try:
                if gzip.decompress(existing) == bytes(image):
                    print(f"patch-kernel: {out_path} already up to date ({len(PATCHES)} patch(es))")
                    return 0
            except (OSError, EOFError, zlib.error):
                pass

    out_gz = compress_image(bytes(image))
    out_dir = os.path.dirname(os.path.abspath(out_path))
    os.makedirs(out_dir, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".kernel-", dir=out_dir)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(out_gz)
        os.chmod(tmp, 0o644)
        os.replace(tmp, out_path)
    except Exception:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise

    verb = "reverted" if args.revert else "patched"
    print(f"patch-kernel: {verb} {out_path} ({changed} applied, {already} already {verb}, {len(out_gz)} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
