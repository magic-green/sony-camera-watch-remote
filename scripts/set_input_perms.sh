#!/system/bin/sh
# 相机遥控 App (com.jsaiworld.camerawifi) 读取物理输入设备所需
# 该表 App 无 root(APatch 策略拦截 su)，故将输入设备设为全局可读，
# 使 App 能直接 cat /dev/input/eventX，无需 App 提权。
# 按设备名匹配，避免重启后 event 编号变化导致改错设备。
for dev in /dev/input/event*; do
    name=$(cat /sys/class/input/$(basename "$dev")/device/name 2>/dev/null)
    case "$name" in
        "gpio-keys"|"madev") chmod 666 "$dev" ;;
    esac
done
