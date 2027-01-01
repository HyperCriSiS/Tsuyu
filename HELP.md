# Tsuyu help

The app explains setup and starting on its own screens. This page covers the main settings and the cases the app links to when something goes wrong.

## Set up

Tsuyu needs the rights of adb or root. It gets them in one of three ways:

- **Wireless debugging**, Android 11 or newer, no computer needed. Do this while connected to Wi-Fi:
  1. Open **Settings > About phone** and tap **Build number** seven times. This unlocks Developer options.
  2. Tap **Pair** in Tsuyu, then **Developer options** in the guide. Turn on **USB debugging** and **Wireless debugging**.
  3. Tap the text **Wireless debugging**, then **Pair device with pairing code**. Enter the code in the notification from Tsuyu.
  4. Go back to Tsuyu and tap **Start**. Pairing is needed only once.
- **A computer**, any Android version. Turn on **USB debugging**, connect the device and allow the computer on its screen. Then run the command that Tsuyu shows under **Start from a computer**. It needs `adb` from the [Android platform tools](https://developer.android.com/tools/releases/platform-tools). Without root, repeat this after each reboot.
- **Root**. Tap **Start** and allow root access.

If a step fails, see [Troubleshooting](#troubleshooting).

### If Android refuses the installation

From 2027 on, Google wants Android to install only apps whose developer is registered with Google. This is planned to reach APKs that you download yourself as well, step by step and country by country. Tsuyu is not registered. You can still install it:

- **From a computer**, without any waiting: `adb install shizuku-v….apk`, with the name of the file you downloaded. Android does not check what adb installs.
- **On the device**, after allowing apps of unregistered developers once. Android asks you to turn on Developer options, to restart the device and to wait one day. Do this before you uninstall Shizuku, so that you are not without either of them for a day.

While Tsuyu runs, its updates are not affected. See [Updates](#updates).

## Start on boot

Tsuyu can start itself after a reboot. With root, turning on **Start on boot** is enough. Without root, this needs:

- Android 11 or newer. Android TV works with any version: before Android 13 it uses **Network debugging**, which has to stay on.
- A Wi-Fi connection. Without Wi-Fi, Tsuyu waits and starts once a network is connected.
- Pairing with Wireless debugging, done once in the app.
- Battery optimization turned off for Tsuyu. The app asks for this when you turn on **Start on boot**.
- The permission `WRITE_SECURE_SETTINGS`, so Tsuyu can turn on Wireless debugging by itself.
- On Android 18: **Keep wireless debugging on** set to **Only on trusted Wi-Fi** or **Always**. Apps can no longer turn on Wireless debugging there, so it has to stay on for the next start. If you restart the device on a Wi-Fi that is not trusted, turn on Wireless debugging by hand afterwards.

Tsuyu receives `WRITE_SECURE_SETTINGS` automatically the first time you start it by hand. On some devices, installing or updating Tsuyu with the system package installer removes the permission again. Start Tsuyu once by hand, or grant it from a computer:

```
adb shell pm grant moe.shizuku.privileged.api android.permission.WRITE_SECURE_SETTINGS
```

Some OnePlus, OPPO and realme devices refuse this permission, even from a computer. Tsuyu can start by itself there only while Wireless debugging is on already: set **Keep wireless debugging on** to **Only on trusted Wi-Fi** or **Always**. If a reboot turns Wireless debugging off, a notification asks you to turn it on, and the start goes on from there. With **TCP mode**, Tsuyu also comes back after a crash without Wi-Fi.

On Android 11 and 12, Wireless debugging forgets which networks you allowed. After each reboot, tap **Allow** when Android asks whether to allow debugging on this network.

The **Log** tab, filtered by **Boot**, shows every step of the last start on boot and why it failed.

## Tsuyu keeps stopping

Tsuyu stops when the system ends its service. Common causes:

- **Developer options or USB debugging turned off.** Both must stay on while Tsuyu runs.
- **USB switches when the screen locks.** With any other **Default USB configuration** in Developer options than *No data transfer*, Android restarts adb each time the screen locks. **Diagnostics** in Settings shows this and can change it.
- **Battery optimization.** Set the battery usage of Tsuyu to *Unrestricted*.
- **Auto Blocker** on Samsung devices. Turn it off under **Security and privacy** in the settings of the device. Depending on the version of One UI, it turns itself back on after 30 minutes unless you turn that off too.
- **Restricted adb permissions.** Some manufacturers limit what adb may do. The app shows a hint when it detects this. See [Limited adb permissions](#limited-adb-permissions).

Turn on **Watchdog** in Settings so Tsuyu restarts itself after a crash. **Check that Tsuyu responds** also restarts Tsuyu when it stops responding. It checks every few minutes while the screen is on. With **Also check while the screen is off**, the device wakes briefly for each check. Each crash and restart is listed in the **Log** tab. If you turn USB debugging off yourself, the watchdog turns itself off too and tells you. The notification lets you choose when it comes back: in 30 minutes, in 3 hours, or after the next reboot. After one of the two times Tsuyu also starts again, which turns USB debugging back on.

If Tsuyu stops three times in a row, each time soon after its start, the watchdog pauses and tells you. It tries again every 15 minutes, and goes on as usual once Tsuyu stays or you start it yourself.

## Limited adb permissions

Some manufacturers take rights away from adb. Tsuyu then starts, but apps cannot get access or some of their functions fail. An option in Developer options usually lifts the limit. Restart Tsuyu after changing it.

| Device | Option |
|---|---|
| Xiaomi, Redmi, POCO | Turn on **USB debugging (Security settings)** |
| OPPO, OnePlus, realme | Turn on **Disable permission monitoring**. On ColorOS 17 it is called **Disable system optimization** |

Other manufacturers may use other names. On some OnePlus and OPPO devices with Android 17 the option is gone. An app that Tsuyu cannot give the permission to can still be allowed with **Allow anyway**. With root, none of this applies.

## Start options

These options are in Settings under **Connection**.

- **TCP mode** lets Tsuyu restart without Wi-Fi, as long as Tsuyu has run once since the device started. The ADB port stays open on the network while TCP mode is on, so use it only on networks you trust. **TCP port** sets the port (default 5555).
- **Start with adb root** starts the service with root rights over ADB. The option is there only on systems whose ADB can get them, such as LineageOS, and only without a root app. Every app you allow then has root rights, not just those of ADB, so it is off by default. On LineageOS, turn on **Rooted debugging** in Developer options first. ADB itself has root rights only while Tsuyu starts. If it does not get them, Tsuyu starts as usual.
- **Keep wireless debugging on** decides what happens to Wireless debugging once Tsuyu runs. While it is on, computers paired before can connect over the same network.
  - **Off**: Tsuyu turns it off again after each start.
  - **Only on trusted Wi-Fi**: it stays on in the networks you choose under **Trusted networks**. Tsuyu turns it off on any other Wi-Fi and on again when you are back. This works as long as the service runs, also while the app is closed, and needs no location access.
  - **Always**: Tsuyu leaves it on after each start. Up to Android 16, Android itself turns it off when the Wi-Fi connection ends, and it stays off until Tsuyu starts again.
- **Turn off USB debugging automatically** turns USB debugging off when you stop Tsuyu by hand. In TCP mode this also closes the TCP port. On Android 18, turn USB debugging on again by hand before the next start, because apps can no longer do that.
- **Disable adb authorization timeout** keeps Android from forgetting authorized computers and apps that did not connect for 7 days. It is the same option as in Developer options and applies to the whole device.


## Automation

Apps like Tasker and MacroDroid can start and stop Tsuyu and ask for its state with a broadcast intent. Open **Tools > Control Tsuyu with automation apps > View intents** for the exact action, package, class and the `auth` token. The token keeps other apps from starting, stopping or asking about Tsuyu. If you regenerate it, update your automations. An automation app that Android identifies is tied to its signing certificate after its first valid intent. If that app is later signed differently, regenerate the token.

The status intent answers as an ordered broadcast: result code 1 while Tsuyu runs, 0 otherwise, and the state (`running`, `starting`, `stopping`, `stopped` or `crashed`) as result data. A wrong token or switched-off intents leave the result data empty, so check the data, not only the code. Send it with an app that reads the result, or from a shell:

```
am broadcast -a moe.shizuku.privileged.api.STATUS -n moe.shizuku.privileged.api/moe.shizuku.manager.receiver.ManualStatusReceiver --es auth <token>
```

On Android 10 and older without root, the start intent works only after ADB over TCP is enabled from a computer:

```
adb tcpip 5555
```

## App access

Tap an allowed app in the list on the home screen to see and limit what it may use. With the access log on, a tap opens the log instead, which leads to the permissions. Long-press apps to select several of them and turn them on or off, or apply a template to all of them at once. The top of the dialog shows where the app was installed from, when, and the start of its signing certificate, as in an access request.

When an app loses its access or gets fewer rights, everything it started through Tsuyu ends, also commands that run in the background of a terminal. Allowing it again does not start them again. Tsuyu also closes the app itself, so save your work before a timed access runs out. An app that had shell or user service access can hide a process from this. If you do not trust it anymore, restart the device. On Android 7 and 8, scripts without an interpreter line are not covered.

If Tsuyu says that it lost its list of app access, the file with the access of all apps was gone or damaged when the service started. The apps ask again. If you have a backup, **Restore** brings their access and limits back.

In a work profile and for other users, Tsuyu manages the apps there and uses the service of the main user. Start and stop it in the main profile. A request names the profile if it comes from another one.

A few apps share a user ID in Android. They get access together.

- **System services**: call Android's system services directly.
- **Shell commands**: run commands with adb or root rights.
- **User service**: run the app's own code in a process with adb or root rights.
- **Freeze, hide, suspend and stop apps or their parts**: change the state of other apps.
- **Install and uninstall apps**: install, update and remove other apps.
- **Clear app data and cache**: delete what other apps stored.
- **Change app operations**: change what Android's app operations allow other apps to do.
- **Grant and revoke permissions**: change the permissions of other apps.
- **Change settings**: change Android's system settings.
- **Notice app changes**: be told when apps are installed, updated or removed.
- **Notice app operation changes**: be told when app ops change.

An app that may run shell commands or a user service can do everything else too. Limit those two first if you want the other limits to matter. **System services** reach most of the rest too, such as permissions and settings, unless you pick single services. Under **System services** you can pick single services from a list. An app that may also run shell commands or a user service can get around this list. A service that is not in the list, such as one that comes with an Android update, is blocked as soon as you uncheck any. Saving with no service selected turns **System services** off.

### Access requests

When an app asks for access, the dialog shows where it was installed from, when, and the start of its signing certificate. Tap or long press the signature to copy the full fingerprint. Be careful if:

- The app was installed less than a day ago (shown with a warning icon).
- It comes from an unknown source (a file or adb) although you installed it from a store.
- The signature differs from the one the developer publishes.

An app in a private space and a clone of an app cannot ask. Turn them on in the app list. Their request is listed in the **Log** tab.

### Block new requests

With **Block new requests** on, apps without access are denied without being asked. Apps that already have access keep it. Each denial is listed in the **Log** tab.

### Confirm access with screen lock

With **Confirm access with screen lock** on, Tsuyu asks for biometrics or the screen lock before an app gets access. This covers the request dialog, the switches in Tsuyu's app lists, **Turn all on**, **Resume** and restoring a backup. Taking access away never asks. Restoring a backup that turns **Lock Tsuyu** off asks in any case.

After you confirm once in Tsuyu's own lists, further grants there do not ask again for 30 seconds, so you can allow several apps in a row. A request that an app raises always asks.

### Lock Tsuyu

With **Lock Tsuyu** on, Tsuyu asks for biometrics or the screen lock when you open it, and again after more than a minute in the background. So nobody who holds your unlocked phone sees which apps use Tsuyu, for example those in a private space, which Tsuyu also lists while that space is locked. The preview in the list of recent apps stays empty, too. On Android 11 and 12 that also blocks screenshots of Tsuyu.

Apps can still ask for access, and the tile, the shortcuts and the automation keep working. The lock is off by default and needs Android 11 or newer and a screen lock. It does not keep anyone from uninstalling Tsuyu or setting it up anew.

## Terminal apps

`rish` runs shell commands in a terminal app with the rights of Tsuyu. **Tools** in Tsuyu exports its two files and shows how to set it up. Afterwards:

- `rish` opens a shell.
- `rish -c 'ls /data/local/tmp'` runs a single command.

Jobs of cron and widgets start without some variables of Android that `rish` needs. It then takes them from a terminal session that is open. If there is none, it says so, and you can set `BOOTCLASSPATH` and `DEX2OATBOOTCLASSPATH` in your script. `env` in a terminal shows their values, which change with each system update.

The terminal app asks for access the first time, like any other app. What it left running in the background ends when it loses its access.

Keep both files in the private folder of the terminal app, and export them again after an update of Tsuyu.

## Updates

Tsuyu looks for a new version on its GitHub releases page when you open it, and in the background if you turn on **Search in the background** under **Settings**.

- Before an update you see what is new, and choose whether to install it.
- While Tsuyu runs, its own service installs the update. Android then neither asks for confirmation nor for the permission to install unknown apps. If your device does not let adb install apps, Android asks as usual.
- If an update fails while Tsuyu is not running, start Tsuyu and try again. Its service installs updates the way adb does. Android allows that even if it refuses apps of unregistered developers, or if **Advanced Protection** is on.
- **Install updates automatically** does the same without you, for updates found in the background.
- The service restarts with the new version afterwards. Turn off **Restart service after updates** to do that yourself.

A hidden version of Tsuyu signs its own updates. Before the first one it asks for the key file that was saved while hiding, keeps the key and deletes the file. If you clear the data of the hidden version, hide Tsuyu again.

## Backup and restore

Settings under **Backup** saves Tsuyu's settings and the permanent access of apps as a file:

- **Backup folder**: the folder for the files. Keep it private, it lists your trusted networks and the apps with access.
- **Back up now** saves a file at once. **Automatic backup** does it daily, weekly, monthly or at a custom interval. Paused apps are not in the file, so tap **Resume** before you make one.
- **Keep backups** sets how many files are kept (default 5). Older files of Tsuyu are deleted, except the one you restored last; other files in the folder are never touched.
- **Restore** lists the apps that get access and the protection settings that change before anything happens. The other settings are replaced. Access comes back only for apps that are installed and signed with the same certificate as before. Other apps are listed as skipped. Restoring does not take access away from apps that are not in the file.

Android's own backup, if you use it, also holds the settings of Tsuyu, its log with the names of apps and the names of trusted networks.

After a reinstall or on a new phone, Android's own backup brings back which folder Tsuyu used. Android does not keep the permission for the folder, so Tsuyu asks you once to open it again and then offers the restore. If you do not open it, **Automatic backup** is turned off.

Tool authors can read the file format in [docs/backup-format.md](docs/backup-format.md).

## Log

The **Log** tab lists what Tsuyu did. The icons mean:

- Check: a start or pairing that worked.
- Warning: something failed.
- Clock: a step on the way, such as waiting for Wi-Fi or a restart in progress.
- Open lock: access was given, or paused apps were resumed.
- Closed lock: access was taken away, blocked or paused.
- "i": other information, such as a stop or a device boot.

## Appearance

**Show app search** adds a search field above the app list. It is off by default.

## Developer API

App developers can find the API that Tsuyu offers in [docs/developer-api.md](docs/developer-api.md).

## Troubleshooting

**Settings > Diagnostics** checks what Tsuyu needs to start and keep running: Developer options, USB debugging, Wireless debugging, battery optimization, notifications, local network access, start on boot, Advanced Protection if it is on, and whether the service runs. Tap a failed check to open the matching system screen. Known issues of some manufacturers are shown there too. **Show report** puts the results together with the device, the versions, the main settings and the last entries of the log, to read, copy or send. It leaves out the names of apps and networks and all addresses.

Before reporting a bug:

1. Install the [latest version](https://github.com/HyperCriSiS/Tsuyu/releases/latest).
2. Check the **Log** tab. It lists starts, stops, crashes, boot attempts and access changes with their reasons.
3. Search the [existing issues](https://github.com/HyperCriSiS/Tsuyu/issues).

Whether the service starts again after a restart and survives the night on your device, the app [Tsuyu Check](https://github.com/HyperCriSiS/Tsuyu-Check) finds out. It puts the results into a report.

If none of this helps, open an issue with the report from **Settings > Diagnostics > Show report**.
