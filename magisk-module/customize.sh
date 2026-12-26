#!/system/bin/sh
# HyperFloat System Priv-App Installer (KernelSU / Magisk / APatch)

PKG="com.hyperfloat.app"

ui_print "=============================================="
ui_print "  HyperFloat System Priv-App (HyperOS 2.3.1)  "
ui_print "=============================================="

if [ -n "$API" ] && [ "$API" -lt 29 ]; then
  abort "! Android 10 (API 29) atau lebih baru dibutuhkan."
fi

# Automatically clear any stale /data/app user-update overlay so the newly flashed
# /system/priv-app/HyperFloat/HyperFloat.apk activates immediately after reboot!
pm uninstall-system-updates "$PKG" >/dev/null 2>&1 || true

ui_print "- Memasang /system/priv-app/HyperFloat/HyperFloat.apk"
ui_print "- Memasang privapp-permissions, default-permissions & Doze whitelist"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

ui_print "- Selesai! Reboot HP kamu sekarang."
