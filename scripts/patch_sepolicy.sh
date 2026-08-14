#!/system/bin/sh
# Live-patch SELinux so the camera-remote app (untrusted_app) can read
# /dev/input event devices directly (no root needed by the app itself).
/data/adb/ap/bin/magiskpolicy --live "allow untrusted_app input_device dir { search open read getattr }"
/data/adb/ap/bin/magiskpolicy --live "allow untrusted_app input_device chr_file { open read getattr }"
