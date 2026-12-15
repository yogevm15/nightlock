# NightLock

Locks the phone completely during a configurable night window **when you're at home** (by GPS).
Once a lock starts, it lasts until the end of the window. You can't unlock it, turn off location, change
the time, reboot into safe mode, factory reset or uninstall the app.

Only **excluded apps** still work. By default that's just the phone app, so you can make emergency calls and answer
incoming calls. Excluded apps appear on the lock screen, and the Home button takes you back to it.

## Screenshots
| First run | Configured | Locked |
|---|---|---|
| <img src="docs/1_first_run_light.png" width="250"> | <img src="docs/2_configured_dark.png" width="250"> | <img src="docs/3_lock_screen.png" width="250"> |

The UI is Jetpack Compose with Material 3 and Material You colors taken from your wallpaper.
Screenshots are rendered on the JVM with Robolectric (`./gradlew testDebugUnitTest` writes them to `app/build/screenshots/`).

Maps: [MapLibre](https://maplibre.org/) with [OpenFreeMap](https://openfreemap.org/) tiles (no API key).
Address search: OpenStreetMap Nominatim. Map data © OpenStreetMap contributors.

## Two protection modes
| | **Standard** | **Maximum** |
|---|---|---|
| Work profile | ✅ Works | ❌ Android doesn't allow it with a device owner |
| Setup | In-app checklist | Remove all accounts + Shizuku or adb |
| Locking | Accessibility service sends every non-excluded app back to the lock screen | Lock-task mode (pinning) |
| Uninstall | Device admin; NightLock's own Settings pages are blocked until removal's cool-down passes | Blocked by Android |
| Location off at night | Counts as "home" (fails closed) | Can't be turned off |
| Clock changes | Other apps are blocked while automatic date & time is off | Can't be changed |
| Known bypass | Rebooting into safe mode; factory reset | None |

To switch modes, use **Remove NightLock** (it waits for the cool-down), then set up the other mode.

## How it works
- The app is the phone's **Device Owner**, which is what makes it impossible to remove or bypass.
- A foreground service checks GPS and the clock every 30 s. Alarms re-check it if the service gets killed.
- In the window and within the radius of home → `lockedUntil = window end`. The phone is pinned to a black
  lock screen (lock-task mode). The status bar, home, recents and power menu are disabled, and the lock screen
  becomes the launcher, so it also comes back after a reboot.
- **"End the lock early if I leave home"** (on by default): the lock ends as soon as a fresh GPS fix puts you
  outside the radius, with a margin of at least 50 m so GPS drift indoors doesn't end it. If you come back home
  before the window ends, it locks again. Turn this off and only the end time ends a lock.
- While the app is installed: location can't be switched off, the date/time/time zone must be automatic,
  factory reset and safe mode are blocked, and the app can't be uninstalled or force-stopped.
  Mock (fake GPS) locations are ignored.
- During a lock, USB debugging and file transfer are disabled too.

## Allow list or block list
Choose what happens to apps during the lock:
- **Allow only these** (default: just the phone app). Everything else is locked behind the lock screen.
- **Block these**. Only the listed apps are blocked; the rest of the phone works normally. In Maximum mode, Android
  suspends the blocked apps ("app paused"); in Standard mode, opening one shows a "blocked for the night" screen.

## Anti-cheat: cool-down
After the first save, changes (times, home, radius, adding an excluded app, the cool-down itself) only take effect
after the cool-down (default 24 h, adjustable from Off up to 7 days). Changes that make things **stricter** apply immediately:
removing an allowed app, or adding a blocked app. Switching between allow list and block list always waits. You can't move the bedtime to 4 AM five minutes before bed.
Removing the app works the same way: request it, wait out the cool-down, then press "Remove NightLock now".
That last step only works outside a lock.

## Install (one time)
**Standard mode:** install the APK, open NightLock, choose Standard and follow the checklist.

**Maximum mode:** Device Owner can only be set on a phone with **no accounts on it**.

### Option A: Shizuku (no computer needed)
1. Settings → Passwords & accounts: **remove every account**. Your data stays on the phone.
2. Install [Shizuku](https://shizuku.rikka.app/) and start it with Wireless debugging (or root).
3. Install `NightLock.apk` and open it. Tap **"Set up with Shizuku (make device owner)"** and allow the Shizuku permission.
   NightLock runs `dpm set-device-owner` through Shizuku and shows you the result.
4. Add your accounts back and configure NightLock (step 5 below).

### Option B: adb from a computer

1. Settings → Passwords & accounts: **remove every account** (Google, Samsung, …). Your data stays on the phone.
2. Turn on Developer options → USB debugging.
3. Install the APK and make it the device owner:
   ```
   adb install app-release.apk
   adb shell dpm set-device-owner com.yogev.nightlock/.AdminReceiver
   ```
   If it says there are still accounts on the device, some are hidden: apps like Google Meet, WhatsApp, Telegram
   and Signal keep accounts that Settings doesn't show, and accounts in Private space or dual-app spaces count too.
   With Shizuku, NightLock lists every one of them and can turn the owning app off temporarily (`pm disable-user`:
   nothing is deleted and you stay signed in), then turns it back on once protection is on.
4. Add your accounts back.
5. Open NightLock: set the bedtime and wake-up times, tap the **Home** card to choose your home on the map
   (drag the map under the pin, search an address, or use "my location"), set the radius, then press **Activate**.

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
