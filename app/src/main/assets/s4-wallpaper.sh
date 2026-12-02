# Invoked with su -c after the user chooses an image. Stdin is a launcher-rendered JPEG.
PATH=/system/bin
export PATH
[ "$(id -u)" = 0 ] || exit 1
umask 077
cd /data/misc || exit 20
exec 9>.crosspoint-wallpaper.lock || exit 20
# Android's mksh closes private descriptors across exec. Pass the lock to flock on stdin.
flock -n 0 <&9 || exit 20
stage=$(mktemp -d .crosspoint-wallpaper.XXXXXX) || exit 20
changing=0

restore_setting() {
    if [ "$2" = null ]; then settings delete system "$1"
    else settings put system "$1" "$2"
    fi
}

finish() {
    status=$?
    trap - EXIT HUP INT TERM
    if [ "$changing" = 1 ]; then
        for name in standby poweroff; do
            if [ -f "$stage/$name.old" ]; then mv -f "$stage/$name.old" "$name.jpg" || exit 20
            else rm -f "$name.jpg" || exit 20
            fi
        done
        setprop persist.wetao.wallpaper.standby "$old_sleep_path" || exit 20
        setprop persist.wetao.wallpaper.shutdown "$old_off_path" || exit 20
        restore_setting standby_wallpaper_type "$old_sleep_type" || exit 20
        restore_setting power_off_wallpaper_type "$old_off_type" || exit 20
    fi
    rm -rf "$stage"
    exit "$status"
}
trap finish EXIT
trap 'exit 20' HUP INT TERM

cat > "$stage/standby.jpg" && [ -s "$stage/standby.jpg" ] || exit 20
cp "$stage/standby.jpg" "$stage/poweroff.jpg" || exit 20
# The stock Wallpaper app's two rendered files use the parent directory's system_data_file type.
# On the S4 restorecon assigns system_app_data_file here, which SurfaceFlinger cannot read.
wallpaper_context=u:object_r:system_data_file:s0
for name in standby poweroff; do
    chown system:system "$stage/$name.jpg" && chmod 600 "$stage/$name.jpg" || exit 20
    chcon "$wallpaper_context" "$stage/$name.jpg" || exit 20
    if [ -e "$name.jpg" ]; then
        original_context=$(stat -c %C "$name.jpg") || exit 20
        cp -p "$name.jpg" "$stage/$name.old" && chcon "$original_context" "$stage/$name.old" || exit 20
    fi
done
old_sleep_path=$(getprop persist.wetao.wallpaper.standby) || exit 20
old_off_path=$(getprop persist.wetao.wallpaper.shutdown) || exit 20
old_sleep_type=$(settings get system standby_wallpaper_type) || exit 20
old_off_type=$(settings get system power_off_wallpaper_type) || exit 20

changing=1
for name in standby poweroff; do
    mv -f "$stage/$name.jpg" "$name.jpg" || exit 20
    [ "$(stat -c %C "$name.jpg")" = "$wallpaper_context" ] || exit 20
done
setprop persist.wetao.wallpaper.standby /data/misc/standby.jpg || exit 20
setprop persist.wetao.wallpaper.shutdown /data/misc/poweroff.jpg || exit 20
settings put system standby_wallpaper_type 2 || exit 20
settings put system power_off_wallpaper_type 3 || exit 20
[ "$(getprop persist.wetao.wallpaper.standby)" = /data/misc/standby.jpg ] &&
    [ "$(getprop persist.wetao.wallpaper.shutdown)" = /data/misc/poweroff.jpg ] &&
    [ "$(settings get system standby_wallpaper_type)" = 2 ] &&
    [ "$(settings get system power_off_wallpaper_type)" = 3 ] || exit 20
changing=0
exit 0
