#!/system/bin/sh
# Bring-up log collector (userdebug/eng builds only; see debug/Android.bp and sepolicy/debug).
# The e-ink panel shows nothing until the display stack works, and adb in Android may not work
# either, so every boot leaves logs in /metadata/hbdebug. Recovery's adb can read them:
#   adb shell 'mount -t ext4 /dev/block/by-name/metadata /metadata'; adb pull /metadata/hbdebug
# If /metadata/hbdebug.reboot exists, the marker is removed and the phone reboots into recovery
# once the logs are written. That gives a button-free flash -> boot -> read-logs loop.
# /metadata is only 32 MB and holds the encryption keys: keep this well under 10 MB.

D=/metadata/hbdebug
RUN_SECONDS=240

rm -rf "$D.old"
[ -d "$D" ] && mv "$D" "$D.old"
mkdir -p "$D"
echo "start uptime=$(cat /proc/uptime)" > "$D/status"

# Wait briefly for logd's reader socket so early logcat doesn't fail on startup.
w=0
while [ ! -S /dev/socket/logdr ] && [ "$w" -lt 25 ]; do
    sleep 0.2
    w=$((w + 1))
done

# Grow only main/system/crash buffers (4 MB each, ~12 MB total instead of ~64 MB across all 8).
logcat -b main,system,crash -G 4M 2>/dev/null
# 2 x 1 MB of rotated logcat: with the previous boot's copy this stays near 5 MB of 32 MB /metadata.
logcat -b all -v threadtime -f "$D/logcat.txt" -r 1024 -n 1 &
LOGCAT=$!

snapshot() {
    dmesg > "$D/dmesg.txt" 2>&1
    getprop > "$D/props.txt" 2>&1
    ps -AZ > "$D/ps.txt" 2>&1
}

snapshot
n=0
while [ $((n * 15)) -lt $RUN_SECONDS ]; do
    # Avoid wearing /metadata flash every 15 s: snapshot at t=0, t=30 s, t=120 s, and at exit.
    if [ "$n" -eq 2 ] || [ "$n" -eq 8 ]; then
        snapshot
    fi
    echo "loop $n uptime=$(cat /proc/uptime)" >> "$D/status"
    # Debug builds: one-shot `adb root` when explicitly armed via /metadata/hbdebug.adbroot.
    if [ -z "$ADBROOT_DONE" ] && [ -e /metadata/hbdebug.adbroot ] && [ -d /data/adbroot ]; then
        if echo 1 > /data/adbroot/enabled && setprop ctl.restart adb_root; then
            ADBROOT_DONE=1
            rm -f /metadata/hbdebug.adbroot
        fi
        echo "adb root enabled: $ADBROOT_DONE" >> "$D/status"
    fi
    n=$((n + 1))
    sleep 15
done

snapshot
kill "$LOGCAT" 2>/dev/null || true
wait "$LOGCAT" 2>/dev/null || true
echo "done uptime=$(cat /proc/uptime)" >> "$D/status"

if [ -e /metadata/hbdebug.reboot ]; then
    rm -f /metadata/hbdebug.reboot
    echo "rebooting to recovery (marker)" >> "$D/status"
    sync
    setprop sys.powerctl reboot,recovery
fi
