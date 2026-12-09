# Contributing

Thanks for helping out. Bug reports, carrier reports and fixes are all welcome.

## Reporting problems

[Open an issue](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/issues/new/choose) and
pick the template that fits. The most useful reports name the ROM version and flavour, say whether
it worked on stock, and include a log (`adb logcat -d`). For anything on the screen, add a photo or
short video of the phone: screenshots don't show what the e-ink panel actually displays.

If a report is missing something needed to look into it, it gets the `needs-info` label. Replying
with the details removes the label; without a reply from the reporter it closes after 14 days, and
a later reply reopens it.

## Sending fixes

This repository is published from a private working tree, so pull requests are not merged
directly. Open one anyway (or describe the fix in an issue): the change is applied in the working
tree, credited to you in the commit, and lands here with the next release.

Where things live:

- `device/bigme/hibreakpro`: device tree, overlays, SELinux policy and HiBreakParts (the settings
  app for e-ink, front light, sleep screen and side keys).
- `patches/<path in the LineageOS tree>/*.patch`: changes to LineageOS projects, applied after
  `repo sync` with `scripts/ci/apply-patches.sh`.
- `manifests/`: local manifests.
- `scripts/`: build and release scripts.

Building needs your own copy of Bigme's proprietary files and your own signing keys: see
[docs/building.md](../docs/building.md) and [docs/signing.md](../docs/signing.md).

A few ground rules:

- Only your own work or code under a licence that allows redistribution, with its origin noted.
  No prebuilt APKs or binaries taken from other ROMs.
- Never commit anything taken from a phone: partition dumps, calibration, IMEIs or serials.
- Say how you tested it, on which version and flavour.
