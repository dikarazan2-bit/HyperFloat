#!/system/bin/sh
# HyperFloat Boot Auto-Grant & Auto-Start Service Script (KernelSU / Magisk / APatch)

PKG="com.hyperfloat.app"
ACC_SVC="$PKG/$PKG.service.HyperAccessibilityService"
NLS_SVC="$PKG/$PKG.gameturbo.HyperNotificationListener"

# 1. Wait for Android boot completion (max 90s)
TRIES=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$TRIES" -lt 45 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

# 1b. Safety reset if device rebooted while Game Turbo Tablet/iPad View was active
if [ -f /data/local/tmp/.hyperfloat_wm_override ]; then
  wm size reset >/dev/null 2>&1
  wm density reset >/dev/null 2>&1
  rm -f /data/local/tmp/.hyperfloat_wm_override >/dev/null 2>&1
fi

# 2. Wait for FBE user 0 unlock (/sdcard/Android readable, max 120s) so settings/appops/pm persist cleanly!
TRIES=0
while [ ! -d "/sdcard/Android" ] && [ "$TRIES" -lt 60 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

# 3. Wait for PackageManager to expose com.hyperfloat.app
TRIES=0
while ! pm path "$PKG" >/dev/null 2>&1 && [ "$TRIES" -lt 15 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

if ! pm path "$PKG" >/dev/null 2>&1; then
  exit 0
fi

sleep 2

# Runtime permissions
pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_PHONE_STATE >/dev/null 2>&1
pm grant "$PKG" android.permission.ANSWER_PHONE_CALLS >/dev/null 2>&1

# AppOps permissions (Overlay, Write Settings, Usage Access, Background)
appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
appops set "$PKG" WRITE_SETTINGS allow >/dev/null 2>&1
appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1
appops set "$PKG" RUN_IN_BACKGROUND allow >/dev/null 2>&1
appops set "$PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1
appops set "$PKG" START_FOREGROUND allow >/dev/null 2>&1

# Battery optimization (Doze) & App Standby exemption
am set-standby-bucket "$PKG" active >/dev/null 2>&1
dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1

# Notification Listener (Danmaku) & Do Not Disturb access
cmd notification allow_listener "$NLS_SVC" >/dev/null 2>&1
cmd notification allow_dnd "$PKG" >/dev/null 2>&1

# Safely enable AccessibilityService without clobbering existing enabled services
CURRENT_ACC="$(settings get secure enabled_accessibility_services 2>/dev/null)"
case "$CURRENT_ACC" in
  *"$ACC_SVC"*) ;;
  ""|"null")
    settings put secure enabled_accessibility_services "$ACC_SVC" >/dev/null 2>&1
    ;;
  *)
    settings put secure enabled_accessibility_services "${CURRENT_ACC}:${ACC_SVC}" >/dev/null 2>&1
    ;;
esac
settings put secure accessibility_enabled 1 >/dev/null 2>&1

# Wait briefly for KernelSU/BjiiSu allowlist & ActivityManager broadcast queues to settle
sleep 3

# Auto-start HyperFloat overlay & Game Turbo engine (which also silences persistent notification channels)
am start-foreground-service -n "$PKG/.service.HyperOverlayService" -a com.hyperfloat.action.START >/dev/null 2>&1 || \
  am startservice -n "$PKG/.service.HyperOverlayService" -a com.hyperfloat.action.START >/dev/null 2>&1

exit 0
