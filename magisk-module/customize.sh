#!/system/bin/sh
# HyperFloat System Priv-App Installer (KernelSU / Magisk / APatch)

PKG="com.hyperfloat.app"

ui_print "=============================================="
ui_print "  HyperFloat System Priv-App (HyperOS 2.2)    "
ui_print "=============================================="

if [ -n "$API" ] && [ "$API" -lt 29 ]; then
  abort "! Android 10 (API 29) atau lebih baru dibutuhkan."
fi

# NOTE: Do NOT wipe /data/system/package_cache/* (can race with BjiiSu/KernelSU UID scan on Android 16!).
ui_print "- Memasang /system/priv-app/HyperFloat/HyperFloat.apk"
ui_print "- Memasang privapp-permissions, default-permissions & Doze whitelist"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

ui_print "- Selesai! Reboot HP kamu sekarang."
ui_print "- Setelah buka kunci layar, semua izin otomatis aktif"
ui_print "  dan notifikasi mengganggu otomatis disembunyikan!"
