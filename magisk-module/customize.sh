#!/system/bin/sh
# HyperFloat System Priv-App Installer (KernelSU / Magisk / APatch)

PKG="com.hyperfloat.app"

ui_print "=============================================="
ui_print "  HyperFloat System Priv-App (HyperOS 2.0)    "
ui_print "=============================================="

if [ -n "$API" ] && [ "$API" -lt 29 ]; then
  abort "! Android 10 (API 29) atau lebih baru dibutuhkan."
fi

# If user previously installed a debug user-app APK (different random debug signature)
# and this is the first time installing the system module, uninstall the old user APK
# so Android PackageManager cleanly activates /system/priv-app/HyperFloat/HyperFloat.apk.
if [ ! -d "/data/adb/modules/hyperfloat_system" ]; then
  OLD_PATH="$(pm path "$PKG" 2>/dev/null | head -n 1)"
  case "$OLD_PATH" in
    *"/data/app/"*)
      ui_print "- Menghapus APK user-app lama agar signature tidak bentrok..."
      pm uninstall "$PKG" >/dev/null 2>&1 || true
      ;;
  esac
fi

ui_print "- Memasang /system/priv-app/HyperFloat/HyperFloat.apk"
ui_print "- Memasang privapp-permissions, default-permissions & Doze whitelist"

# Clear package cache so Android 14-16 immediately registers the new priv-app & XML whitelist
rm -rf /data/system/package_cache/* 2>/dev/null || true

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755

ui_print "- Selesai! Reboot HP kamu sekarang."
ui_print "- Setelah reboot, Overlay, Accessibility, Danmaku,"
ui_print "  Usage Stats, Notifikasi & DND otomatis aktif!"
ui_print "- (Jangan lupa izinkan Root di KernelSU Manager untuk HyperFloat)"
