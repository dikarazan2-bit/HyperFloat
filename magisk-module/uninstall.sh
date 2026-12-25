#!/system/bin/sh
# HyperFloat System Priv-App Uninstall Cleanup

PKG="com.hyperfloat.app"
ACC_SVC="$PKG/$PKG.service.HyperAccessibilityService"
NLS_SVC="$PKG/$PKG.gameturbo.HyperNotificationListener"

# Remove HyperFloat from enabled_accessibility_services cleanly
CURRENT_ACC="$(settings get secure enabled_accessibility_services 2>/dev/null)"
if [ -n "$CURRENT_ACC" ] && [ "$CURRENT_ACC" != "null" ]; then
  CLEANED="$(echo "$CURRENT_ACC" | sed "s|:${ACC_SVC}||g; s|${ACC_SVC}:||g; s|${ACC_SVC}||g")"
  settings put secure enabled_accessibility_services "$CLEANED" >/dev/null 2>&1 || true
fi

cmd notification disallow_listener "$NLS_SVC" >/dev/null 2>&1 || true
rm -rf /data/system/package_cache/* 2>/dev/null || true

exit 0
