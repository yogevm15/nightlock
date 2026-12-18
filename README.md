# NightLock

Locks your Android phone during a night window you choose, **but only when GPS shows you're at home**
(or at any other place you add, like a partner's place).
Once a lock starts it lasts until wake-up. There's no unlock button, and NightLock blocks the usual ways around it.

You decide what still works at night:
- **Allow only these:** everything is locked except a few apps. By default that's just the phone app.
- **Block these:** the phone works normally, except for the apps you list.

**Calls and alarms always work.** Whatever you choose, you can answer calls and make emergency calls during every
lock (the phone app can't be blocked), a ringing alarm can always be stopped or snoozed (alarm apps can't be blocked,
and the lock screen shows **Stop alarm** and **Snooze** while one rings), and your PIN lock screen stays on.

Download the APK from [Releases](https://github.com/yogevm15/nightlock/releases).

## Screenshots
| Setup | Main screen | Places | Lock screen |
|---|---|---|---|
| <img src="docs/1_setup.png" width="200"> | <img src="docs/2_main.png" width="200"> | <img src="docs/7_places.png" width="200"> | <img src="docs/3_lock_screen.png" width="200"> |

| Apps during the lock | Cool-down | Block list at night |
|---|---|---|
| <img src="docs/4_apps.png" width="200"> | <img src="docs/5_cooldown.png" width="200"> | <img src="docs/6_blocked.png" width="200"> |

## Two protection modes
| | **Standard** (recommended) | **Maximum** |
|---|---|---|
| Setup | In-app checklist, a couple of minutes | Shizuku or adb, with all accounts removed during setup |
| Work profile | ✅ Works | ❌ Android doesn't allow it alongside a device owner |
| Locking | An accessibility service sends every non-allowed app back to the lock screen | Lock-task mode (screen pinning); blocked apps are suspended |
| Uninstall | Device admin; NightLock's own Settings pages are blocked until removal's cool-down passes | Blocked by Android |
| Location off at night | Counts as "home" (fails closed) | Can't be turned off |
| Clock changes | Other apps are blocked while automatic date & time is off | Can't be changed |
| Locked apps' notifications | Held back until the lock ends if you give NightLock notification access (optional); otherwise they still show | Hidden |
| Known bypass | Safe mode, factory reset | None |

To switch modes, use **Remove NightLock** (it waits for the cool-down), then set up the other mode.

## How it works
- A foreground service checks GPS and the clock every 30 s. Alarms bring it back if Android kills it.
- **Places:** home, plus any others you add (each with its own name and radius). In the night window and inside
  any of them, the phone locks until wake-up. The lock screen shows the clock,
  how long is left, the apps you allowed, an emergency call button, and **Return to call** during a call.
- **Unlock when I leave home** (on by default): a fresh GPS fix outside every place ends the lock. There's a margin
  of at least 50 m so GPS drift indoors doesn't end it. If you come back before wake-up, it locks again.
  Fake (mock) GPS locations are ignored.
- **Maximum mode:** NightLock is the phone's Device Owner. During a lock the status bar, home, recents and power
  menu are disabled, and the lock screen becomes the launcher, so it comes back after a reboot. Your PIN lock screen
  keeps working during the lock. When the lock ends, your normal launcher is the home app again. At all times,
  location can't be switched off, the date, time and time zone stay automatic, safe mode and factory reset are
  blocked, and NightLock can't be uninstalled or force-stopped. USB debugging and file transfer are off during a lock.
- **Standard mode:** NightLock watches which app is in front and sends anything not allowed back to the lock screen.
  A blocked app's picture-in-picture window is closed, and split screen with a blocked app ends.
  Device admin stops a plain uninstall, and NightLock's own pages in Settings are blocked while it's protecting you.

## Cool-down (anti-cheat)
After the first save, changes wait for the cool-down before they apply: times, removing or moving a place, allowing
or unblocking an app, switching between allow and block list, and the cool-down itself. The default is 24 h, and you
can pick anything from Off to 7 days. The exceptions are changes that make things **stricter**: adding a place,
removing an allowed app or blocking another app applies right away. (Moving a place adds the new spot right away
and keeps the old one until the cool-down ends.) You can't move bedtime to 4 AM five minutes before bed, and a scheduled
change can be cancelled at any time before it applies.

Removing NightLock works the same way: request it, wait out the cool-down, then press **Remove NightLock now**.
That last step only works outside a lock.

## Install
### Standard mode
Install the APK, open NightLock, pick **Standard** and follow the checklist: location "Allow all the time",
restricted settings (for apps installed outside the Play Store), the accessibility service, device admin and
battery optimization.

### Maximum mode
Android only lets an app become Device Owner on a phone with **no accounts on it**. Your data stays on the phone,
and you add the accounts back afterwards.

1. Settings → Passwords & accounts: remove every account (Google, Samsung, …).
2. Make NightLock the device owner, either way:
   - **Shizuku (no computer):** install [Shizuku](https://shizuku.rikka.app/), start it with Wireless debugging,
     then in NightLock choose **Maximum → Shizuku → Grant & activate**.
   - **adb from a computer:** turn on USB debugging, then
     ```
     adb install NightLock.apk
     adb shell dpm set-device-owner com.yogev.nightlock/.AdminReceiver
     ```
3. Add your accounts back.

**"There are already some accounts on the device"** even after removing them all? Some are hidden: apps like Google
Meet, WhatsApp, Telegram, Signal and Instagram keep accounts that Settings doesn't show, and accounts in Private space
or dual-app spaces count too. With Shizuku, NightLock lists every one and can **turn the owning app off for now**
(`pm disable-user`). Nothing is deleted and you stay signed in, and the app is turned back on automatically once
protection is on.

**Lots of Google accounts?** On Android 16 and older you may not have to remove them. Tap **Keep** next to them:
during activation NightLock turns Google Play services off for a few seconds, becomes device owner, and turns it
straight back on. While Play services is off, Android treats those accounts as gone, so Google contacts and calendars
are cleared and download again, and changes that hadn't synced can be lost. **Android 17 counts the accounts of
turned-off apps too, so there you have to remove the accounts** (Settings → Passwords & accounts) and add them back
afterwards.

If any app is still turned off after activation (for example because Shizuku stopped), NightLock's main screen shows
an **Apps still turned off** card with a button to turn them back on.

### Then configure
Set bedtime and wake-up, tap the **Home** card to pick your home on the map (drag the map under the pin, search
an address, or use your location), set the radius, choose the apps, and press **Activate**. Use **Add a place**
for other places where the phone should lock too.

## Updating
Install a newer APK signed with the **same key** (`release.jks`, not in git) during the day, or use
`adb install -r`. Android turns USB debugging off during a lock in Maximum mode, so you may need to switch it back on.

> ⚠️ Back up `release.jks` + `keystore.properties`. Without them you can't update the app,
> and the only way out is the in-app removal, with its cool-down.

## Build
```
./gradlew assembleRelease     # needs keystore.properties + release.jks at the repo root
./gradlew assembleDebug
./gradlew testDebugUnitTest   # unit tests + screenshots in app/build/screenshots/
```
### End-to-end test on an emulator
`e2e/run.sh` runs real nights on an Android emulator: it sets the night to start now and end two minutes later,
moves the emulator's GPS, and checks what the phone does. It checks pinning, the home app, the status bar, the PIN
lock screen, block-list suspension, leaving home, reboots during and after a lock, incoming calls, and blocked apps
in picture-in-picture or split screen (with a small stand-in app, `e2e/pipapp`). Every scenario ends by
checking that the phone is **fully usable** again. Run it before every release:
```
./gradlew assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dpm set-device-owner com.yogev.nightlock/.AdminReceiver   # emulator without accounts
./gradlew -p e2e/pipapp assembleDebug && adb install -r e2e/pipapp/build/outputs/apk/debug/pipapp-debug.apk
e2e/run.sh
```
Debug builds include a test hook receiver and keep adb on during a lock, so the test can watch from outside.

The UI is Jetpack Compose with Material 3 and Material You colors from your wallpaper. The screenshots above are
rendered on the JVM with Robolectric. MapLibre can't render there, so the tests use a pre-rendered map image
(`app/src/test/resources/home_map.png`).

Maps: [MapLibre](https://maplibre.org/) with [OpenFreeMap](https://openfreemap.org/) tiles (no API key).
Address search: OpenStreetMap Nominatim. Map data © OpenStreetMap contributors.
