#!/usr/bin/env bash
# First install (or no-wipe --upgrade) of LineageOS for the Bigme HiBreak Pro (B/W, EEA or NO_EEA).
# Needs: adb and fastboot (Android platform tools), the bootloader unlocked, and any stock EEA or
# NO_EEA firmware version (slot A or slot B; also works when switching LineageOS flavours). The
# vendor image is flashed too (stock Bigme_HiBreak_EEA_V1.0_20260312, the one the ROM is built on),
# so the phone's own stock version and region don't matter.
#
# Usage:
#   bash flash.sh            Clean install (WIPES THE PHONE)
#   bash flash.sh --upgrade  No-wipe upgrade for phones already running LineageOS (syncs inactive
#                            slot firmware and upgrades the active slot without wiping data)
#
# Stops at the first error and leaves the phone in fastboot; if anything fails, DO NOT REBOOT -
# fix the cable/port and re-run the same command to resume safely.
set -euo pipefail
cd "$(dirname "$0")"

# Stock firmware names its Bigme project in ro.build.versionCode: these are the black-and-white
# HiBreak Pro projects this package installs on (any version). Not CN: never checked.
SUPPORTED_PROJECTS="B651 EEA_M1|B651 EEA_M2|B651 NO_EEA_M1|B651 NO_EEA_M2"
# Without a versionCode (LineageOS, which runs our EEA vendor on every phone, or old stock EEA
# firmware) the product in ro.vendor.build.fingerprint (Bigme/<product>/...) must be this one.
VENDOR_PRODUCT="HiBreak_EEA"
FLASHING=0
UPGRADE=0

die() { echo "ERROR: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

for arg in "$@"; do
  case "$arg" in
    --upgrade) UPGRADE=1 ;;
    -h|--help)
      echo "Usage: bash flash.sh [--upgrade]"
      exit 0
      ;;
    *) die "unknown option '$arg' (usage: bash flash.sh [--upgrade])" ;;
  esac
done

on_exit() {
  local rc=$?
  if [ "$rc" -ne 0 ] && [ "$FLASHING" = 1 ]; then
    local resume="bash flash.sh"
    [ "$UPGRADE" = 1 ] && resume="bash flash.sh --upgrade"
    cat >&2 <<WARN

========================================================================
FLASHING STOPPED PARTWAY THROUGH - DO NOT REBOOT THE PHONE!
Rebooting with half-flashed partitions can trigger a dm-verity bootloop.
Leave the phone in fastboot mode (the screen keeps showing the last
image, that is normal), check/swap your USB cable (use a rear port
directly on the computer, not a hub), and run \`${resume}\` again
to resume safely.
========================================================================
WARN
  fi
  exit "$rc"
}
trap on_exit EXIT

run_timeout() {
  local secs=$1; shift
  if command -v timeout >/dev/null 2>&1; then
    timeout "$secs" "$@"
  elif command -v gtimeout >/dev/null 2>&1; then
    gtimeout "$secs" "$@"
  elif command -v perl >/dev/null 2>&1; then
    perl -e 'alarm shift; exec @ARGV' "$secs" "$@"
  else
    "$@" &
    local pid=$!
    ( sleep "$secs"; kill -TERM "$pid" 2>/dev/null || true ) </dev/null >/dev/null 2>&1 &
    local watcher=$!
    local rc=0
    wait "$pid" 2>/dev/null || rc=$?
    kill "$watcher" 2>/dev/null || true
    wait "$watcher" 2>/dev/null || true
    return "$rc"
  fi
}

fb_var() {
  local name=$1 out
  out=$(run_timeout 5 fastboot getvar "$name" 2>&1 || true)
  printf '%s\n' "$out" | sed -n "s/^${name}:[[:space:]]*//p" | head -1 | tr -d '\r'
}

fb_connected() {
  # No grep -q in a pipe: under pipefail its early exit can fail the pipeline (SIGPIPE).
  [ -n "$(fastboot devices 2>/dev/null | tr -d '\r[:space:]' || true)" ]
}

# Exactly one phone, over adb and fastboot together: with two, every command could go to either.
one_device() {
  local n
  n=$( { adb devices 2>/dev/null | tr -d '\r' | sed 1d | grep -E '[[:space:]](device|recovery|sideload|unauthorized)$' || true
         fastboot devices 2>/dev/null | tr -d '\r' || true; } | grep -c . || true)
  [ "${n:-0}" -le 1 ] || die "${n} phones connected: connect only the one to flash"
}

fb_userspace() {
  local v
  v=$(fb_var is-userspace)
  case "$v" in
    yes|YES|Yes) echo yes ;;
    *) echo no ;;
  esac
}

fb_slot() {
  local s
  s=$(fb_var current-slot)
  s=${s#_}
  case "$s" in
    a|b) echo "$s" ;;
    *) echo "" ;;
  esac
}

wait_fastboot_mode() {
  local want=$1 i
  # Neither LK fastboot nor our recovery's fastbootd draws on the e-ink panel.
  echo "Waiting for the phone. Its screen doesn't change in fastboot mode (it keeps the last"
  echo "image, e.g. the Bigme logo): that is normal. Don't restart the phone."
  for i in $(seq 1 60); do
    if fb_connected; then
      if [ "$(fb_userspace)" = "$want" ]; then
        # "no" is also what a failed getvar gives (fastbootd going down on its way to the
        # bootloader): the bootloader is there once it answers for its slot too.
        if [ "$want" = yes ] || [ -n "$(fb_slot)" ]; then
          return 0
        fi
      fi
    fi
    sleep 1
  done
  if [ "$want" = yes ]; then
    die "timed out waiting for fastbootd (userspace fastboot)"
  else
    die "timed out waiting for the bootloader (LK fastboot)"
  fi
}

command -v adb >/dev/null || die "adb not found: install official Google Android platform tools"
command -v fastboot >/dev/null || die "fastboot not found: install official Google Android platform tools"
fb_dir=$(dirname "$(command -v fastboot)")
if ! command -v mke2fs >/dev/null 2>&1 && [ ! -x "$fb_dir/mke2fs" ] && [ ! -x "$fb_dir/mke2fs.exe" ]; then
  die "mke2fs not found next to fastboot or on PATH: install official Google Android platform tools (needed for fastboot -w / format:ext4 metadata)"
fi
fastboot --version >/dev/null 2>&1 || die "fastboot --version failed: check your Android platform tools installation"

step "Checking the images"
[ -s SHA256SUMS ] || die "SHA256SUMS is missing or empty"
if command -v sha256sum >/dev/null; then sha256sum -c SHA256SUMS; else shasum -a 256 -c SHA256SUMS; fi
[ -s FLAVOR ] || die "FLAVOR file is missing or empty"
pkg_flavor=$(tr -d '\r\n' < FLAVOR)
case "$pkg_flavor" in
  vanilla|microg|gapps) ;;
  *) die "unexpected package FLAVOR '${pkg_flavor}'" ;;
esac

step "Detecting the phone"
one_device
mode=""
if [ "$(adb get-state 2>/dev/null | tr -d '\r' || true)" = device ]; then
  mode=adb
elif fb_connected; then
  if [ "$(fb_userspace)" = yes ]; then
    mode=fastbootd
  else
    mode=bootloader
  fi
else
  die "no phone found over adb or fastboot: connect it with a good cable (rear USB port recommended), enable USB debugging, and accept the prompt"
fi

slot=""
if [ "$mode" = adb ]; then
  hw=$(adb shell getprop ro.boot.hardware </dev/null | tr -d '\r')
  [ "$hw" = mt6877 ] || die "unexpected hardware '${hw}', expected 'mt6877' (Bigme HiBreak Pro)"

  # The serial starts with the model code: B651 is the black-and-white HiBreak Pro.
  serial=$(adb shell getprop ro.serialno </dev/null | tr -d '\r')
  case "$serial" in
    B651*) ;;
    *) die "unexpected serial '${serial}': this ROM is for the black-and-white HiBreak Pro (B651), not the Color or other models" ;;
  esac

  # Stock firmware names its project and region (EEA / NO_EEA) in ro.build.versionCode.
  vcode=$(adb shell getprop ro.build.versionCode </dev/null | tr -d '\r')
  vfp=$(adb shell getprop ro.vendor.build.fingerprint </dev/null | tr -d '\r')
  product=$(printf '%s' "$vfp" | cut -d/ -f2)
  if [ -n "$vcode" ]; then
    case "|$SUPPORTED_PROJECTS|" in
      *"|$vcode|"*) ;;
      *) die "unexpected firmware '${vcode}' (${vfp}): this ROM supports the black-and-white HiBreak Pro with EEA or NO_EEA firmware (${SUPPORTED_PROJECTS//|/, }), any version" ;;
    esac
    region=$vcode
  else
    [ "$product" = "$VENDOR_PRODUCT" ] || die "unexpected firmware '${vfp}': this ROM supports the black-and-white HiBreak Pro with EEA or NO_EEA firmware (${SUPPORTED_PROJECTS//|/, }), any version"
    region=$product
  fi
  build=$(adb shell getprop ro.build.display.id </dev/null | tr -d '\r')

  locked=$(adb shell getprop ro.boot.flash.locked </dev/null | tr -d '\r')
  vstate=$(adb shell getprop ro.boot.vbmeta.device_state </dev/null | tr -d '\r')
  if [ "$locked" != 0 ] && [ "$vstate" != unlocked ]; then
    die "bootloader is locked (ro.boot.flash.locked='${locked}', device_state='${vstate}'). Unlock it first: adb reboot bootloader && fastboot flashing unlock"
  fi

  raw_slot=$(adb shell getprop ro.boot.slot_suffix </dev/null | tr -d '\r')
  slot=${raw_slot#_}
  case "$slot" in
    a|b) ;;
    *) die "unexpected active slot '${raw_slot}'" ;;
  esac

  if [ "$UPGRADE" = 1 ]; then
    running_flavor=$(adb shell getprop ro.hibreak.flavor </dev/null | tr -d '\r')
    [ -n "$running_flavor" ] || die "--upgrade is only for phones already running LineageOS (ro.hibreak.flavor is unset); run without --upgrade for a clean install"
    if [ "$running_flavor" != "$pkg_flavor" ]; then
      die "--upgrade cannot switch flavours (phone is '${running_flavor}', package is '${pkg_flavor}'). Switching flavours without wiping corrupts app data; run without --upgrade for a clean install"
    fi
    echo "phone ready over adb: Bigme HiBreak Pro ${region} (${build}, flavour ${running_flavor}), unlocked, slot ${slot}"
  else
    echo "phone ready over adb: Bigme HiBreak Pro ${region} (${build}), unlocked, slot ${slot}"
  fi
else
  # Verify model serial even when started/resumed from fastboot (prevents flashing wrong model).
  serial=$(fb_var serialno)
  if [ -z "$serial" ]; then
    serial=$(fastboot devices 2>/dev/null | tr -d '\r' | awk 'NR==1 { print $1 }')
  fi
  case "$serial" in
    B651*) ;;
    *) die "unexpected serial '${serial}': this ROM is for the black-and-white HiBreak Pro (B651), not the Color or other models" ;;
  esac

  # If started directly in fastbootd (e.g. stock fastbootd), reboot to bootloader first so
  # unlocked state is verified and LineageOS recovery (boot_<slot>) is always flashed.
  if [ "$mode" = fastbootd ]; then
    step "Rebooting from fastbootd to the bootloader to verify unlock state"
    fastboot reboot bootloader
    sleep 2
    wait_fastboot_mode no
    mode=bootloader
  fi

  slot=$(fb_slot)
  [ -n "$slot" ] || die "could not read current-slot from fastboot"
  unlocked=$(fb_var unlocked)
  case "$unlocked" in
    yes|YES|Yes) ;;
    *) die "bootloader reports unlocked='${unlocked}' (must be unlocked before flashing)" ;;
  esac
  echo "phone detected in ${mode} mode (serial ${serial}), unlocked, slot ${slot}"
  echo
  echo "WARNING: The firmware region cannot be verified in fastboot mode. Only continue if this"
  echo "is a black-and-white HiBreak Pro (B651) with EEA or NO_EEA firmware, NOT a CN phone."
  if [ "$UPGRADE" = 1 ]; then
    echo "WARNING: Installed flavour cannot be verified in fastboot mode; only continue if the phone already runs ${pkg_flavor}."
  fi
  read -r -p "Type EEA or NO_EEA to confirm which HiBreak Pro this is: " region_answer
  case "$region_answer" in
    EEA|NO_EEA) ;;
    *) die "cancelled" ;;
  esac
fi

echo
echo "Tip: use a known-good USB cable connected directly to a rear port on your computer."
if [ "$UPGRADE" = 1 ]; then
  other_slot=$([ "$slot" = a ] && echo b || echo a)
  echo "This UPGRADES LineageOS (${pkg_flavor}) on slot ${slot} and syncs firmware to slot ${other_slot} WITHOUT wiping your data."
  read -r -p "Type UPGRADE to continue: " answer
  [ "$answer" = UPGRADE ] || die "cancelled"
else
  echo "This ERASES everything on the phone and installs LineageOS (${pkg_flavor}) onto slot ${slot}."
  read -r -p "Type YES to continue: " answer
  [ "$answer" = YES ] || die "cancelled"
fi

FLASHING=1

if [ "$mode" = adb ]; then
  step "Rebooting to the bootloader"
  adb reboot bootloader
  sleep 2
  wait_fastboot_mode no
  mode=bootloader
fi

if [ "$mode" = bootloader ]; then
  slot=$(fb_slot)
  [ -n "$slot" ] || die "could not read current-slot in bootloader"
  unlocked=$(fb_var unlocked)
  case "$unlocked" in
    yes|YES|Yes) ;;
    *) die "bootloader reports unlocked='${unlocked}'" ;;
  esac

  step "Flashing LineageOS recovery (boot_${slot}) and entering fastbootd"
  fastboot flash "boot_${slot}" boot.img
  fastboot reboot fastboot
  sleep 2
  wait_fastboot_mode yes
  mode=fastbootd
fi

if [ "$mode" = fastbootd ]; then
  slot=$(fb_slot)
  [ -n "$slot" ] || die "could not read current-slot in fastbootd"

  snap=$(fb_var snapshot-update-status)
  if [ -n "$snap" ] && [ "$snap" != none ]; then
    if [ "$UPGRADE" = 1 ]; then
      die "a previous OTA update is still finishing (${snap}): reboot into Android, wait ~2 minutes for it to finish, then re-run flash.sh --upgrade"
    fi
    step "Cancelling pending Virtual A/B snapshot (${snap})"
    fastboot snapshot-update cancel
  fi

  step "Syncing firmware to inactive slot"
  fastboot oem sync-firmware

  step "Flashing system, system_ext, product, vendor (slot ${slot})"
  fastboot flash "system_${slot}" system.img
  fastboot flash "system_ext_${slot}" system_ext.img
  fastboot flash "product_${slot}" product.img
  fastboot flash "vendor_${slot}" vendor.img

  step "Rebooting to the bootloader"
  fastboot reboot bootloader
  sleep 2
  wait_fastboot_mode no
fi

slot=$(fb_slot)
[ -n "$slot" ] || die "could not read current-slot in bootloader"

step "Flashing boot, dtbo, vbmeta (slot ${slot})"
fastboot flash "boot_${slot}" boot.img
fastboot flash "dtbo_${slot}" dtbo.img
fastboot flash "vbmeta_${slot}" vbmeta.img
fastboot flash "vbmeta_system_${slot}" vbmeta_system.img
fastboot flash "vbmeta_vendor_${slot}" vbmeta_vendor.img

if [ "$UPGRADE" = 1 ]; then
  step "Keeping user data and metadata (--upgrade)"
else
  step "Wiping data and metadata"
  fastboot -w
  fastboot format:ext4 metadata
fi

FLASHING=0
step "Rebooting into LineageOS (the first boot takes a few minutes)"
fastboot reboot
