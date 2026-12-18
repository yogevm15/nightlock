#!/usr/bin/env bash
# End-to-end test of NightLock on a real Android emulator (Maximum mode = device owner).
#
#   ./gradlew assembleDebug
#   adb install -r app/build/outputs/apk/debug/app-debug.apk
#   ./gradlew -p e2e/pipapp assembleDebug && adb install -r e2e/pipapp/build/outputs/apk/debug/pipapp-debug.apk
#   e2e/run.sh [scenario ...]        # default: all scenarios
#
# Needs: one emulator (x86_64 google_apis image) with NO accounts, so NightLock can become device owner.
# It drives the real app through the debug-only TestHookReceiver: it sets the night window to start now
# and end a few minutes later, moves the emulator's GPS, and checks what the phone actually does:
# lock-task pinning, home app, status bar, restrictions, suspended apps, the PIN lock screen, reboots.
#
# Every scenario ends by checking the phone is FULLY usable again after the lock. That's the part that
# matters most: a lock that never ends is far worse than one that doesn't start.
set -u
PKG=com.yogev.nightlock
HOME_LAT=32.0853; HOME_LON=34.7818
AWAY_LAT=32.1053; AWAY_LON=34.7818   # ~2.2 km north
PIN=1234
LOCK_MIN=${LOCK_MIN:-2}             # length of the test night, minutes
FAILS=0; PASSES=0
CUR=""

a() { adb shell "$@" 2>&1 | tr -d '\r'; }
log() { echo "[$(date +%T)] $*"; }
pass() { PASSES=$((PASSES+1)); echo "    ok   $*"; }
fail() { FAILS=$((FAILS+1)); echo "    FAIL [$CUR] $*"; }
check() { # check "description" command... (passes if the command succeeds)
  local d=$1; shift
  if "$@"; then pass "$d"; else fail "$d"; fi
}

# adb shell joins its arguments into one remote command line, so quote each one (JSON has no ' in it).
hook() { a "am broadcast -a $PKG.TEST -p $PKG $(printf "'%s' " "$@")" | sed -n 's/.*data="\(.*\)"/\1/p'; }
gps() { adb emu geo fix "$2" "$1" >/dev/null; }   # gps LAT LON
minute_now() { local t; t=$(a date +%H:%M); echo $(( 10#${t%:*} * 60 + 10#${t#*:} )); }

# Extra knobs via env: PLACES (json list), UNLOCK_ON_LEAVE (true/false).
settings_json() { # settings_json START END [blockMode] [allowed json] [blocked json]
  local block=${3:-false} allowed=${4:-'["@dialer"]'} blocked=${5:-'[]'}
  local places=${PLACES:-"[{\"name\":\"Home\",\"lat\":$HOME_LAT,\"lon\":$HOME_LON,\"radiusM\":150}]"}
  echo "{\"startMin\":$1,\"endMin\":$2,\"places\":$places,\"cooldownHours\":0,\"unlockOnLeave\":${UNLOCK_ON_LEAVE:-true},\"allowedApps\":$allowed,\"blockMode\":$block,\"blockedApps\":$blocked}"
}

# ---- observations --------------------------------------------------------------------------
lock_task() { a dumpsys activity activities | sed -n 's/.*mLockTaskModeState=\([A-Z]*\).*/\1/p' | head -1; }
top_activity() { a dumpsys activity activities | grep -m1 -E 'topResumedActivity=|ResumedActivity:' | sed 's/.*{[^ ]* [^ ]* \([^ ]*\) .*/\1/'; }
home_app() { a cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1; }
status_bar_disabled() { a dumpsys statusbar | grep -q 'mDisabled1=0x[1-9a-f]'; }
restriction_on() { a dumpsys user | grep -q "$1"; }
suspended() { a dumpsys package "$1" | grep -q 'suspended=true'; }
keyguard_showing() { a dumpsys window | grep -Eq 'mShowingLockscreen=true|isKeyguardShowing=true|KeyguardShowing=true|mKeyguardShowing=true'; }
locked_state() { hook --ez tick true | sed -n 's/^locked=\([a-z]*\).*/\1/p'; }

wait_for() { # wait_for SECONDS command... -> 0 if the command succeeded in time
  local end=$(( $(date +%s) + $1 )); shift
  while [ "$(date +%s)" -lt "$end" ]; do "$@" && return 0; sleep 2; done
  return 1
}
is_locked() { [ "$(locked_state)" = true ]; }
# Read-only (no tick): for checking what the app did on its own, e.g. in deep sleep.
peek_locked() { [ "$(hook | sed -n 's/^locked=\([a-z]*\).*/\1/p')" = "$1" ]; }
is_unlocked() { [ "$(locked_state)" = false ]; }
lock_task_on() { [ "$(lock_task)" = LOCKED ]; }
lock_task_off() { [ "$(lock_task)" = NONE ]; }
home_is_launcher() { home_app | grep -qv "$PKG"; }
home_is_lock() { home_app | grep -q "$PKG"; }
top_is_lock() { top_activity | grep -qE "$PKG/.Lock(Activity|Home)"; }
top_is_launcher() { top_activity | grep -q 'nexuslauncher\|launcher'; }

unlock_screen() { # wake + enter the PIN
  a input keyevent KEYCODE_WAKEUP; sleep 1
  a wm dismiss-keyguard; sleep 1
  if keyguard_showing; then a input text $PIN; a input keyevent KEYCODE_ENTER; sleep 2; fi
}

SHOTS=${SHOTS:-/tmp/nightlock-e2e}
shot() { mkdir -p "$SHOTS"; adb exec-out screencap -p > "$SHOTS/$CUR-$1.png"; }

# Tap the on-screen element whose text is exactly $1 (via a UI dump), like a finger would.
tap_text() {
  a uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local b; b=$(a cat /sdcard/ui.xml | tr '>' '\n' | grep -m1 -E "(text|content-desc)=\"$1\"" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
  [ -n "$b" ] || return 1
  set -- $b; a input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); sleep 2
}

go_home() { a input keyevent KEYCODE_HOME; sleep 2; }

# The phone must be completely normal again: this is what went wrong on a real phone in 2.7.
assert_fully_usable() {
  check "lock flag cleared" wait_for 60 is_unlocked
  check "not pinned (lock-task off)" wait_for 20 lock_task_off
  check "home app is the real launcher ($(home_app))" home_is_launcher
  check "debugging allowed again" eval '! restriction_on no_debugging_features'
  check "USB file transfer allowed again" eval '! restriction_on no_usb_file_transfer'
  unlock_screen
  check "status bar enabled" eval '! status_bar_disabled'
  go_home
  check "HOME shows the launcher ($(top_activity))" wait_for 15 top_is_launcher
  for p in $SUSPEND_PKGS; do check "$p not suspended" eval "! suspended $p"; done
  shot usable
  # Can actually open an app.
  a am start -W -a android.settings.SETTINGS >/dev/null; sleep 2
  check "can open Settings ($(top_activity))" eval 'top_activity | grep -q settings'
  go_home
}

SUSPEND_PKGS="com.android.chrome com.google.android.youtube"

# Set a night from now until now+LOCK_MIN at home and wait for the lock.
start_night() { # start_night [blockMode] [allowed] [blocked]
  local now end; now=$(minute_now); end=$(( (now + LOCK_MIN) % 1440 ))
  gps $HOME_LAT $HOME_LON; sleep 2
  hook --es settings "$(settings_json $now $end "$@")" --ez configured true --ez start true >/dev/null
  sleep 3; gps $HOME_LAT $HOME_LON
  NIGHT_END=$end
}

wait_night_over() { # wait until the clock passes the end minute (+ the service's 30 s loop)
  log "waiting for the night to end at $(printf %02d:%02d $((NIGHT_END/60)) $((NIGHT_END%60)))"
  local deadline=$(( $(date +%s) + LOCK_MIN * 60 + 120 ))
  while [ "$(minute_now)" != "$NIGHT_END" ] && [ "$(date +%s)" -lt $deadline ]; do sleep 5; done
  sleep 40
}

reset_state() {
  hook --es settings "$(settings_json 0 0)" --el lockedUntil 0 --ez configured true --ez tick true >/dev/null
  unlock_screen; go_home
}

# ---- scenarios ---------------------------------------------------------------------------------

sc_allow_list() {
  start_night
  check "locks at home in the window" wait_for 90 is_locked
  check "lock screen pinned (lock-task)" wait_for 20 lock_task_on
  check "lock screen in front" wait_for 10 top_is_lock
  check "home app is the lock screen during the lock" home_is_lock
  check "status bar disabled" status_bar_disabled
  shot lock-screen
  check "USB file transfer off during the lock" restriction_on no_usb_file_transfer
  go_home
  check "HOME stays on the lock screen" top_is_lock
  a am start -a android.settings.SETTINGS >/dev/null 2>&1; sleep 2
  check "Settings can't be opened" top_is_lock
  # The phone's own PIN lock must still protect it during the lock.
  a input keyevent KEYCODE_SLEEP; sleep 2; a input keyevent KEYCODE_WAKEUP; sleep 2
  check "PIN lock screen still shows during the night" keyguard_showing
  unlock_screen
  check "after the PIN: back on the lock screen ($(top_activity))" wait_for 10 top_is_lock
  check "still pinned after the PIN" lock_task_on
  wait_night_over
  assert_fully_usable
}

sc_screen_off_at_end() {
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  a input keyevent KEYCODE_SLEEP   # screen off through the end of the night, like a real night
  wait_night_over
  assert_fully_usable
}

sc_reboot_during_lock() {
  local LOCK_MIN=5   # room for a slow reboot / the leave-and-return steps
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  log "rebooting mid-lock"
  adb reboot; adb wait-for-device
  wait_for 180 eval '[ "$(a getprop sys.boot_completed)" = 1 ]'
  sleep 10
  # Until the PIN is entered after a reboot Android runs nothing of NightLock's; that's fine, the PIN screen is up.
  unlock_screen
  check "still locked after reboot" wait_for 60 is_locked
  check "lock screen back after reboot (top: $(top_activity))" wait_for 60 top_is_lock
  check "pinned again after reboot" wait_for 60 lock_task_on
  shot after-reboot
  wait_night_over
  assert_fully_usable
}

sc_reboot_after_end() {
  local LOCK_MIN=5   # room for a slow reboot / the leave-and-return steps
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  log "powering off until the night is over"
  # Can't keep the emulator off, so: stop NightLock from running and reboot right after the end.
  local deadline=$(( $(date +%s) + LOCK_MIN * 60 + 120 ))
  while [ "$(minute_now)" != "$NIGHT_END" ] && [ "$(date +%s)" -lt $deadline ]; do sleep 5; done
  adb reboot; adb wait-for-device
  wait_for 180 eval '[ "$(a getprop sys.boot_completed)" = 1 ]'
  sleep 20
  unlock_screen
  assert_fully_usable
}

sc_leave_home() {
  local LOCK_MIN=5   # room for a slow reboot / the leave-and-return steps
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  gps $AWAY_LAT $AWAY_LON
  check "leaving home ends the lock early" wait_for 60 is_unlocked
  assert_fully_usable
  gps $HOME_LAT $HOME_LON
  check "coming back home locks again" wait_for 90 is_locked
  wait_night_over
  assert_fully_usable
}

sc_away_all_night() {
  gps $AWAY_LAT $AWAY_LON; sleep 2
  local now end; now=$(minute_now); end=$(( (now + LOCK_MIN) % 1440 ))
  hook --es settings "$(settings_json $now $end)" --ez configured true --ez start true >/dev/null
  sleep 3; gps $AWAY_LAT $AWAY_LON
  # A home fix from under a minute ago can still start a lock; the next fix (≤ 60 s) must end it.
  sleep 70
  check "not locked away from home (after a fresh fix)" is_unlocked
  NIGHT_END=$end; wait_night_over
  assert_fully_usable
}

sc_block_list() {
  start_night true '["@dialer"]' '["com.android.chrome","com.google.android.youtube"]'
  check "locks" wait_for 90 is_locked
  sleep 5
  check "Chrome suspended" suspended com.android.chrome
  check "YouTube suspended" suspended com.google.android.youtube
  check "not pinned in block mode" lock_task_off
  check "home app stays the launcher in block mode" home_is_launcher
  wait_night_over
  assert_fully_usable
}

sc_switch_block_to_allow_next_night() {
  # Block list one night, then allow list: suspended apps must not leak into the next mode.
  sc_block_list
  sc_allow_list
}

# Standard mode: no device owner; the accessibility guard sends other apps back to the lock screen.
to_standard() {
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  hook --ez remove true >/dev/null; sleep 2
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  a dpm set-active-admin $PKG/.AdminReceiver >/dev/null
  a pm grant $PKG android.permission.ACCESS_FINE_LOCATION
  a pm grant $PKG android.permission.ACCESS_BACKGROUND_LOCATION
  a settings put secure enabled_accessibility_services $PKG/.GuardService
  a settings put secure accessibility_enabled 1
  sleep 5
}
back_to_maximum() {
  a settings put secure enabled_accessibility_services '""'
  hook --ez removeAdmin true >/dev/null
  sleep 3
  a dpm set-device-owner $PKG/.AdminReceiver >/dev/null
  sleep 2
}
sc_standard() {
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  hook --ez remove true >/dev/null; sleep 2
  # Android switches automatic time off when the device owner goes away (the app then asks the user to
  # turn it back on); do what the user would.
  check "removal noticed automatic time is off (Android does that)" eval '[ "$(a settings get global auto_time)" = 0 ]'
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  a dpm set-active-admin $PKG/.AdminReceiver >/dev/null
  a pm grant $PKG android.permission.ACCESS_FINE_LOCATION
  a pm grant $PKG android.permission.ACCESS_BACKGROUND_LOCATION
  a settings put secure enabled_accessibility_services $PKG/.GuardService
  a settings put secure accessibility_enabled 1
  sleep 5
  start_night
  check "locks (Standard)" wait_for 90 is_locked
  check "lock screen in front" wait_for 20 top_is_lock
  a am start -a android.settings.SETTINGS >/dev/null 2>&1; sleep 3
  check "Settings is sent back to the lock screen ($(top_activity))" wait_for 10 top_is_lock
  shot standard-lock
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  check "HOME shows the launcher" wait_for 15 top_is_launcher
  a am start -W -a android.settings.SETTINGS >/dev/null; sleep 3
  check "can open Settings ($(top_activity))" eval 'top_activity | grep -q settings'
  go_home
  # Back to Maximum for the next run.
  a settings put secure enabled_accessibility_services '""'
  hook --ez removeAdmin true >/dev/null
  sleep 3
  a dpm set-device-owner $PKG/.AdminReceiver >/dev/null
}

DIALER=com.google.android.dialer
top_is_dialer() { top_activity | grep -q "$DIALER"; }
top_is_chrome() { top_activity | grep -q com.android.chrome; }

# An allowed app (the phone app) opened from the lock screen; the night ends while you're in it.
sc_allowed_app_at_end() {
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  unlock_screen
  a monkey -p $DIALER -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
  check "allowed phone app opens during the lock ($(top_activity))" wait_for 10 top_is_dialer
  check "still pinned inside the allowed app" lock_task_on
  a am start -a android.settings.SETTINGS >/dev/null 2>&1; sleep 2
  check "Settings still can't be opened from the allowed app" eval '! top_activity | grep -q settings'
  go_home
  check "HOME from the allowed app returns to the lock screen" wait_for 10 top_is_lock
  a monkey -p $DIALER -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
  wait_night_over
  assert_fully_usable
}

# Incoming call during a lock: must ring through and be answerable, with or without the phone app allowed.
radio_in_service() { a dumpsys telephony.registry | grep -m1 mServiceState | grep -q "mVoiceRegState=0"; }
call_active() { a dumpsys telecom | grep -E "^\s*Call id=|state" | grep -qE "state=ACTIVE|state:ACTIVE| ACTIVE"; }
call_check() { # call_check [screen_off]
  [ "${1:-}" = screen_off ] && { a input keyevent KEYCODE_SLEEP; sleep 2; }
  adb emu gsm call 5551234 >/dev/null; sleep 6
  shot incoming-call
  check "incoming call screen shows ($(top_activity))" wait_for 15 top_is_dialer
  # Answer it the way a person does: on the call screen (headset button = answer).
  a input keyevent KEYCODE_HEADSETHOOK; sleep 3
  check "call answered and active" wait_for 10 call_active
  adb emu gsm cancel 5551234 >/dev/null; sleep 4
}
sc_return_to_call() {
  local LOCK_MIN=4
  start_night false '[]'
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  adb emu gsm call 5551234 >/dev/null; sleep 6
  a input keyevent KEYCODE_HEADSETHOOK; sleep 3
  check "call active" wait_for 10 call_active
  go_home
  check "HOME during a call shows the lock screen" wait_for 10 top_is_lock
  check "lock screen offers Return to call" wait_for 10 tap_text "Return to call"
  check "back on the call screen ($(top_activity))" wait_for 10 top_is_dialer
  adb emu gsm cancel 5551234 >/dev/null; sleep 4
  check "lock screen after hanging up" wait_for 15 top_is_lock
  wait_night_over
  assert_fully_usable
}

sc_incoming_call_screen_off() {
  local LOCK_MIN=4
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  call_check screen_off
  wait_night_over
  assert_fully_usable
}
sc_incoming_call() {
  local LOCK_MIN=4
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  call_check
  check "back on the lock screen after the call" wait_for 15 top_is_lock
  check "still pinned after the call" lock_task_on
  wait_night_over
  assert_fully_usable
}
sc_incoming_call_no_phone_app() {
  local LOCK_MIN=4
  start_night false '[]'
  check "locks with nothing allowed" wait_for 90 is_locked
  wait_for 20 lock_task_on
  call_check
  wait_night_over
  assert_fully_usable
}
sc_incoming_call_block_list() {
  local LOCK_MIN=4
  start_night true '["@dialer"]' '["@dialer","com.android.chrome"]'
  check "locks" wait_for 90 is_locked
  sleep 5
  check "the phone app is never suspended (calls must work)" eval "! suspended $DIALER"
  call_check
  wait_night_over
  assert_fully_usable
}

# App update in the middle of a lock (adb install -r): the lock must survive the restart.
sc_update_mid_lock() {
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  adb install -r ${APK:-/root/nl.apk} >/dev/null 2>&1
  check "still locked after an update" wait_for 60 is_locked
  check "pinned again after an update ($(top_activity))" wait_for 60 lock_task_on
  check "lock screen in front after an update" wait_for 30 top_is_lock
  wait_night_over
  assert_fully_usable
}

# Android kills the app process (low memory) mid-lock.
sc_killed_mid_lock() {
  start_night
  check "locks" wait_for 90 is_locked
  wait_for 20 lock_task_on
  a su 0 kill -9 "$(a pidof $PKG)"; sleep 3
  go_home
  check "lock screen back after the process died ($(top_activity))" wait_for 60 top_is_lock
  check "pinned again" wait_for 60 lock_task_on
  wait_night_over
  assert_fully_usable
}

# Locks at the second place, not just home.
sc_second_place() {
  local LOCK_MIN=6
  PLACES="[{\"name\":\"Home\",\"lat\":$AWAY_LAT,\"lon\":$AWAY_LON,\"radiusM\":150},{\"name\":\"Mom\",\"lat\":$HOME_LAT,\"lon\":$HOME_LON,\"radiusM\":150}]" \
    start_night
  check "locks at the second place" wait_for 90 is_locked
  gps 32.2053 34.7818   # far from both
  check "leaving both places ends it" wait_for 90 is_unlocked
  gps $AWAY_LAT $AWAY_LON   # arrive at the first place
  check "arriving at the other place locks again" wait_for 90 is_locked
  wait_night_over
  assert_fully_usable
}

# "Unlock when I leave home" off: leaving doesn't end the lock.
sc_no_unlock_on_leave() {
  local LOCK_MIN=4
  UNLOCK_ON_LEAVE=false start_night
  check "locks" wait_for 90 is_locked
  gps $AWAY_LAT $AWAY_LON
  sleep 75
  check "leaving does NOT end the lock when that option is off" is_locked
  wait_night_over
  assert_fully_usable
}

# Deep sleep (Doze): screen off, unplugged, forced idle. The lock must still start and, above all, end.
sc_doze() {
  local now start end; now=$(minute_now); start=$(( (now + 2) % 1440 )); end=$(( (start + 2) % 1440 ))
  gps $HOME_LAT $HOME_LON
  hook --es settings "$(settings_json $start $end)" --ez configured true --ez start true >/dev/null
  sleep 3; gps $HOME_LAT $HOME_LON
  a dumpsys battery unplug; a input keyevent KEYCODE_SLEEP; sleep 2
  a dumpsys deviceidle force-idle >/dev/null
  log "idle: $(a dumpsys deviceidle get deep)"
  NIGHT_END=$start; wait_night_over   # wait for the start
  gps $HOME_LAT $HOME_LON
  check "lock started during deep sleep (by itself)" wait_for 120 peek_locked true
  a dumpsys deviceidle force-idle >/dev/null
  NIGHT_END=$end; wait_night_over
  # Don't wake the phone before checking: the release must have happened in deep sleep.
  # (The status bar is checked after unlocking: with the screen off the PIN screen itself disables parts of it.)
  check "released during deep sleep (by itself): unpinned" lock_task_off
  check "released during deep sleep (by itself): launcher is home" home_is_launcher
  check "released during deep sleep (by itself): USB restriction cleared" eval '! restriction_on no_usb_file_transfer'
  a dumpsys deviceidle unforce >/dev/null; a dumpsys battery reset
  assert_fully_usable
}

# A stricter change during the lock (block one more app) applies right away.
sc_stricter_mid_lock() {
  start_night true '["@dialer"]' '["com.google.android.youtube"]'
  check "locks" wait_for 90 is_locked
  sleep 5
  check "YouTube suspended" suspended com.google.android.youtube
  check "Chrome not suspended yet" eval "! suspended com.android.chrome"
  hook --es settings "$(settings_json 0 0 true '["@dialer"]' '["com.google.android.youtube","com.android.chrome"]' | sed "s/\"startMin\":0,\"endMin\":0/\"startMin\":$(( (NIGHT_END - LOCK_MIN + 1440) % 1440 )),\"endMin\":$NIGHT_END/")" --ez tick true >/dev/null
  sleep 3
  check "Chrome blocked right away mid-lock" suspended com.android.chrome
  wait_night_over
  assert_fully_usable
}

# Fake GPS (mock provider) far away must not end the lock.
sc_mock_location() {
  local LOCK_MIN=5
  start_night
  check "locks" wait_for 90 is_locked
  a appops set com.android.shell android:mock_location allow
  a cmd location providers add-test-provider gps >/dev/null 2>&1
  a cmd location providers set-test-provider-enabled gps true >/dev/null 2>&1
  for i in 1 2 3 4 5 6; do a cmd location providers set-test-provider-location gps --location $AWAY_LAT,$AWAY_LON >/dev/null 2>&1; sleep 12; done
  check "fake GPS far away does NOT end the lock" is_locked
  a cmd location providers remove-test-provider gps >/dev/null 2>&1
  gps $HOME_LAT $HOME_LON
  wait_night_over
  assert_fully_usable
}

sc_standard_incoming_call() {
  local LOCK_MIN=4
  to_standard
  start_night false '[]'
  check "locks (Standard, nothing allowed)" wait_for 90 is_locked
  check "lock screen in front" wait_for 20 top_is_lock
  adb emu gsm call 5551234 >/dev/null; sleep 6
  shot standard-call
  # Standard mode: the call arrives as a heads-up notification; tap Answer like a person would.
  a cmd statusbar expand-notifications; sleep 3   # the guard must leave the shade open during a call
  check "Answer button visible (shade stays open during a call)" tap_text Answer
  check "call answered and active" wait_for 10 call_active
  sleep 3
  check "call screen stays in front, not bounced to the lock screen ($(top_activity))" wait_for 5 top_is_dialer
  shot standard-in-call
  adb emu gsm cancel 5551234 >/dev/null; sleep 4
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  back_to_maximum
}

sc_standard_block_list() {
  local LOCK_MIN=3
  to_standard
  start_night true '["@dialer"]' '["com.android.chrome"]'
  check "locks (Standard, block list)" wait_for 90 is_locked
  unlock_screen; go_home
  check "launcher usable during a block-list lock" wait_for 10 top_is_launcher
  a monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  check "blocked app (Chrome) is sent to the lock screen ($(top_activity))" wait_for 10 top_is_lock
  a am start -W -a android.settings.SETTINGS >/dev/null; sleep 3
  check "unblocked app (Settings) works ($(top_activity))" eval 'top_activity | grep -q settings'
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  a monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  check "Chrome opens after the night ($(top_activity))" wait_for 10 top_is_chrome
  go_home
  back_to_maximum
}

# Standard mode can't stop you turning location off, so "location off" counts as home (fails closed).
sc_standard_location_off() {
  local LOCK_MIN=3
  to_standard
  start_night
  check "locks" wait_for 90 is_locked
  a cmd location set-location-enabled false; sleep 2
  gps $AWAY_LAT $AWAY_LON
  sleep 70
  check "still locked with location off" is_locked
  a cmd location set-location-enabled true
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  back_to_maximum
}

sc_standard_reboot_during_lock() {
  local LOCK_MIN=6
  to_standard
  start_night
  check "locks" wait_for 90 is_locked
  adb reboot; adb wait-for-device
  wait_for 180 eval '[ "$(a getprop sys.boot_completed)" = 1 ]'
  sleep 15; unlock_screen
  check "still locked after reboot" wait_for 60 is_locked
  go_home
  check "lock screen back after reboot (Standard, top: $(top_activity))" wait_for 90 top_is_lock
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  check "launcher after the night" wait_for 15 top_is_launcher
  back_to_maximum
}

sc_block_list_reboot() {
  local LOCK_MIN=6
  start_night true '["@dialer"]' '["com.android.chrome"]'
  check "locks" wait_for 90 is_locked
  sleep 5
  check "Chrome suspended" suspended com.android.chrome
  adb reboot; adb wait-for-device
  wait_for 180 eval '[ "$(a getprop sys.boot_completed)" = 1 ]'
  sleep 15; unlock_screen
  check "Chrome still suspended after reboot" wait_for 30 suspended com.android.chrome
  check "home is the launcher in block mode after reboot" home_is_launcher
  wait_night_over
  unlock_screen
  assert_fully_usable
}

# A change scheduled for "after the cool-down" comes due in the middle of a lock: it must wait for the lock to end.
sc_pending_during_lock() {
  local LOCK_MIN=3
  start_night
  check "locks" wait_for 90 is_locked
  local now_ms; now_ms=$(hook | sed -n 's/.*now=\([0-9]*\).*/\1/p')
  # Pending: end the night right now (earlier). Due in 20 s, i.e. mid-lock.
  local m; m=$(minute_now)
  hook --es pending "$(settings_json $m $m)" --el pendingApplyAt $((now_ms + 20000)) >/dev/null
  sleep 45
  check "pending change NOT applied mid-lock" eval 'hook --ez tick true | grep -q "pending=true"'
  check "still locked" is_locked
  wait_night_over
  check "pending change applied after the lock" wait_for 60 eval 'hook --ez tick true | grep -q "pending=false"'
  assert_fully_usable
}

# Random taps and swipes all over NightLock's own screens: hunting for crashes.
sc_monkey() {
  reset_state
  adb logcat -c
  a monkey -p $PKG --pct-syskeys 0 --pct-appswitch 5 --throttle 50 -s ${MONKEY_SEED:-4242} -v ${MONKEY_EVENTS:-3000} >/dev/null 2>&1
  go_home
  check "no crash in random UI events" eval '! adb logcat -d | grep -qE "FATAL EXCEPTION"'
  adb logcat -d | grep -A15 "FATAL EXCEPTION" | head -30
  # An ANR only counts if NightLock's own code was blocking the main thread (not the emulator's slow renderer).
  local f; f=$(a su 0 ls -t /data/anr/ 2>/dev/null | head -1)
  if [ -n "$f" ] && adb logcat -d | grep -q "ANR in $PKG"; then
    check "no ANR in NightLock code" eval '! a su 0 cat /data/anr/$f | sed -n "/\"main\" prio/,/^\$/p" | grep -q "com.yogev.nightlock"'
  fi
  check "still device owner after the monkey" eval "a dpm list-owners | grep -q $PKG"
}

# Maximum mode's always-on protections (outside a lock too).
sc_baseline_maximum() {
  reset_state
  for r in no_factory_reset no_safe_boot no_config_date_time no_config_location; do
    check "restriction $r is on" restriction_on $r
  done
  check "NightLock can't be uninstalled" eval "! a pm uninstall $PKG | grep -q Success"
  a cmd location set-location-enabled false; sleep 3; hook --ez tick true >/dev/null; sleep 2
  check "location can't stay off" eval '[ "$(a settings get secure location_mode)" != 0 ]'
  check "automatic time is on" eval '[ "$(a settings get global auto_time)" = 1 ]'
  check "not pinned outside a lock" lock_task_off
  check "home is the launcher outside a lock" home_is_launcher
}

# Standard mode: NightLock's own Settings pages are blocked while protected, until removal's cool-down passes.
sc_standard_settings_guard() {
  to_standard
  hook --es settings "$(settings_json 0 0)" --ez configured true --el deactivateAt 0 --ez tick true >/dev/null
  unlock_screen
  a am force-stop com.android.settings
  a am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$PKG >/dev/null 2>&1; sleep 4
  check "NightLock's app-info page is blocked ($(top_activity))" eval '! top_activity | grep -q settings'
  a am start -a android.settings.SETTINGS >/dev/null 2>&1; sleep 3
  check "the rest of Settings works ($(top_activity))" eval 'top_activity | grep -q settings'
  go_home
  a am start -a android.intent.action.DELETE -d package:$PKG >/dev/null 2>&1; sleep 4
  check "uninstall dialog is blocked ($(top_activity))" eval '! top_activity | grep -qi "packageinstaller\|uninstall"'
  go_home
  a am start -n "'com.android.settings/.Settings\$DeviceAdminSettingsActivity'" >/dev/null 2>&1; sleep 4
  check "device-admin list opens" eval 'top_activity | grep -q DeviceAdminSettings'
  tap_text NightLock; sleep 4
  check "NightLock's deactivate page is blocked ($(top_activity))" eval '! top_activity | grep -q DeviceAdminAdd'
  go_home
  a am start -a android.settings.ACCESSIBILITY_SETTINGS >/dev/null 2>&1; sleep 4
  check "Accessibility settings list stays usable ($(top_activity))" eval 'top_activity | grep -q AccessibilitySettings'
  tap_text NightLock; sleep 3
  check "accessibility toggle page for NightLock is blocked ($(top_activity))" eval '! top_activity | grep -q settings'
  go_home
  a monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 5
  check "NightLock's own screen is left alone by the guard ($(top_activity))" eval 'top_activity | grep -q "$PKG/.MainActivity"'
  go_home
  hook --el deactivateAt 1 >/dev/null   # removal requested and its cool-down is over
  a am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$PKG >/dev/null 2>&1; sleep 4
  check "after the removal cool-down the page opens ($(top_activity))" eval 'top_activity | grep -q settings'
  go_home
  hook --el deactivateAt 0 >/dev/null
  back_to_maximum
}

sc_removal() {
  hook --ez remove true >/dev/null; sleep 2
  check "no longer device owner" eval "! a dpm list-owners | grep -q $PKG"
  check "home app is the launcher" home_is_launcher
  check "can be uninstalled" eval "a pm uninstall $PKG | grep -q Success"
}

# Picture-in-picture and split screen: a blocked app can be visible without being "in front".
# Uses the stand-in app from e2e/pipapp (built and installed by the caller, see the header).
PIPAPP=com.yogev.pipapp
pip_start() { a am force-stop $PIPAPP; a am start -n $PIPAPP/.Main --ez pip true >/dev/null; sleep 4; }
pip_visible() { a dumpsys activity activities | grep -q "A=[0-9]*:$PIPAPP.*visible=true.*mode=pinned"; }
pipapp_visible() { a dumpsys activity activities | grep -q "A=[0-9]*:$PIPAPP.*visible=true"; }
pipapp_gone() { ! pipapp_visible; }
split_with_chrome() { # PipTest in the bottom half, Chrome (focused) on top
  a am force-stop $PIPAPP; a am start -n $PIPAPP/.Main >/dev/null; sleep 3
  local tid; tid=$(a dumpsys activity activities | sed -n "s/.*Task{[0-9a-f]* #\([0-9]*\) type=standard A=[0-9]*:$PIPAPP.*/\1/p" | head -1)
  a am start -a android.intent.action.VIEW -d about:blank com.android.chrome >/dev/null; sleep 3
  a dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage "$tid" 1 >/dev/null; sleep 3
  a input tap 540 500; sleep 2
}
in_split() { a dumpsys accessibility | grep -q TYPE_SPLIT_SCREEN_DIVIDER; }
need_pipapp() { a pm path $PIPAPP >/dev/null 2>&1 || { fail "install e2e/pipapp first"; return 1; }; }

pip_case() { # pip_case MODE-LABEL [start_night args...]
  local label=$1; shift
  pip_start
  check "PiP window showing before the night" pip_visible
  start_night "$@"
  check "locks ($label)" wait_for 90 is_locked
  check "blocked app's PiP window is gone ($label)" wait_for 10 pipapp_gone
  a am start -n $PIPAPP/.Main --ez pip true >/dev/null 2>&1; sleep 5
  check "PiP opened during the lock is gone too ($label)" wait_for 10 pipapp_gone
  shot "$label"
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  pip_start
  check "PiP works again after the night ($label)" pip_visible
  a am force-stop $PIPAPP; go_home
}
sc_pip() {
  need_pipapp || return; local LOCK_MIN=3
  pip_case "Maximum allow list"
  pip_case "Maximum block list" true '["@dialer"]' "[\"$PIPAPP\"]"
}
sc_standard_pip() {
  need_pipapp || return; local LOCK_MIN=3
  to_standard
  pip_case "Standard allow list"
  pip_case "Standard block list" true '["@dialer"]' "[\"$PIPAPP\"]"
  back_to_maximum
}
sc_standard_split() {
  need_pipapp || return; local LOCK_MIN=3
  to_standard
  split_with_chrome
  check "split screen with the blocked app before the night" in_split
  # Block list: Chrome (focused) is allowed, PipTest in the other half isn't.
  start_night true '["@dialer"]' "[\"$PIPAPP\"]"
  check "locks (Standard, split screen)" wait_for 90 is_locked
  check "blocked app in the other half is gone" wait_for 15 pipapp_gone
  check "split screen ended ($(top_activity))" wait_for 10 eval '! in_split'
  shot split
  # Put it back in split screen during the lock.
  unlock_screen
  split_with_chrome
  check "blocked app can't come back in split screen" wait_for 15 pipapp_gone
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  split_with_chrome
  check "split screen works after the night" in_split
  a am force-stop $PIPAPP; a am force-stop com.android.chrome; go_home
  back_to_maximum
}

# ---- Mixtures: block list with places / leaving, Standard with leaving, time-zone changes mid-lock.
BLOCK='["com.android.chrome"]'
sc_block_list_leave_home() {
  local LOCK_MIN=6
  start_night true '["@dialer"]' "$BLOCK"
  check "locks (block list)" wait_for 90 is_locked
  check "Chrome suspended" wait_for 15 suspended com.android.chrome
  gps $AWAY_LAT $AWAY_LON
  check "leaving home ends the block-list lock" wait_for 90 is_unlocked
  check "Chrome unsuspended after leaving" wait_for 15 eval '! suspended com.android.chrome'
  gps $HOME_LAT $HOME_LON
  check "coming back locks again" wait_for 90 is_locked
  check "Chrome suspended again" wait_for 15 suspended com.android.chrome
  wait_night_over
  assert_fully_usable
}
sc_block_list_second_place() {
  local LOCK_MIN=6
  PLACES="[{\"name\":\"Home\",\"lat\":$AWAY_LAT,\"lon\":$AWAY_LON,\"radiusM\":150},{\"name\":\"Mom\",\"lat\":$HOME_LAT,\"lon\":$HOME_LON,\"radiusM\":150}]" \
    start_night true '["@dialer"]' "$BLOCK"
  check "locks at the second place (block list)" wait_for 90 is_locked
  check "Chrome suspended" wait_for 15 suspended com.android.chrome
  gps 32.2053 34.7818   # far from both
  check "leaving both places ends it" wait_for 90 is_unlocked
  check "Chrome unsuspended" wait_for 15 eval '! suspended com.android.chrome'
  wait_night_over
  assert_fully_usable
}
sc_block_list_no_unlock_on_leave() {
  local LOCK_MIN=4
  UNLOCK_ON_LEAVE=false start_night true '["@dialer"]' "$BLOCK"
  check "locks (block list)" wait_for 90 is_locked
  gps $AWAY_LAT $AWAY_LON
  sleep 75
  check "leaving does NOT end it with that option off" is_locked
  check "Chrome still suspended" suspended com.android.chrome
  wait_night_over
  assert_fully_usable
}
sc_standard_leave_home() {
  local LOCK_MIN=6
  to_standard
  start_night
  check "locks (Standard)" wait_for 90 is_locked
  check "lock screen in front" wait_for 20 top_is_lock
  gps $AWAY_LAT $AWAY_LON
  check "leaving home ends the Standard lock" wait_for 90 is_unlocked
  unlock_screen; go_home
  a am start -W -a android.settings.SETTINGS >/dev/null; sleep 3
  check "Settings opens after leaving ($(top_activity))" eval 'top_activity | grep -q settings'
  gps $HOME_LAT $HOME_LON
  check "coming back locks again (Standard)" wait_for 90 is_locked
  check "lock screen in front again ($(top_activity))" wait_for 20 top_is_lock
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  check "HOME shows the launcher" wait_for 15 top_is_launcher
  back_to_maximum
}
tz_now() { a date +%Z; }
far_zone() { # a real zone at least 6 hours away from the phone's, so the test night is long over there
  local off; off=$(a date +%z); local h=$(( 10#${off:1:2} * (${off:0:1}1) ))
  [ $h -le 3 ] && echo Asia/Tokyo || echo America/Los_Angeles
}
# The shell user can't suggest a time zone; root can (emulator only). Maximum refuses it even then.
as_root() { adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; }
as_shell() { adb unroot >/dev/null 2>&1; sleep 3; adb wait-for-device; }
set_zone() { a cmd time_zone_detector suggest_manual_time_zone --zone_id "$1" >/dev/null 2>&1; }
sc_timezone_mid_lock() {   # Maximum: the time zone can't be changed, the lock carries on
  local LOCK_MIN=4 zone0; zone0=$(a getprop persist.sys.timezone)
  start_night
  check "locks" wait_for 90 is_locked
  as_root
  a cmd time_zone_detector set_auto_detection_enabled false >/dev/null 2>&1
  set_zone "$(far_zone)"; sleep 5
  check "automatic time zone stays on (Maximum)" eval '[ "$(a settings get global auto_time_zone)" = 1 ]'
  check "time zone unchanged ($(a getprop persist.sys.timezone))" eval '[ "$(a getprop persist.sys.timezone)" = "$zone0" ]'
  check "still locked" is_locked
  as_shell
  wait_night_over
  assert_fully_usable
}
sc_standard_timezone_mid_lock() {   # Standard, block list (Settings usable): changing the zone must not free blocked apps
  local LOCK_MIN=4 zone0; zone0=$(a getprop persist.sys.timezone)
  to_standard
  start_night true '["@dialer"]' "$BLOCK"
  check "locks (Standard, block list)" wait_for 90 is_locked
  unlock_screen; go_home
  as_root
  a cmd time_zone_detector set_auto_detection_enabled false >/dev/null 2>&1
  set_zone "$(far_zone)"; sleep 5
  check "time zone changed by hand ($(a getprop persist.sys.timezone))" eval '[ "$(a getprop persist.sys.timezone)" != "$zone0" ]'
  check "still locked after picking a zone where it's morning" is_locked
  a monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  check "blocked app (Chrome) still blocked ($(top_activity))" eval '! top_is_chrome'
  shot tz
  set_zone "$zone0"; a cmd time_zone_detector set_auto_detection_enabled true >/dev/null 2>&1; sleep 3
  as_shell
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; go_home
  a monkey -p com.android.chrome -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  check "Chrome opens after the night ($(top_activity))" wait_for 10 top_is_chrome
  go_home
  back_to_maximum
}

# ---- Removing NightLock through its own UI, like a user would.
tap_scroll() { # tap_scroll TEXT: scroll the main screen down until TEXT shows, then tap it
  local i; for i in 1 2 3 4 5 6 7 8 9 10; do tap_text "$1" && return 0; a input swipe 540 1800 540 700 300; sleep 1; done; return 1
}
open_main() { a am start -W -f 0x10008000 -n $PKG/.MainActivity >/dev/null; sleep 3; }   # fresh task
removal_ui() { # removal_ui LABEL: request removal (24 h cool-down), cancel, then remove once the cool-down is over
  local label=$1
  hook --es settings "$(settings_json 0 0 | sed 's/"cooldownHours":0/"cooldownHours":24/')" --el deactivateAt 0 --ez tick true >/dev/null
  open_main
  check "Request removal button ($label)" tap_scroll "Request removal"
  sleep 2
  check "cool-down shown, no Remove now yet ($label)" eval 'tap_scroll "Cancel request" >/dev/null && ! tap_text "Remove now"'
  # (that tap cancelled the request) -> request again, then let the cool-down pass
  open_main; tap_scroll "Request removal" >/dev/null; sleep 1
  check "request saved ($label)" eval 'hook | grep -q "configured=true"'
  hook --el deactivateAt 1 >/dev/null
  open_main
  check "Remove now offered after the cool-down ($label)" tap_scroll "Remove now"
  check "confirm dialog ($label)" tap_text "Remove"
  sleep 4
}
sc_removal_ui() {
  removal_ui Maximum
  check "no longer device owner" eval "! a dpm list-owners | grep -q $PKG"
  check "home app is the launcher ($(home_app))" home_is_launcher
  check "not pinned" lock_task_off
  check "Chrome not suspended" eval '! suspended com.android.chrome'
  check "Android's date & time page opened for automatic time ($(top_activity))" eval 'top_activity | grep -qi "settings"'
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  go_home
  check "NightLock could now be uninstalled (not protected)" eval "! a dumpsys device_policy | grep -q 'admin=.*$PKG'"
  # Standard mode removal.
  to_standard
  hook --ez configured true >/dev/null
  removal_ui Standard
  check "device admin removed (Standard)" eval "! a dumpsys device_policy | grep -q '$PKG/.AdminReceiver'"
  check "accessibility guard off (Standard)" eval '! a settings get secure enabled_accessibility_services | grep -q GuardService'
  a settings put global auto_time 1; a settings put global auto_time_zone 1
  go_home
  a dpm set-device-owner $PKG/.AdminReceiver >/dev/null; sleep 2
  hook --ez configured true >/dev/null
}

# ---- Alarms during a lock: a ringing alarm must always be stoppable.
CLOCK=com.google.android.deskclock
alarm_ringing() { a dumpsys audio | grep -q "state:started attr:AudioAttributes: usage=USAGE_ALARM"; }
alarm_quiet() { ! alarm_ringing; }
set_alarm_in() { # set_alarm_in MINUTES
  local t h m; t=$(a date -d "@$(( $(a date +%s) + 60 * $1 ))" +%H:%M); h=$((10#${t%:*})); m=$((10#${t#*:}))
  a am start -a android.intent.action.SET_ALARM --ei android.intent.extra.alarm.HOUR $h --ei android.intent.extra.alarm.MINUTES $m \
    --ez android.intent.extra.alarm.SKIP_UI true >/dev/null 2>&1
}
clear_alarms() { # dismiss whatever rings or is snoozed, so scenarios don't leak alarms into each other
  local i; for i in 1 2 3; do a am start -a android.intent.action.DISMISS_ALARM --es android.intent.extra.alarm.SEARCH_MODE android.next >/dev/null 2>&1; sleep 2; done
  a am force-stop $CLOCK
}
top_is_alarm() { top_activity | grep -q "$CLOCK/.*AlarmActivity"; }
alarm_stoppable() { top_is_alarm || { top_is_lock && tap_text "Stop alarm" >/dev/null 2>&1 && return 0; }; return 1; }
stop_alarm() { # with whatever is in front: the clock's alarm screen (swipe) or NightLock's lock screen (Stop alarm)
  if top_is_alarm; then a input swipe 540 1920 1000 1920 400; else tap_text "Stop alarm"; fi; sleep 4
}
awake() { a dumpsys power | grep -q "mWakefulness=Awake"; }
alarm_case() { # alarm_case LABEL SCREEN(on|off) [start_night args...]
  local label=$1 screen=$2; shift 2
  local LOCK_MIN=6
  unlock_screen; go_home
  set_alarm_in 2
  start_night "$@"
  check "locks ($label)" wait_for 90 is_locked
  [ "$screen" = off ] && { a input keyevent KEYCODE_SLEEP; sleep 2; }
  check "alarm rings ($label)" wait_for 170 alarm_ringing
  sleep 6
  check "screen is on for the alarm ($label)" awake
  shot "$label"
}
sc_alarm_during_lock() {
  # Maximum, allow list, screen off: the clock's own alarm screen shows; swipe to stop; back to the lock.
  alarm_case "Maximum, screen off" off
  check "a Stop control is on screen ($(top_activity))" eval 'top_is_alarm || top_is_lock'
  stop_alarm
  check "stopping it works" wait_for 10 alarm_quiet
  check "back on the lock screen ($(top_activity))" wait_for 10 top_is_lock
  check "still pinned" lock_task_on
  check "status bar disabled again" status_bar_disabled
  wait_night_over
  assert_fully_usable
  clear_alarms
  # Screen on: NightLock's own Stop alarm button.
  alarm_case "Maximum, screen on" on
  check "lock screen offers Stop alarm" wait_for 10 tap_text "Stop alarm"
  check "Stop alarm stops it" wait_for 10 alarm_quiet
  check "back on the lock screen ($(top_activity))" wait_for 10 top_is_lock
  wait_night_over
  assert_fully_usable
  clear_alarms
}
sc_alarm_snooze() {
  alarm_case "Maximum, snooze" on
  check "lock screen offers Snooze" wait_for 10 tap_text "Snooze"
  check "Snooze silences it" wait_for 10 alarm_quiet
  check "the alarm is snoozed, not gone" eval 'a dumpsys notification | grep -q "Snoozed Alarms"'
  wait_night_over
  assert_fully_usable
  clear_alarms
}
sc_block_list_alarm() {
  # The clock app on the block list: never suspended, its alarm screen shows.
  alarm_case "Maximum, clock on the block list" off true '["@dialer"]' "[\"$CLOCK\",\"com.android.chrome\"]"
  check "clock app not suspended" eval "! suspended $CLOCK"
  check "Chrome suspended" suspended com.android.chrome
  check "the clock's alarm screen is in front ($(top_activity))" wait_for 10 top_is_alarm
  a input swipe 540 1920 1000 1920 400; sleep 4
  check "swiping Stop stops it" wait_for 10 alarm_quiet
  wait_night_over
  assert_fully_usable
  clear_alarms
}
sc_standard_alarm() {
  to_standard
  alarm_case "Standard, screen off" off
  sleep 5
  check "a Stop control is on screen ($(top_activity))" eval 'top_is_alarm || top_is_lock'
  stop_alarm
  check "stopping it works" wait_for 10 alarm_quiet
  a monkey -p $CLOCK -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  check "with no alarm ringing, the clock app is blocked again ($(top_activity))" wait_for 10 top_is_lock
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  clear_alarms
  back_to_maximum
}

# ---- Standard mode, optional notification access: locked apps' notifications are held back until the lock ends.
pip_notify() { a am start -n $PIPAPP/.Main --ez notify true >/dev/null 2>&1; sleep 3; }
pip_notification_shown() { a cmd notification list 2>/dev/null | grep -q "$PIPAPP"; }
pip_notification_hidden() { ! pip_notification_shown; }
# Leftovers from an interrupted run: bring back anything still snoozed, then clear the test app's notifications.
pip_notify_reset() {
  local k; for k in $(a dumpsys notification | sed -n "s/.*key: \([^ ]*$PIPAPP[^ ]*\) until:.*/\1/p"); do
    a "cmd notification unsnooze '$k'" >/dev/null 2>&1; done
  a am force-stop $PIPAPP; a cmd notification cancel_all $PIPAPP >/dev/null 2>&1; sleep 1
}
locked_until() { hook | sed -n 's/.*lockedUntil=\([0-9]*\).*/\1/p'; }
snoozed_until() { a dumpsys notification | sed -n "s/.*key: [^ ]*$PIPAPP[^ ]* until: \([0-9]*\).*/\1/p" | tail -1; }
# Held back until the lock ends, in one go: a notification coming back from snooze alerts again, so shorter
# slices would buzz the phone all night.
snoozed_to_lock_end() { local u l; u=$(snoozed_until); l=$(locked_until); [ -n "$u" ] && [ -n "$l" ] && [ $(( u - l )) -gt -5000 ] && [ $(( u - l )) -lt 5000 ]; }
sc_standard_notifications() {
  need_pipapp || return; local LOCK_MIN=5
  to_standard
  a cmd notification allow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  a pm grant $PIPAPP android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  pip_notify_reset
  pip_notify; go_home
  check "a blocked app's notification shows during the day" wait_for 10 pip_notification_shown
  start_night true '["@dialer"]' "[\"$PIPAPP\"]"
  check "locks (Standard, block list)" wait_for 90 is_locked
  check "its notification is held back when the lock starts" wait_for 15 pip_notification_hidden
  check "held back until the lock ends, in one go ($(snoozed_until) vs $(locked_until))" snoozed_to_lock_end
  pip_notify; go_home
  check "a new one during the lock is held back too" wait_for 15 pip_notification_hidden
  check "also until the lock ends" snoozed_to_lock_end
  shot notifications
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  check "they come back after the lock" wait_for 60 pip_notification_shown
  # Allow list: everything not allowed is held back.
  pip_notify; go_home
  check "shows during the day (allow list next)" wait_for 10 pip_notification_shown
  start_night
  check "locks (Standard, allow list)" wait_for 90 is_locked
  check "held back with an allow list too" wait_for 15 pip_notification_hidden
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  check "back after the lock" wait_for 60 pip_notification_shown
  a am force-stop $PIPAPP; go_home
  back_to_maximum
  # Maximum mode with the listener still allowed: suspension hides them; the listener stays out of it.
  pip_notify; go_home
  start_night true '["@dialer"]' "[\"$PIPAPP\"]"
  check "locks (Maximum, block list)" wait_for 90 is_locked
  check "nothing snoozed by NightLock in Maximum mode" eval '[ -z "$(snoozed_until)" ]'
  wait_night_over
  assert_fully_usable
  check "notification still there after the night" wait_for 30 pip_notification_shown
  a cmd notification disallow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  a am force-stop $PIPAPP; go_home
}

sc_standard_notifications_leave_home() {
  # The lock ends early (left home): held-back notifications come back then, not at the original wake-up time.
  need_pipapp || return; local LOCK_MIN=8
  to_standard
  a cmd notification allow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  a pm grant $PIPAPP android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  pip_notify_reset
  start_night true '["@dialer"]' "[\"$PIPAPP\"]"
  check "locks (Standard, block list)" wait_for 90 is_locked
  pip_notify; go_home
  check "notification held back during the lock" wait_for 15 pip_notification_hidden
  check "until the lock ends" snoozed_to_lock_end
  gps $AWAY_LAT $AWAY_LON
  check "leaving home ends the lock" wait_for 90 is_unlocked
  check "the notification comes back right away, not at wake-up" wait_for 60 pip_notification_shown
  gps $HOME_LAT $HOME_LON
  check "coming back locks again" wait_for 90 is_locked
  check "held back again" wait_for 30 pip_notification_hidden
  check "until the lock ends" snoozed_to_lock_end
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  check "back after the lock" wait_for 60 pip_notification_shown
  a cmd notification disallow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  a am force-stop $PIPAPP; go_home
  back_to_maximum
}

work_start() { a am start --user "$1" -n $PIPAPP/.Main >/dev/null 2>&1; sleep 4; }
work_notify() { a am start --user "$1" -f 0x10008000 -n $PIPAPP/.Main --ez notify true >/dev/null 2>&1; sleep 3; }
work_notification_shown() { a cmd notification list 2>/dev/null | grep "$PIPAPP" | grep -q "^$1|"; }
work_snoozed_to_lock_end() { local u l; l=$(locked_until)
  u=$(a dumpsys notification | sed -n "s/.*key: $1|$PIPAPP[^ ]* until: \([0-9]*\).*/\1/p" | tail -1)
  [ -n "$u" ] && [ -n "$l" ] && [ $(( u - l )) -gt -5000 ] && [ $(( u - l )) -lt 5000 ]; }
sc_standard_work_profile() {
  # Standard mode only (a device owner can't have a work profile added). The work copy of an app follows the
  # same rules as the personal one: blocked during the lock, notifications held back, back to normal after.
  need_pipapp || return; local LOCK_MIN=6 uid
  to_standard
  a cmd notification allow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  pip_notify_reset
  uid=$(a pm create-user --profileOf 0 --managed work | sed -n 's/.*id \([0-9]*\).*/\1/p')
  check "work profile created (user ${uid:-none})" eval '[ -n "$uid" ]'
  if [ -z "$uid" ]; then back_to_maximum; return; fi
  a am start-user -w $uid >/dev/null; a pm install-existing --user $uid $PIPAPP >/dev/null
  a pm grant --user $uid $PIPAPP android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  work_start $uid
  check "work app opens during the day ($(top_activity))" eval 'top_activity | grep -q $PIPAPP'
  go_home
  # Allow list (the test app isn't allowed).
  start_night
  check "locks (Standard, allow list, work profile)" wait_for 90 is_locked
  unlock_screen; work_start $uid
  check "the work copy of a not-allowed app is blocked ($(top_activity))" wait_for 15 top_is_lock
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  unlock_screen; work_start $uid
  check "work app opens after the lock ($(top_activity))" eval 'top_activity | grep -q $PIPAPP'
  go_home
  # Block list with the test app blocked: the work copy too, and its notifications.
  work_notify $uid; go_home
  check "a work notification shows during the day" wait_for 10 work_notification_shown $uid
  start_night true '["@dialer"]' "[\"$PIPAPP\"]"
  check "locks (Standard, block list, work profile)" wait_for 90 is_locked
  check "the work notification is held back when the lock starts" wait_for 15 eval '! work_notification_shown $uid'
  check "until the lock ends" work_snoozed_to_lock_end $uid
  unlock_screen; work_start $uid
  check "the work copy of a blocked app is blocked ($(top_activity))" wait_for 15 eval '! top_activity | grep -q $PIPAPP'
  a am start -W -a android.settings.SETTINGS >/dev/null; sleep 3
  check "a not-blocked app still opens ($(top_activity))" eval 'top_activity | grep -q settings'
  go_home
  wait_night_over
  check "lock flag cleared" wait_for 60 is_unlocked
  check "work notification back after the lock" wait_for 60 work_notification_shown $uid
  unlock_screen; work_start $uid
  check "work app opens after the lock ($(top_activity))" eval 'top_activity | grep -q $PIPAPP'
  go_home
  a cmd notification disallow_listener $PKG/.NotificationGuard >/dev/null 2>&1
  a pm remove-user $uid >/dev/null
  check "work profile removed" eval '! a pm list users | grep -q "{$uid:"'
  back_to_maximum
}

sc_call_during_alarm() {
  # An alarm rings, then a call comes in: the call can be answered, and afterwards the alarm can still be stopped.
  alarm_case "Maximum, call during alarm" on
  adb emu gsm call 5551234 >/dev/null; sleep 6
  check "incoming call screen shows over the alarm ($(top_activity))" wait_for 15 top_is_dialer
  a input keyevent KEYCODE_HEADSETHOOK; sleep 3
  check "call answered" wait_for 10 call_active
  adb emu gsm cancel 5551234 >/dev/null; sleep 5
  if alarm_ringing; then
    check "after the call: a Stop control ($(top_activity))" eval 'top_is_alarm || top_is_lock'
    stop_alarm
  fi
  check "alarm stopped" wait_for 15 alarm_quiet
  check "back on the lock screen ($(top_activity))" wait_for 15 top_is_lock
  check "still pinned" lock_task_on
  wait_night_over
  assert_fully_usable
  clear_alarms
}
sc_alarm_leave_home() {
  # The alarm rings and you leave home: the lock ends, the alarm keeps working and can be stopped normally.
  alarm_case "Maximum, leave home during alarm" on
  gps $AWAY_LAT $AWAY_LON
  check "leaving ends the lock" wait_for 90 is_unlocked
  check "not pinned" wait_for 20 lock_task_off
  if alarm_ringing; then
    a am start -a android.intent.action.DISMISS_ALARM --es android.intent.extra.alarm.SEARCH_MODE android.next >/dev/null 2>&1
  fi
  check "alarm stopped" wait_for 15 alarm_quiet
  gps $HOME_LAT $HOME_LON
  wait_night_over
  assert_fully_usable
  clear_alarms
}
sc_alarm_second_place() {
  # Locked at a second place; the alarm there works the same.
  local LOCK_MIN=6
  unlock_screen; go_home; set_alarm_in 2
  PLACES="[{\"name\":\"Home\",\"lat\":$AWAY_LAT,\"lon\":$AWAY_LON,\"radiusM\":150},{\"name\":\"Mom\",\"lat\":$HOME_LAT,\"lon\":$HOME_LON,\"radiusM\":150}]" \
    start_night
  check "locks at the second place" wait_for 90 is_locked
  a input keyevent KEYCODE_SLEEP; sleep 2
  check "alarm rings" wait_for 170 alarm_ringing
  sleep 6
  check "screen on for the alarm" awake
  check "a Stop control ($(top_activity))" eval 'top_is_alarm || top_is_lock'
  stop_alarm
  check "alarm stopped" wait_for 15 alarm_quiet
  wait_night_over
  assert_fully_usable
  clear_alarms
}

# `source e2e/run.sh` just loads the helpers (for poking around by hand).
[ "${BASH_SOURCE[0]}" = "$0" ] || return 0

ALL="allow_list screen_off_at_end leave_home away_all_night block_list reboot_during_lock reboot_after_end switch_block_to_allow_next_night allowed_app_at_end incoming_call incoming_call_no_phone_app incoming_call_block_list update_mid_lock killed_mid_lock second_place no_unlock_on_leave doze stricter_mid_lock mock_location standard incoming_call_screen_off standard_incoming_call standard_block_list standard_location_off standard_reboot_during_lock block_list_reboot pending_during_lock monkey return_to_call baseline_maximum standard_settings_guard pip standard_pip standard_split block_list_leave_home block_list_second_place block_list_no_unlock_on_leave standard_leave_home timezone_mid_lock standard_timezone_mid_lock removal_ui alarm_during_lock alarm_snooze block_list_alarm standard_alarm standard_notifications standard_notifications_leave_home call_during_alarm alarm_leave_home alarm_second_place standard_work_profile"
NEW2="standard_incoming_call standard_block_list standard_location_off standard_reboot_during_lock block_list_reboot pending_during_lock monkey"
NEW="allowed_app_at_end incoming_call incoming_call_no_phone_app incoming_call_block_list incoming_call_screen_off standard_incoming_call update_mid_lock killed_mid_lock second_place no_unlock_on_leave doze stricter_mid_lock mock_location"
SCENARIOS=${*:-$ALL}
[ "$SCENARIOS" = new ] && SCENARIOS=$NEW
[ "$SCENARIOS" = new2 ] && SCENARIOS=$NEW2
[ "$SCENARIOS" = new8 ] && SCENARIOS="standard_work_profile"
[ "$SCENARIOS" = new7 ] && SCENARIOS="standard_notifications standard_notifications_leave_home call_during_alarm alarm_leave_home alarm_second_place"
[ "$SCENARIOS" = new5 ] && SCENARIOS="alarm_during_lock alarm_snooze block_list_alarm standard_alarm removal_ui"
[ "$SCENARIOS" = new4 ] && SCENARIOS="block_list_leave_home block_list_second_place block_list_no_unlock_on_leave standard_leave_home timezone_mid_lock standard_timezone_mid_lock"
[ "$SCENARIOS" = new3 ] && SCENARIOS="pip standard_pip standard_split"

a dpm list-owners | grep -q $PKG || { echo "NightLock isn't device owner: adb shell dpm set-device-owner $PKG/.AdminReceiver"; exit 2; }
a locksettings set-pin $PIN >/dev/null 2>&1 || true
for s in $SCENARIOS; do
  CUR=$s
  log "=== $s"
  # Random input (monkey) can reach Quick Settings outside a lock and switch airplane mode on: no calls after.
  [ "$(a settings get global airplane_mode_on)" = 1 ] && { log "airplane mode was on; switching it off"
    a cmd connectivity airplane-mode disable; wait_for 90 radio_in_service || log "radio still not in service"; sleep 5; }
  reset_state
  "sc_$s"
done
echo
echo "passed $PASSES, failed $FAILS"
[ $FAILS -eq 0 ]
