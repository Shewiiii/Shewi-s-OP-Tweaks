#!/system/bin/sh
MODDIR=${0%/*}
RUNTIME=/data/local/shewi-op-refresh
RUN_LOCK=/data/adb/shewi_op_refresh_run.lock
PEAK=peak_refresh_rate
RECENTS=shewi_op_tweaks_recents_vote

restore_peak() {
    [ -f "$RUNTIME/peak" ] || return 0
    {
        read -r previous
        read -r applied
    } < "$RUNTIME/peak"
    if [ "$(settings --user 0 get system "$PEAK")" = "$applied" ]; then
        if [ "$previous" = null ]; then
            settings --user 0 delete system "$PEAK" >/dev/null || return 1
        else
            settings --user 0 put system "$PEAK" "$previous" || return 1
        fi
    fi
    rm -f "$RUNTIME/peak"
}

apply_peak() {
    previous=$(settings --user 0 get system "$PEAK") || return 1
    if [ "$previous" = null ] || awk -v previous="$previous" -v rate="$rate" 'BEGIN { exit !(previous < rate) }'; then
        printf '%s\n%s\n' "$previous" "$rate.0" > "$RUNTIME/peak" || return 1
        settings --user 0 put system "$PEAK" "$rate.0" || return 1
    fi
}

restore_state() {
    settings --user 0 delete secure "$RECENTS" >/dev/null
    restore_peak
}

if [ "${1:-start}" = stop ]; then
    [ -d "$RUNTIME" ] || exit 0
    [ ! -L "$RUNTIME" ] && [ "$(stat -c '%u:%g:%a' "$RUNTIME")" = "0:1000:750" ] || exit 1
    touch "$RUNTIME/stop" || exit 1
    exec 9>"$RUN_LOCK" || exit 1
    tries=0
    until /system/bin/flock -n 9 9>&9; do
        tries=$((tries + 1))
        [ "$tries" -lt 25 ] || exit 1
        sleep 1
    done
    restore_state
    exit $?
fi

tries=0
until [ "$(getprop sys.boot_completed)" = 1 ]; do
    tries=$((tries + 1))
    [ "$tries" -lt 90 ] || exit 0
    sleep 2
done

exec 9>"$RUN_LOCK" || exit 1
/system/bin/flock -n 9 9>&9 || exit 0
[ ! -L "$RUNTIME" ] || exit 1
if [ ! -d "$RUNTIME" ]; then
    mkdir -m 0750 "$RUNTIME" && chown 0:1000 "$RUNTIME" || exit 1
fi
[ "$(stat -c '%u:%g:%a' "$RUNTIME")" = "0:1000:750" ] || exit 1
rm -f "$RUNTIME/stop"
[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0

umask 077
exec > "$RUNTIME/status" 2>&1
rate=$(cat "$MODDIR/rate")
case "$rate" in
    ''|*[!0-9]*) echo "FRAMERATE_ERROR Invalid display rate."; exit 1 ;;
esac
[ "$rate" -gt 120 ] || exit 1
cp "$MODDIR/worker.jar" "$RUNTIME/worker.jar" &&
    chown 0:1000 "$RUNTIME/worker.jar" &&
    chmod 0640 "$RUNTIME/worker.jar" || exit 1

restore_state || exit 1
trap 'restore_state' EXIT
# The Launcher also checks for the live vote so a stale marker cannot override its policy
boot=$(settings get global boot_count)
case "$boot" in
    ''|*[!0-9]*) ;;
    *) settings --user 0 put secure "$RECENTS" "$boot:$rate" ;;
esac

# Follow the worker's power state without polling settings from a second process
su 1000 -c "CLASSPATH=$RUNTIME/worker.jar /system/bin/app_process /system/bin dev.shewisoptweaks.FramerateCommand $rate.0 $RUNTIME/stop" < /dev/null 2>&1 |
    while IFS= read -r line; do
        case "$line" in
            'FRAMERATE_POWER_SAVE on')
                if ! restore_peak; then
                    echo "FRAMERATE_ERROR Could not restore the Android peak refresh rate."
                    touch "$RUNTIME/stop"
                fi
                ;;
            'FRAMERATE_POWER_SAVE off')
                if ! apply_peak; then
                    echo "FRAMERATE_ERROR Could not apply the Android peak refresh rate."
                    touch "$RUNTIME/stop"
                fi
                ;;
            *) printf '%s\n' "$line" ;;
        esac
    done
