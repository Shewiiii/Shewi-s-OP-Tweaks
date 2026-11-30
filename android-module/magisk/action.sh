#!/system/bin/sh

/system/bin/am start --user 0 -n dev.androidmaterialyou/.MainActivity >/dev/null ||
    echo "Restart to finish installing the Android Material You editor"
