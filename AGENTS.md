# Agent notes

- Language for code, comments, UI texts, commits and docs: American English.
- The app is called Tsuyu. The package name `moe.shizuku.privileged.api` and the term "Shizuku" for the service stay, so client apps keep working.
- `api` is a submodule that points at HyperCriSiS/Shizuku-API.

## Upstream automation

| Upstream | Kind | Intake | Release |
|---|---|---|---|
| thedjchi/Shizuku (`master`) | Fork source | `.github/workflows/upstream-watch.yml`, Mondays 05:17 UTC, compares the head with `.github/upstream-reviewed` | Manual |
| RikkaApps/Shizuku (`master`) | Fork source | Same workflow and file | Manual |

- Protected features: starting over wireless debugging, TCP and root; start on boot; watchdog recovery; pairing. CI runs only a part of these (see Emulator tests), so every change that touches them is checked on an emulator or device before merging, and releases stay manual.
- Agent run: none. A red Upstream watch run means new upstream commits. Review them, adopt single commits by pull request (never merge or rebase upstream wholesale), then update the hash in `.github/upstream-reviewed`.
- Recovery: run Upstream watch by hand (`workflow_dispatch`) after updating `.github/upstream-reviewed`.
- Pause: repository variable `UPSTREAM_WATCH_PAUSED` set to `true`.
- Releases go through `.github/workflows/app.yml` and need confirmation.

## README style

- Centered icon on top, title, bold tagline, one badge row (at most six).
- Every `##` heading starts with an emoji. Fixed ones: ✨ Features,
  📦 Installation, 🚀 Usage, ⚙️ Configuration, 🖼️ Screenshots,
  🩺 Troubleshooting, 💬 Support, 🙏 Credits, 📄 License. Other sections get
  a fitting emoji of their own, never one twice per file.
- Install path first, features as bullets, configuration as a table, one
  screenshot when there is a UI, GitHub alerts for warnings.

## Verified for real

A change counts as checked only when:

1. `./gradlew :manager:testDebugUnitTest :server:testDebugUnitTest :starter:testDebugUnitTest :manager:assembleDebug` passes.
2. The debug APK was installed on an emulator or device and every touched
   screen or flow was exercised there.

## Emulator tests

`.github/workflows/emulator.yml` runs `.github/scripts/emulator_test.py` (its `GROUPS` name the steps).

- Pull requests: the quick run, about 10 minutes, on the image in `PULL_REQUEST_IMAGE`. Update from the last
  release, pairing, start without TCP mode, start on boot, API check, several starts at once, end of a user
  service, reboot, uninstall, reinstall. Next to it the group `old` on Android 10, which stands for all
  versions without wireless debugging.
- Every day: looks for a new final image and a new beta of Android and gives the default branch the full run on
  them, in four groups side by side, about half an hour. It stays red until they pass, and repeats each pass after about a week. The full run adds
  access control, templates, terminal, automation, settings, recovery of the server, failed starts, backup, root,
  work profile, an update that Tsuyu installs itself and more.
- `workflow_dispatch`: the full run on any image name from `sdkmanager --list`. Do this before a release.
- A bug that a user could hit gets a step of its own. `KNOWN_API_FAILURES` lists the API checks that may fail.
- Not covered: removing unused access (needs a clock that is a month ahead), TVs, how things look, real phones.

## Release check from scratch

Before every release, run these steps on an emulator, starting from nothing
set up. Tests and touched screens alone missed crashes on first use.

1. Uninstall Tsuyu and install the APK of the latest release.
2. Install the new release build over it as an update. Android must accept it
   (a lower version code is refused).
3. First start: pair, start, then turn on Start on boot. In the battery dialog
   tap Allow once and Deny once. Tsuyu must stay open, and Start on boot must
   follow the answer.
4. Make a backup, uninstall, install again, choose the backup folder and
   restore it.

## Branches and releases

- Default branch: `master`. Pull requests are squash merged.
- A change to the README alone is pushed straight to `master`, without a pull request.
- A release is cut by running `.github/workflows/app.yml` by hand. It tags the
  version, signs the APK with the repository secrets and creates a draft
  release. Releases need the owner's approval first.

## Checksums of the libraries

`gradle/verification-metadata.xml` holds a checksum for each library and plugin, and a build with an unknown one fails.
After an update of a dependency, add the new ones and look at the diff:

`./gradlew --write-verification-metadata sha256 :manager:assembleRelease :manager:assembleDebug :apicheck:assembleDebug :manager:testDebugUnitTest :server:testDebugUnitTest :starter:testDebugUnitTest :manager:lintDebug :server:lintDebug :starter:lintDebug :shell:lintDebug :common:lintDebug`

`aapt2` differs by system. For a new version add the checksum of the Linux file by hand, which the CI needs. Google
publishes it next to the file, with `.sha256` at the end.
