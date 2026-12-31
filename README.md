<div align="center">

<img src="docs/icon.svg" alt="Tsuyu icon" width="128">

# Tsuyu

**Shizuku that starts by itself, keeps running and lets you decide what each app may do.**

[![CI](https://github.com/HyperCriSiS/Tsuyu/actions/workflows/ci.yml/badge.svg)](https://github.com/HyperCriSiS/Tsuyu/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/HyperCriSiS/Tsuyu?label=Release)](https://github.com/HyperCriSiS/Tsuyu/releases/latest)
[![Android](https://img.shields.io/badge/Android-7%20to%2018%20Beta%202-3DDC84?logo=android&logoColor=white)](https://github.com/HyperCriSiS/Tsuyu/actions/workflows/emulator.yml)
[![License](https://img.shields.io/github/license/HyperCriSiS/Tsuyu)](LICENSE)
[![Languages](https://img.shields.io/badge/Languages-56-blue)](manager/src/main/res)

</div>

Tsuyu lets other apps use system functions with ADB or root privileges, without a computer at hand. It continues [Shizuku](https://github.com/RikkaApps/Shizuku), based on the fork by [thedjchi](https://github.com/thedjchi/Shizuku), and works with every app that supports Shizuku.

> [!IMPORTANT]
> Tsuyu keeps the package name of Shizuku, so apps that support Shizuku work with it unchanged. It is signed with a different key, so uninstall Shizuku first. Pairing, settings and app permissions need to be set up again afterwards.

<p align="center">
  <img src="docs/screenshot-dark.png" alt="Tsuyu home screen in dark mode" width="280">
  <img src="docs/screenshot-light.png" alt="Tsuyu home screen in light mode" width="280">
</p>

<details>
<summary>More screenshots</summary>

<p align="center">
  <img src="docs/screens/permission-dialog.png" alt="Permission dialog" width="240">
  <img src="docs/screens/templates.png" alt="Templates" width="240">
  <img src="docs/screens/limits.png" alt="What one app may do" width="240">
</p>
<p align="center">
  <img src="docs/screens/log.png" alt="Log" width="240">
  <img src="docs/screens/tools.png" alt="Tools" width="240">
  <img src="docs/screens/settings.png" alt="Settings" width="240">
</p>

With the colors of the system:

<p align="center">
  <img src="docs/screens/system-blue.png" alt="Home screen in dark mode with blue system colors" width="240">
  <img src="docs/screens/system-green.png" alt="Home screen in light mode with green system colors" width="240">
  <img src="docs/screens/system-purple.png" alt="Home screen in dark mode with purple system colors" width="240">
</p>

</details>

## ✨ Features

Everything from thedjchi's fork, such as start on boot, TCP mode, the watchdog, start and stop intents, stealth mode and Android TV support. On top of that:

**Access control**
- Templates set what an app may do. Three are built in, you can make your own, and one can apply to every new app.
- Limits per app: system services (all or a chosen list, explained in plain words), shell commands, freezing and stopping apps, app ops, permissions, settings and change events.
- Permission dialog with "Allow all the time", "Allow for 1 hour", "Only this time", "Deny" and "Deny and don't ask again", plus 5 minutes and a custom duration. It shows where the app came from and its signing certificate.
- Turn several apps on or off at once, or pause and resume all of them.
- Optional lock: Tsuyu opens only with biometrics or the screen lock (Android 11 or later).
- Apps in a work profile, a clone or a private space get their own access, apart from the app in the main profile. What an app with access can reach is the whole device.
- When access ends, everything the app left running ends too.
- Optional: revoke access of apps that did not use Tsuyu for 30 or 90 days, a log of what apps do and a notification while an app uses Tsuyu.

**Starting and running**
- Starts over wireless debugging on Android 17, including QPR3 and Samsung devices, and is tested on Android 18 Beta 2.
- Start on boot works on any Wi-Fi, including hotspots and networks without internet access.
- Automatic starts also work on OnePlus, OPPO and realme devices that refuse a needed permission, as long as wireless debugging is on.
- Finds the USB setting that stops the service when the screen locks, and can change it.
- Replaces a service that hangs, and says in plain words why a start failed.
- Quick Settings tile, launcher shortcuts, and intents for Tasker, MacroDroid and other automation apps.
- Optional: wireless debugging stays on only on trusted Wi-Fi, stop when no app uses Tsuyu, start when a chosen app opens.

**Everyday use**
- Installs its own updates without a question while it runs, and shows what is new.
- Diagnostics that check the setup step by step, with a report for bug reports that leaves out the names of apps and networks.
- Backup and restore of settings and access.
- Golden Times design in dark and light with three gold styles.
- Remote and keyboard navigation for Android TV.
- 56 languages.

**For app developers**
- An optional Tsuyu API on top of the Shizuku API: ask what Tsuyu supports, use stable operations such as enabling, suspending or force-stopping apps and setting app ops and permissions, and get events for package and app op changes. Apps keep working on plain Shizuku. See the [developer docs](docs/developer-api.md).

## 📦 Installation

[<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22moe.shizuku.privileged.api%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FHyperCriSiS%2FTsuyu%22%2C%22author%22%3A%22HyperCriSiS%22%2C%22name%22%3A%22Tsuyu%22%7D)

Obtainium installs Tsuyu from the releases of this repository and keeps it up to date. To install by hand:

1. Download the APK from the [latest release](https://github.com/HyperCriSiS/Tsuyu/releases/latest).
2. Uninstall Shizuku if it is installed.
3. Install the APK and start it once over wireless debugging, root or a computer.

> [!NOTE]
> Google plans to let Android install only apps of registered developers from 2027 on. Tsuyu is not registered. If your device refuses it, see [If Android refuses the installation](HELP.md#if-android-refuses-the-installation), best before you uninstall Shizuku.

| Start mode | Requirement |
|---|---|
| Wireless debugging | Android 11 or later, and all Android TVs |
| Root | A rooted device |
| Computer | Any device with Android 7 or later |

## 🚀 Usage

The app guides you through setup. For start on boot, crashes, automation and troubleshooting, see the [help page](HELP.md).

## 🔒 Privacy

- No tracking, analytics or telemetry.
- No Google Play Services.
- Internet access is only used for wireless debugging and to check this repository's releases for updates and load them.
- The report of the diagnostics is sent only by you, after you have read it.

## 🛠️ Development

Clone with `git clone --recurse-submodules`, then run `./gradlew :manager:assembleDebug`. The API, with the Tsuyu extension, lives in the [Shizuku-API fork](https://github.com/HyperCriSiS/Shizuku-API). How apps use the extension is described in the [developer docs](docs/developer-api.md).

## 💬 Support

Report problems in the [issue tracker](https://github.com/HyperCriSiS/Tsuyu/issues). The report from the diagnostics in the app helps to find the cause.

Does the service not start or not survive the night on your device? [Tsuyu Check](https://github.com/HyperCriSiS/Tsuyu-Check) tests that on the device itself, with a restart and a night test, and puts the results into a report.

## 🙏 Credits

Tsuyu builds on the work of others:

- [RikkaApps](https://github.com/RikkaApps/Shizuku) created Shizuku and its API, the foundation of it all.
- [thedjchi](https://github.com/thedjchi/Shizuku) made the fork that Tsuyu started from, with start on boot, TCP mode, the watchdog, automation intents and much more.

Everything since then is developed in this repository, with the adopted changes and reports below.

<details>
<summary>Changes adopted from others</summary>

| Author | Change |
|---|---|
| [@wlisboy](https://github.com/wlisboy) | [Keep stored grants after a server restart](https://github.com/RikkaApps/Shizuku/pull/2797) (idea) |
| [@abysssnare](https://github.com/abysssnare) | [Keep a grant when the requesting process exits](https://github.com/RikkaApps/Shizuku/pull/2562) |
| [@taseen-t](https://github.com/taseen-t) | [Fix a crash when a client attaches twice](https://github.com/RikkaApps/Shizuku/pull/2537) |
| [@lingyicute](https://github.com/lingyicute) | [Save the launch mode only while the service runs](https://github.com/RikkaApps/Shizuku/pull/2758) |
| [@dhanimartyansyahdev](https://github.com/dhanimartyansyahdev) | [Fix pairing getting stuck](https://github.com/RikkaApps/Shizuku/pull/2570) |
| [@thedjchi](https://github.com/thedjchi) | [Crowdin translation updates](https://github.com/thedjchi/Shizuku/pull/229) |
| [@way-lo](https://github.com/way-lo) | [Toggle wireless debugging when it is not found](https://github.com/way-lo/Shizuku) (from the fork) |
| [@vslvrsh](https://github.com/vslvrsh) | [More robust pairing and adb connections](https://github.com/vslvrsh/Shizuku) (from the fork) |

</details>

<details>
<summary>Issue reports that led to fixes</summary>

| Reporter | Issue |
|---|---|
| [@TiVa85](https://github.com/TiVa85) | [USB debugging reported as off on Android 17](https://github.com/thedjchi/Shizuku/issues/301) |
| [@phahmd03-cell](https://github.com/phahmd03-cell) | [USB debugging requested in wireless mode](https://github.com/thedjchi/Shizuku/issues/310) |
| [@storm119](https://github.com/storm119) | [Crash on Android 17 QPR3](https://github.com/thedjchi/Shizuku/issues/320) |
| [@Vyvrnc](https://github.com/Vyvrnc) | [ADB restarts on Samsung and the connection times out](https://github.com/thedjchi/Shizuku/issues/324) |
| [@MHutatah](https://github.com/MHutatah) | [Start on boot never runs on a hotspot](https://github.com/thedjchi/Shizuku/issues/330) |
| [@DacalDacal](https://github.com/DacalDacal) | [No start on Wi-Fi without internet](https://github.com/thedjchi/Shizuku/issues/242), [start and stop intents](https://github.com/thedjchi/Shizuku/issues/250) |
| [@Tech-Tac](https://github.com/Tech-Tac) | [Stale TCP port blocks the start on boot](https://github.com/thedjchi/Shizuku/issues/188) |
| [@lisonge](https://github.com/lisonge) | [TCP port closed although TCP mode is off](https://github.com/thedjchi/Shizuku/issues/237) |
| [@jpgjm](https://github.com/jpgjm) | [Keep debugging on after start](https://github.com/thedjchi/Shizuku/issues/177), [device info opened instead of developer options](https://github.com/thedjchi/Shizuku/issues/200) |
| [@ru-aish](https://github.com/ru-aish) | [Watchdog does not recover the server](https://github.com/thedjchi/Shizuku/issues/312) |
| [@thekrdev](https://github.com/thekrdev) | [Watchdog restarts after a deliberate stop](https://github.com/thedjchi/Shizuku/issues/238) |
| [@gamer765](https://github.com/gamer765) | [Device picker on every start on Android 17](https://github.com/thedjchi/Shizuku/issues/302) |
| [@ChaliceChore](https://github.com/ChaliceChore) | [Pairing code with whitespace fails](https://github.com/thedjchi/Shizuku/issues/197) |
| [@Willie169](https://github.com/Willie169) | [Absolute getprop path in rish](https://github.com/thedjchi/Shizuku/issues/274) |
| [@SUZQC](https://github.com/SUZQC) | [App grants lost after a server restart](https://github.com/RikkaApps/Shizuku/issues/2753) |

</details>

## 📄 License

Apache 2.0, like upstream. See [LICENSE](LICENSE).
