# Tsuyu help

The app explains setup and starting on its own screens. This page covers the cases the app links to when something goes wrong.

## Start on boot

Tsuyu can start itself after a reboot. With root, turning on **Start on boot** is enough. Without root, this needs:

- Android 11 or newer. On Android TV, Android 13 or newer.
- A Wi-Fi connection. Without Wi-Fi, Tsuyu waits and starts once a network is connected.
- Pairing with Wireless debugging, done once in the app.
- Battery optimization turned off for Tsuyu. The app asks for this when you turn on **Start on boot**.
- The permission `WRITE_SECURE_SETTINGS`, so Tsuyu can turn on Wireless debugging by itself.

Tsuyu receives `WRITE_SECURE_SETTINGS` automatically the first time you start it by hand. On some devices, installing or updating Tsuyu with the system package installer removes the permission again. Start Tsuyu once by hand, or grant it from a computer:

```
adb shell pm grant moe.shizuku.privileged.api android.permission.WRITE_SECURE_SETTINGS
```

On Android 11 and 12, Wireless debugging forgets which networks you allowed. After each reboot, tap **Allow** when Android asks whether to allow debugging on this network.

The **Log** tab, filtered by **Boot**, shows every step of the last start on boot and why it failed.

## Tsuyu keeps stopping

Tsuyu stops when the system ends its service. Common causes:

- **Developer options or USB debugging turned off.** Both must stay on while Tsuyu runs.
- **Battery optimization.** Set the battery usage of Tsuyu to *Unrestricted*.
- **Restricted adb permissions.** Some manufacturers limit what adb may do. The app shows a hint when it detects this. Usually an option in Developer options lifts the limit; its name differs between manufacturers.

Turn on **Watchdog** in Settings so Tsuyu restarts itself after a crash. Each crash and restart is listed in the **Log** tab.

## Automation

Apps like Tasker and MacroDroid can start and stop Tsuyu with a broadcast intent. Open **Tools > Control Tsuyu with automation apps > View intents** for the exact action, package, class and the `auth` token. The token keeps other apps from starting or stopping Tsuyu. If you regenerate it, update your automations.

On Android 10 and older without root, the start intent works only after ADB over TCP is enabled from a computer:

```
adb tcpip 5555
```

## Troubleshooting

Before reporting a bug:

1. Install the [latest version](https://github.com/HyperCriSiS/Tsuyu/releases/latest).
2. Check the **Log** tab. It lists starts, stops, crashes, boot attempts and access changes with their reasons.
3. Search the [existing issues](https://github.com/HyperCriSiS/Tsuyu/issues).

If none of this helps, open an issue with your device, Android version, Tsuyu version and the relevant entries from the **Log** tab.
