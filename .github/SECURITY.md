# Security

## Supported versions

Only the [latest release](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/releases/latest)
gets fixes. Android security patches arrive through LineageOS; the vendor image, kernel and
firmware come from Bigme's stock firmware and are not updated by this project.

## Reporting a vulnerability

Please don't open a public issue. Use
[Report a vulnerability](https://github.com/eckelhesten/BigmeHibreakPro-LineageOS/security/advisories/new)
on the Security tab, so it can be fixed before details are public.

Things that count: problems in this project's own code (HiBreakParts, the device tree, SELinux
policy, the patches), in the release packaging and flash scripts, or anything that exposes users'
data. Bugs in upstream LineageOS or Android are better reported to them directly.

Note that the bootloader stays unlocked on this ROM, so physical access to the phone is outside
what this project can protect against.
