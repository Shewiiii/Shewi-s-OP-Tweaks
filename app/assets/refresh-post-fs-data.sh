#!/system/bin/sh
MODDIR=${0%/*}
CONFIG=/my_product/etc/refresh_rate_config.xml
OVERRIDE=/data/system/refresh_rate_config.xml
PATCHED="$MODDIR/transition-config.xml"
TEMP="$PATCHED.tmp"
STATUS="$MODDIR/transition-status"

[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0

report() {
    printf '%s\n' "$1" > "$STATUS"
}

if [ ! -r "$CONFIG" ] || [ -e "$OVERRIDE" ]; then
    report "skipped: stock config unavailable or a ColorOS update config is present"
    exit 0
fi
if awk -v target="$CONFIG" '$5 == target { found = 1 } END { exit !found }' /proc/self/mountinfo; then
    report "skipped: the refresh config is already mounted by another module"
    exit 0
fi

trap 'rm -f "$TEMP"' EXIT
trailing_newline=1
[ -z "$(tail -c 1 "$CONFIG")" ] || trailing_newline=0
if ! awk -v trailing_newline="$trailing_newline" -f "$MODDIR/refresh-transition.awk" "$CONFIG" > "$TEMP"; then
    report "skipped: refresh config does not match the supported layout"
    exit 0
fi
if cmp -s "$CONFIG" "$TEMP"; then
    report "skipped: app-switch boost is already off"
    exit 0
fi

label=$(/system/bin/ls -Zd "$CONFIG" | awk 'NR == 1 { print $1 }')
case "$label" in
    u:object_r:*:s0) ;;
    *) report "skipped: could not read the refresh config label"; exit 0 ;;
esac
if chmod 0644 "$TEMP" &&
    chcon "$label" "$TEMP" &&
    mv -f "$TEMP" "$PATCHED" &&
    mount -o bind "$PATCHED" "$CONFIG"; then
    report "applied: app-switch boost disabled"
else
    report "failed: could not mount the transition config"
fi

