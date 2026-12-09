# LineageOS for Bigme HiBreak Pro

[![Latest release](https://img.shields.io/github/v/release/eckelhesten/BigmeHibreakPro-LineageOS?label=release)](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/eckelhesten/BigmeHibreakPro-LineageOS/total)](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/releases)
[![License](https://img.shields.io/github/license/eckelhesten/BigmeHibreakPro-LineageOS)](LICENSE)
[![Support on Ko-fi](https://img.shields.io/badge/Support%20on-Ko--fi-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/eckelhesten)

**LineageOS 23.2 (Android 16)** for the black-and-white **Bigme HiBreak Pro** (`B651`).
Clean Android without Bigme's bloatware and questionable software, with a custom e-ink stack made for this screen.

- **E-ink profiles:** **Default** for everyday speed, **Reading** for sharper pages (e-reader apps switch automatically).
- **Front light:** Warmth control and auto-brightness.
- **Sleep screen:** Clock, optional weather, and next calendar event, or a photo of your choice (crop it on the phone) in a print-like frame, with the time, date, weather, battery, next event and notification icons along its bottom edge.
- **Quick controls:** E-ink Quick Settings tiles and remappable side keys.

## Flavours

| Flavour | What's inside |
| --- | --- |
| **gapps** *(recommended)* | Google Play Store and Google apps/services |
| **microG** | Official microG Services & Companion (most apps work without a Google account) |
| **vanilla** | No Google services |

*Switching flavours later requires a wipe.*

## Before You Install

- **Compatibility:** Any software version works; the flash script checks your phone before changing anything.
- **Tools:** [Android Platform-Tools](https://developer.android.com/tools/releases/platform-tools) (`adb`, `fastboot`) and a good USB cable plugged straight into a rear port (avoid hubs and front panel ports).
- **Banking & ID apps:** The bootloader stays unlocked, so apps that check bootloader state or unofficial builds may not work.

> [!WARNING]
> Installing wipes your phone, so back up everything first. If you want a way back to stock later, dump your partitions with [mtkclient](https://github.com/bkerler/mtkclient) before flashing.

## Installing

### 1. Unlock the bootloader

*Skip this if your bootloader is already unlocked.*

1. Enable **Settings > Developer options > OEM unlocking** and **USB debugging**.
2. Plug in the phone, accept the USB debugging prompt if shown, and run:
   ```bash
   adb reboot bootloader
   fastboot flashing unlock
   ```
3. Confirm with **Volume Up** on the phone.
4. Boot back into Android and skip through setup.

### 2. Flash LineageOS

1. Enable **Settings > Developer options > USB debugging**, plug in the phone, and accept the prompt on screen. *(Unlocking resets this setting.)*
2. Download your flavour from the [latest release](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/releases/latest) and unzip it.
3. Open a terminal in the unzipped folder and run:

   **macOS / Linux:**
   ```bash
   bash flash.sh
   ```
   **Windows (PowerShell):**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\flash.ps1
   ```
4. Type `YES` when asked. The script verifies the download and your device, flashes everything, and reboots. *(Manual steps are in `INSTALL.txt`.)*
5. Wait a few minutes for the first boot.

> [!NOTE]
> Both slots (A and B) work; do **not** run `fastboot --set-active`. If flashing fails partway through, **do not reboot**. Fix your cable or USB port and run the script again to resume from fastboot.

## Updating

1. Copy the new update zip for your flavour onto the phone.
2. Go to **Settings > System > Updater > ⋮ > Install local update** and select the zip.
3. Reboot when it finishes. Your apps and data stay intact.

## Issues & Building

- **Bug reports:** [Open an issue](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/issues/new/choose) with your version and flavour. For screen issues, attach a **photo** of the phone (screenshots don't show what the e-ink panel actually displays).
- **Security:** Use [private reporting](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/security/advisories/new).
- **Building from source:** Extract proprietary files into `vendor/bigme/hibreakpro`, then follow [docs/building.md](docs/building.md) and [docs/signing.md](docs/signing.md). Fixes are welcome; see [CONTRIBUTING.md](.github/CONTRIBUTING.md).

## Support

Building and maintaining this ROM takes time, cloud build servers, and AI tokens (around €200 out of pocket so far). If you find it useful, consider [chipping in on Ko-fi](https://ko-fi.com/eckelhesten).

## License & Credits

Licensed under the [Apache License 2.0](LICENSE). Built on LineageOS, microG, MindTheGapps (each under its own license), and `mtkclient`.

*Flash at your own risk. I am not responsible if you brick your device or if it causes thermonuclear war.*
