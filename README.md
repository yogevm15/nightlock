# NightLock

Locks the phone completely during a configurable night window **when you're at home** (by GPS).
Once a lock starts, it lasts until the end of the window. You can't unlock it, turn off location, change
the time, reboot into safe mode, factory reset or uninstall the app.

The only thing that still works is the **phone app**, so you can make emergency calls and answer incoming calls.

## How it works
- The app is the phone's **Device Owner**, which is what makes it impossible to remove or bypass.
- A foreground service checks GPS and the clock every 30 s. Alarms re-check it if the service gets killed.
- In the window and within the radius of home → `lockedUntil = window end`. The phone is pinned to a black
  lock screen (lock-task mode). The status bar, home, recents and power menu are disabled, and the lock screen
  becomes the launcher, so it also comes back after a reboot.
- The lock does **not** end if you leave home. Only the end time ends it.
- While the app is installed: location can't be switched off, the date/time/time zone must be automatic,
  factory reset and safe mode are blocked, and the app can't be uninstalled or force-stopped.
  Mock (fake GPS) locations are ignored.
- During a lock, USB debugging and file transfer are disabled too.

## Anti-cheat: cool-down
After the first save, **any change** (times, home, radius, the cool-down itself) only takes effect after the
cool-down (default 24 h). You can't move the bedtime to 4 AM five minutes before bed.
Removing the app works the same way: request it, wait out the cool-down, then press "Remove NightLock now".
That last step only works outside a lock.

## Install (one time)
Device Owner can only be set on a phone with **no accounts on it**:

1. Settings → Passwords & accounts: **remove every account** (Google, Samsung, …). Your data stays on the phone.
2. Turn on Developer options → USB debugging.
3. Install the APK and make it the device owner:
   ```
   adb install app-release.apk
   adb shell dpm set-device-owner com.yogev.nightlock/.AdminReceiver
   ```
   (If it says "already several accounts on the device", an account is still there. Check work profiles,
   Samsung/Xiaomi accounts and WhatsApp/Signal "accounts" too.)
4. Add your accounts back.
5. Open NightLock: set the start and end times, tap "Use my current location as home" while you're at home,
   set the radius (150 m by default) and press **Save**.

## Updating
Build with the **same signing key** (`release.jks`, not in git) and run `adb install -r app-release.apk`
during the day. Debugging is only blocked during a lock, but Android turns USB debugging off when a lock starts,
so you may need to switch it back on.

> ⚠️ Back up `release.jks` + `keystore.properties`. Without them you can't update the app.
> The only way out is the in-app removal, with its cool-down.

## Build
```
./gradlew assembleRelease   # needs keystore.properties + release.jks at the repo root
./gradlew assembleDebug
```
