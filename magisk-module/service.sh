#!/system/bin/sh
# HyperFloat Boot Auto-Grant & Auto-Start Service Script (KernelSU / Magisk / APatch)

PKG="com.hyperfloat.app"
ACC_SVC="$PKG/$PKG.service.HyperAccessibilityService"
NLS_SVC="$PKG/$PKG.gameturbo.HyperNotificationListener"

# Wait for Android boot completion (max 90s)
TRIES=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$TRIES" -lt 45 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

# Wait for PackageManager to register com.hyperfloat.app (max 30s)
TRIES=0
while ! pm path "$PKG" >/dev/null 2>&1 && [ "$TRIES" -lt 15 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

if ! pm path "$PKG" >/dev/null 2>&1; then
  exit 0
fi

# Give system_server a moment to finish unlocking user 0 services
sleep 4

# 1. Runtime permissions
pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_PHONE_STATE >/dev/null 2>&1
pm grant "$PKG" android.permission.ANSWER_PHONE_CALLS >/dev/null 2>&1

# 2. AppOps permissions (Overlay, Write Settings, Usage Access, Background)
appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1
appops set "$PKG" WRITE_SETTINGS allow >/dev/null 2>&1
appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1
appops set "$PKG" RUN_IN_BACKGROUND allow >/dev/null 2>&1
appops set "$PKG" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1

# 3. Battery optimization (Doze) exemption
dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1

# 4. Notification Listener (Danmaku) & Do Not Disturb access
cmd notification allow_listener "$NLS_SVC" >/dev/null 2>&1
cmd notification allow_dnd "$PKG" >/dev/null 2>&1

# 5. Safely enable AccessibilityService without clobbering existing enabled services
CURRENT_ACC="$(settings get secure enabled_accessibility_services 2>/dev/null)"
case "$CURRENT_ACC" in
  *"$ACC_SVC"*)
    # Already enabled
    ;;
  ""|"null")
    settings put secure enabled_accessibility_services "$ACC_SVC" >/dev/null 2>&1
    ;;
  *)
    settings put secure enabled_accessibility_services "${CURRENT_ACC}:${ACC_SVC}" >/dev/null 2>&1
    ;;
esac
settings put secure accessibility_enabled 1 >/dev/null 2>&1

# 6. Auto-start HyperFloat overlay & Game Turbo engine
am start-foreground-service -n "$PKG/.service.HyperOverlayService" -a com.hyperfloat.action.START >/dev/null 2>&1 || \
  am startservice -n "$PKG/.service.HyperOverlayService" -a com.hyperfloat.action.START >/dev/null 2>&1

exit 0
