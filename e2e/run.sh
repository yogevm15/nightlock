#!/usr/bin/env bash
# End-to-end test of NightLock on a real Android emulator (Maximum mode = device owner).
#
#   ./gradlew assembleDebug
#   adb install -r app/build/outputs/apk/debug/app-debug.apk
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

settings_json() { # settings_json START END [blockMode] [allowed json] [blocked json]
  local block=${3:-false} allowed=${4:-'["@dialer"]'} blocked=${5:-'[]'}
  echo "{\"startMin\":$1,\"endMin\":$2,\"places\":[{\"name\":\"Home\",\"lat\":$HOME_LAT,\"lon\":$HOME_LON,\"radiusM\":150}],\"cooldownHours\":0,\"unlockOnLeave\":true,\"allowedApps\":$allowed,\"blockMode\":$block,\"blockedApps\":$blocked}"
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

sc_removal() {
  hook --ez remove true >/dev/null; sleep 2
  check "no longer device owner" eval "! a dpm list-owners | grep -q $PKG"
  check "home app is the launcher" home_is_launcher
  check "can be uninstalled" eval "a pm uninstall $PKG | grep -q Success"
}

# `source e2e/run.sh` just loads the helpers (for poking around by hand).
[ "${BASH_SOURCE[0]}" = "$0" ] || return 0

ALL="allow_list screen_off_at_end leave_home away_all_night block_list reboot_during_lock reboot_after_end switch_block_to_allow_next_night standard"
SCENARIOS=${*:-$ALL}

a dpm list-owners | grep -q $PKG || { echo "NightLock isn't device owner: adb shell dpm set-device-owner $PKG/.AdminReceiver"; exit 2; }
a locksettings set-pin $PIN >/dev/null 2>&1 || true
for s in $SCENARIOS; do
  CUR=$s
  log "=== $s"
  reset_state
  "sc_$s"
done
echo
echo "passed $PASSES, failed $FAILS"
[ $FAILS -eq 0 ]
