## LegacyDash — AI created Family dashboard application for the SKY002 photoframe.

As much as I generally don't like AI, using it to free devices from ewaste is something I feel like it should be used for. I could NOT find a app for this specific use case that works with the hardware constraints I have, and yes I made this for personal use. (This is for my family smart photo frame that was locked behind a subscription paywall.) It took FOREVER of pushing ChatGPT and Perplexity in the correct direction to produce. If you want to contribute or make a fork feel free to do so.

This application targets Android 5.1.1. You need to prompt an AI to use root to brute force update the SSL certs for the device or the weather functionality and many sites won't load correctly, also use an AI to brute force uninstall the old webview and reinstall the new webview to the latest one for 5.1.1 from LineageOS https://www.apkmirror.com/apk/lineageos/android-system-webview-2/android-system-webview-2-90-0-4430-82-release/android-system-webview-90-0-4430-82-13-android-apk-download/ , and for the web browser just get https://www.reddit.com/r/androidafterlife/comments/1n0jhqv/the_2022_version_of_silk_browser_is_a_godsend_for/. I would also suggest getting something like File Manager+ for file management, and heliboard to replace the system keyboard. This family dashboard app also needs SmartTube installed to play YouTube videos. SmartTube is KNOWN to take AGES the first try when you attempt to play a video. Due to the hardware limitations you NEED to configure a ffmpeg proxy daemon script on a Linux based system for casted video playback to function correctly. This is NOT required for the Immich based photo/video viewer as Immich converts to a compatible format automatically. The transcoding script is inside of this repo. Casted music, and images don't need to be transcoded either. The scripts for system navigation, alongside a automatic boot wrapper are listed below.

````
 cat > "$HOME/legacydash-menu-raw.sh" <<'EOF'
#!/system/bin/sh
export PATH=/system/bin:/system/xbin

DISABLED=/data/local/tmp/legacydash-menu.disabled
[ -e "$DISABLED" ] && exit 0

while [ ! -e /dev/input/event2 ]; do
    sleep 2
done

# Keep the same input connection open throughout the loop.
exec 3</dev/input/event2 || exit 1

echo "Raw Menu listener started: single = legacydash; double = Back"

pending=""
sequence=0

while [ ! -e "$DISABLED" ]; do
    # Read one complete 16-byte event from the existing connection.
    bytes="$(busybox dd bs=16 count=1 <&3 2>/dev/null |
        busybox od -An -tx1)"

    set -- $bytes

    if [ "$#" -ne 16 ]; then
        echo "Input read failed: expected 16 bytes, received $#"
        exit 1
    fi

    # Discard the eight timestamp bytes.
    shift 8

    # Match only Menu down, not release, repeat, or other keys.
    [ "$*" = "01 00 8b 00 01 00 00 00" ] || continue

    echo "Menu down"

    if [ -n "$pending" ] && rmdir "$pending" 2>/dev/null; then
        pending=""
        echo "Double tap: Back"
        input keyevent 4 </dev/null
    else
        sequence=$((sequence + 1))
        pending="/data/local/tmp/legacydash-menu-raw-$$-$sequence"

        mkdir "$pending" || exit 1

        (
            marker="$pending"
            busybox usleep 650000

            # A second press removes this marker to cancel Home.
            if rmdir "$marker" 2>/dev/null; then
                [ -e "$DISABLED" ] && exit 0
                echo "Single tap: opening legacydash"
                am start -n local.skyfamily/.CalendarPhotosActivity \
                    </dev/null
            fi
        ) </dev/null 3<&- &
    fi
done

[ -n "$pending" ] && rmdir "$pending" 2>/dev/null
exit 0
EOF

adb push "$HOME/legacydash-menu-raw.sh" \
    /data/local/tmp/legacydash-menu-raw.sh
````

## Startup Script
````
cat > /tmp/legacydash-menu-watch.sh <<'EOF'
#!/system/bin/sh
export PATH=/system/bin:/system/xbin

# Create this file to disable the Menu listener.
[ -e /data/local/tmp/legacydash-menu.disabled ] && exit 0

while [ ! -e /dev/input/event2 ]; do
    sleep 2
done

echo "Menu listener started"

while [ ! -e /data/local/tmp/legacydash-menu.disabled ]; do
    getevent -c 1 /dev/input/event2 || exit 1
    echo "Input detected: opening legacydash"
    am start -n local.skyfamily/.CalendarPhotosActivity </dev/null
    sleep 1
done
EOF

cat > /tmp/legacydash-boot-wrapper.sh <<'EOF'
#!/system/bin/sh
export PATH=/system/bin:/system/xbin

/system/bin/sh /data/local/tmp/legacydash-menu-watch.sh \
    </dev/null >>/data/local/tmp/legacydash-menu.log 2>&1 &

# Preserve the existing startup behavior and Home watcher.
exec /system/bin/sh /system/bin/install-recovery.sh.before-menu
EOF

./adb push /tmp/legacydash-menu-watch.sh /data/local/tmp/legacydash-menu-watch.sh
./adb push /tmp/legacydash-boot-wrapper.sh /data/local/tmp/legacydash-boot-wrapper.sh




./adb shell "su -c '
if [ -e /system/bin/install-recovery.sh.before-menu ]; then
    echo BACKUP-ALREADY-EXISTS--STOPPING
    exit 1
fi

mount -o remount,rw /system || exit 1

cp -p /system/bin/install-recovery.sh \
    /system/bin/install-recovery.sh.before-menu || exit 1

chmod 700 /data/local/tmp/legacydash-menu-watch.sh || exit 1

cat /data/local/tmp/legacydash-boot-wrapper.sh \
    > /system/bin/install-recovery.sh || exit 1

chmod 755 /system/bin/install-recovery.sh || exit 1
sync
echo MENU-AUTOBOOT-INSTALLED
'"
````

## Included
Installed-app launcher; local calendar entries and dated notes; finger drawing, one colouring outline and PNG saving; small repeating daily word puzzle; original text-only feeding/training pet; configurable web panels for Immich, ISS, news and camera pages. Books and local media open in separately installed readers/players; DLNA casting; and more!
