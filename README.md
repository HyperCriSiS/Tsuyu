<p align="center"><img src="docs/icon.svg" alt="Tsuyu icon" width="128"></p>

# Tsuyu

**A Shizuku build with fixes for Android 17 and start on boot, shared for anyone who needs them now.**

[![CI](https://github.com/HyperCriSiS/Tsuyu/actions/workflows/ci.yml/badge.svg)](https://github.com/HyperCriSiS/Tsuyu/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/HyperCriSiS/Tsuyu?label=Release)](https://github.com/HyperCriSiS/Tsuyu/releases/latest)
[![License](https://img.shields.io/github/license/HyperCriSiS/Tsuyu)](LICENSE)

Tsuyu is a build of [Shizuku](https://github.com/RikkaApps/Shizuku), based on the fork by [thedjchi](https://github.com/thedjchi/Shizuku). Shizuku lets other apps use system APIs with ADB or root privileges.

I ran into a few problems on my phone: Shizuku did not start on its own after a reboot, and Android 17 broke the start over wireless debugging. Maintenance of the fork is paused for now, so instead of waiting I fixed these issues in my own build. I share it here in case it helps someone else. The app itself is the work of the projects in the credits below. This repository only adds fixes on top.

> [!IMPORTANT]
> Tsuyu keeps the package name of Shizuku, so apps that support Shizuku work with it unchanged. It is signed with a different key, so uninstall Shizuku first. Pairing, settings and app permissions need to be set up again afterwards.

<p align="center">
  <img src="docs/screenshot-light.png" alt="Tsuyu home screen in light mode" width="280">
  <img src="docs/screenshot-dark.png" alt="Tsuyu home screen in dark mode" width="280">
</p>

## ✨ Features

Everything from thedjchi's fork, such as start on boot, TCP mode, the watchdog, start and stop intents, stealth mode and Android TV support. On top of that:

- Starts over wireless debugging on Android 17, including QPR3 and Samsung devices.
- Start on boot works on any Wi-Fi, including hotspots and networks without internet access.
- A TCP port that is gone after a reboot no longer blocks the start.
- Permissions you granted to apps survive a server restart.
- Option to keep wireless debugging on after Shizuku has started.
- More robust pairing and ADB connections.
- The automation sheet shows the receiver class for Tasker and MacroDroid.

## 📦 Installation

[<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22moe.shizuku.privileged.api%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FHyperCriSiS%2FTsuyu%22%2C%22author%22%3A%22HyperCriSiS%22%2C%22name%22%3A%22Tsuyu%22%7D)

Obtainium installs Tsuyu from the releases of this repository and keeps it up to date. To install by hand:

1. Download the APK from the [latest release](https://github.com/HyperCriSiS/Tsuyu/releases/latest).
2. Uninstall Shizuku if it is installed.
3. Install the APK and start it once over wireless debugging, root or a computer.

| Start mode | Requirement |
|---|---|
| Wireless debugging | Android 11 or later, and all Android TVs |
| Root | A rooted device |
| Computer | Any device with Android 7 or later |

## 🚀 Usage

Setup and troubleshooting work the same as in thedjchi's fork, so his [wiki](https://github.com/thedjchi/Shizuku/wiki) applies to Tsuyu as well.

## 🔒 Privacy

- No tracking, analytics or telemetry.
- No Google Play Services.
- Internet access is only used for wireless debugging and to check this repository's releases for updates.

## 🛠️ Development

Clone with `git clone --recurse-submodules`, then run `./gradlew :manager:assembleDebug`. The API and a demo project live in [Shizuku-API](https://github.com/thedjchi/Shizuku-API).

## 💬 Support

Report problems in the [issue tracker](https://github.com/HyperCriSiS/Tsuyu/issues). This is a side project, so fixes mostly follow the problems I run into myself.

## 🙏 Credits

All credit goes to the people who built this app:

- [RikkaApps](https://github.com/RikkaApps/Shizuku) for creating Shizuku and its API.
- [thedjchi](https://github.com/thedjchi/Shizuku) for the fork this build is based on, with start on boot, TCP mode, the watchdog, automation intents and much more.
- Everyone who translates Shizuku on [Crowdin](https://crowdin.com/project/shizuku).

<details>
<summary>Pull requests adopted from upstream</summary>

| Author | Pull request |
|---|---|
| [@wlisboy](https://github.com/wlisboy) | [Keep stored grants after a server restart](https://github.com/RikkaApps/Shizuku/pull/2797) (idea) |
| [@abysssnare](https://github.com/abysssnare) | [Keep a grant when the requesting process exits](https://github.com/RikkaApps/Shizuku/pull/2562) |
| [@taseen-t](https://github.com/taseen-t) | [Fix a crash when a client attaches twice](https://github.com/RikkaApps/Shizuku/pull/2537) |
| [@lingyicute](https://github.com/lingyicute) | [Save the launch mode only while the service runs](https://github.com/RikkaApps/Shizuku/pull/2758) |
| [@dhanimartyansyahdev](https://github.com/dhanimartyansyahdev) | [Fix pairing getting stuck](https://github.com/RikkaApps/Shizuku/pull/2570) |
| [@thedjchi](https://github.com/thedjchi) | [Crowdin translation updates](https://github.com/thedjchi/Shizuku/pull/229) |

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

If upstream picks up these fixes, please use the upstream releases.

## 📄 License

Apache 2.0, like upstream. See [LICENSE](LICENSE).
