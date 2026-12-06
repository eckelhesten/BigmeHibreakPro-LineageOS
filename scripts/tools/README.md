# Tools

Standalone host utilities (Python 3 standard library only):

- **`ota-payload.py`** — Inspect, extract, and verify partitions inside Android A/B OTA zips or `payload.bin` files (e.g., checking LineageOS update zips or extracting stock firmware partitions from Bigme full OTAs):
  ```bash
  python3 scripts/tools/ota-payload.py list    <ota.zip|payload.bin>
  python3 scripts/tools/ota-payload.py extract <ota.zip|payload.bin> <out_dir> [partition ...]
  python3 scripts/tools/ota-payload.py check   <ota.zip|payload.bin> <img_dir> [partition ...]
  ```
- **`unpack_bootimg_v2.py`** — Unpack an Android boot image (header v0–v2) into `kernel`, `ramdisk.cpio(.gz)`, `dtb`, `ramdisk/`, and `bootimg.json`:
  ```bash
  python3 scripts/tools/unpack_bootimg_v2.py <boot.img> <outdir>
  ```
- **`gen_vendor_fcm.py`** — Generate a device framework compatibility matrix covering non-AOSP HALs declared in stock vendor VINTF manifests:
  ```bash
  python3 scripts/tools/gen_vendor_fcm.py <vintf-dir> > framework_compatibility_matrix.xml
  ```
