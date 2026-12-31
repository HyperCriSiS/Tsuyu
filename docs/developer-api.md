# Tsuyu developer API

Tsuyu runs the regular Shizuku server, so every app that uses the Shizuku API works unchanged. On top
of it, Tsuyu offers an optional extension: typed operations for common tasks, event streams and
information about how the server was started. This page explains how to use it.

The extension lives in the same API library as `Shizuku`:

- `rikka.shizuku.Tsuyu`: static helpers, the easiest way in.
- `rikka.shizuku.TsuyuConstants`: all keys, flags, scopes and result values.
- `moe.shizuku.server.ITsuyuService`: the raw binder interface, if you need it.

## Setup

The library is published on JitPack. Add the repository and use these artifacts instead of
`dev.rikka.shizuku`:

```groovy
// settings.gradle
dependencyResolutionManagement {
    repositories {
        maven { url "https://jitpack.io" }
    }
}
```

```groovy
// app/build.gradle
def tsuyu_api = "tsuyu-api-2.0"
implementation "com.github.HyperCriSiS.Shizuku-API:api:$tsuyu_api"
implementation "com.github.HyperCriSiS.Shizuku-API:provider:$tsuyu_api"
```

Use either these artifacts or `dev.rikka.shizuku`, never both: they contain the same classes. The
Shizuku API in them stays compatible, so the app keeps working with Shizuku and Sui. The newest
version is in the [tags](https://github.com/HyperCriSiS/Shizuku-API/tags).

## Requirements

- The Shizuku binder has been received and the user has granted your app the Shizuku permission, as
  for any other Shizuku call.
- Some calls also need a scope. The user can take single scopes from an app in Tsuyu. Every scope is
  left to an app unless the user takes it away.

| Call | Scope |
|---|---|
| `capabilities`, `startInfo` | none |
| `setAppEnabled`, `setPackagesSuspended`, `forceStop`, `setAppHidden`, `setComponentEnabled` | `SCOPE_PACKAGES` |
| `installPackage`, `uninstallPackage`, `installExistingPackage` | `SCOPE_INSTALL` (API 2) |
| `clearAppData`, `clearAppCache` | `SCOPE_APP_DATA` (API 2) |
| `setAppOpMode` | `SCOPE_APP_OPS` |
| `grantRuntimePermission`, `revokeRuntimePermission` | `SCOPE_PERMISSIONS` |
| `putSetting` | `SCOPE_SETTINGS` |
| `addEventListener(EVENT_PACKAGES, ...)` | `SCOPE_EVENT_PACKAGES` |
| `addEventListener(EVENT_APP_OPS, ...)` | `SCOPE_EVENT_APP_OPS` |

A call outside of the scopes left to your app throws a `SecurityException`. The scopes your app holds
are in the capabilities under `CAPABILITY_SCOPES`. An app the user limited before API 2 gets the scopes of
API 2 only once the user allows them. An app with too many calls running at the same time gets an
`IllegalStateException` ("Too many calls at the same time"). `SCOPE_PACKAGES` also covers `setAppHidden` and
`setComponentEnabled` since API 2.

## Detecting Tsuyu

```java
if (Tsuyu.isAvailable()) {
    Bundle caps = Tsuyu.capabilities();
    int apiVersion = caps.getInt(TsuyuConstants.CAPABILITY_API_VERSION);
    ArrayList<String> ops = caps.getStringArrayList(TsuyuConstants.CAPABILITY_OPS);
    int[] events = caps.getIntArray(TsuyuConstants.CAPABILITY_EVENTS);
    int scopes = caps.getInt(TsuyuConstants.CAPABILITY_SCOPES);
}
```

`isAvailable()`, `capabilities()` and `startInfo()` never throw. They return false or null when the
binder is missing, the permission is not granted or the server is plain Shizuku.

`CAPABILITY_OPS` lists the operations that work on this device by method name, for example
`"setAppOpMode"`. Check it before you show a feature to the user.

## Operations

Each operation returns a `RESULT_` value:

| Value | Meaning |
|---|---|
| `RESULT_OK` | Done. |
| `RESULT_UNSUPPORTED` | Not possible on this Android version, or the server has no Tsuyu extension. Nothing was changed. |
| `RESULT_INVALID` | An argument is not accepted, for example an unknown or protected package. Nothing was changed. |
| `RESULT_FAILED` | The system refused or failed. |
| `RESULT_PARTIAL` | The system did it for some of the packages only. |

Pass `FLAG_DRY_RUN` to check everything, including device support, without changing anything. A dry
run of `installPackage` does not look into the APK files. No operation works on Tsuyu itself. `userId`
is the Android user, `0` for the main user.

Which operations work depends on how Tsuyu was started. On Android 16 with adb, `setAppHidden`,
`setComponentEnabled` and `clearAppCache` are not allowed to the shell and answer `RESULT_UNSUPPORTED`;
with root all of them work. `CAPABILITY_OPS` lists what the running server
can do. A manufacturer may still refuse a call, which then answers `RESULT_FAILED`.

### Enable or disable an app

```java
int result = Tsuyu.setAppEnabled("com.example.app", false, 0, 0);
```

This works like `pm disable-user` and `pm enable`.

### Suspend apps

```java
int result = Tsuyu.setPackagesSuspended(new String[] {"com.example.app"}, true, 0, 0);
```

### Force stop an app

```java
int result = Tsuyu.forceStop("com.example.app", 0, 0);
```

### Hide an app

```java
int result = Tsuyu.setAppHidden("com.example.app", true, 0, 0);
```

This works like `pm hide` and `pm unhide`. A hidden app looks uninstalled but keeps its data.

### Switch a part of an app

```java
int result = Tsuyu.setComponentEnabled("com.example.app", "com.example.app.SyncService",
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0, 0);
```

The class can be an activity, service, receiver or provider of the app. `COMPONENT_ENABLED_STATE_DEFAULT`
gives the part back the state from the app's manifest.

### Clear data or cache

```java
int result = Tsuyu.clearAppData("com.example.app", 0, 0);
int cache = Tsuyu.clearAppCache("com.example.app", 0, 0);
```

`clearAppData` works like `pm clear` and also stops the app. Both wait until the system is done.

### Install, uninstall and bring back apps

```java
ParcelFileDescriptor[] apks = {
        ParcelFileDescriptor.open(baseApk, ParcelFileDescriptor.MODE_READ_ONLY),
        ParcelFileDescriptor.open(splitApk, ParcelFileDescriptor.MODE_READ_ONLY),
};
int result = Tsuyu.installPackage("com.example.app", apks, 0, 0);
```

- `installPackage` installs a new app or updates one: the base APK and its splits, at most 64 files.
  The system refuses files of another package than the one you name (`RESULT_INVALID`), and an update
  needs the same signature and no lower version. Your app becomes the installer of record.
- `uninstallPackage` removes the app for the user, as `pm uninstall --user` does. `FLAG_KEEP_DATA`
  keeps its data. An app that came with the device stays on it.
- `installExistingPackage` brings such an app back for the user, as `pm install-existing` does.

These calls wait until the system is done, up to five minutes, so do not make them on the main thread.
After five minutes they answer `RESULT_FAILED`, although the system may still finish later.

- Only regular files are accepted, together at most 8 GiB. A pipe or socket answers `RESULT_INVALID`.
- Tsuyu installs one app at a time. A second install while one runs answers `RESULT_FAILED`; try again
  later.
- A hidden app counts as not installed for `uninstallPackage`: show it again first.

### Set an app op

```java
int result = Tsuyu.setAppOpMode("android:camera", "com.example.app", 0,
        AppOpsManager.MODE_IGNORED, 0);
```

The op can be the public name (`"android:camera"`) or the name `appops` prints (`"CAMERA"`).

### Grant or revoke a runtime permission

```java
int result = Tsuyu.grantRuntimePermission("com.example.app",
        Manifest.permission.READ_CONTACTS, 0, 0);
```

### Change a setting

```java
int result = Tsuyu.putSetting(TsuyuConstants.SETTING_NAMESPACE_GLOBAL,
        "animator_duration_scale", "0.5", 0, 0);
```

Only the namespace `global` with the keys `window_animation_scale`, `transition_animation_scale` and
`animator_duration_scale` is accepted, each with a number from 0 to 10.

### In place of shell commands

A typed operation tells your app what happened and needs no command to be parsed. It also has a scope of its own,
so it works when the user does not let your app run shell commands.

| Command | Operation |
|---|---|
| `pm enable`, `pm disable-user` | `setAppEnabled` |
| `pm enable` and `pm disable` of a part, `pm default-state` | `setComponentEnabled` |
| `pm suspend`, `pm unsuspend` | `setPackagesSuspended` |
| `pm hide`, `pm unhide` | `setAppHidden` |
| `am force-stop` | `forceStop` |
| `pm clear` | `clearAppData`, or `clearAppCache` for the cache alone |
| `pm install`, `pm install-multiple` | `installPackage` |
| `pm uninstall --user` | `uninstallPackage` |
| `pm install-existing` | `installExistingPackage` |
| `appops set` | `setAppOpMode` |
| `pm grant`, `pm revoke` | `grantRuntimePermission`, `revokeRuntimePermission` |
| `settings put global` with an animation scale | `putSetting` |

Permissions that Android does not ask the user for, such as `WRITE_SECURE_SETTINGS`, are accepted only while your
app may also run shell commands. There is no operation for other commands, such as `dumpsys deviceidle whitelist`.
A user service can do those.

### Check first

```java
if (Tsuyu.forceStop("com.example.app", 0, TsuyuConstants.FLAG_DRY_RUN) == TsuyuConstants.RESULT_OK) {
    Tsuyu.forceStop("com.example.app", 0, 0);
}
```

## Events

```java
ITsuyuEventListener registration = Tsuyu.addEventListener(TsuyuConstants.EVENT_PACKAGES,
        (stream, event) -> {
            String action = event.getString(TsuyuConstants.EVENT_ACTION);
            String packageName = event.getString(TsuyuConstants.EVENT_PACKAGE);
        });

// Later:
if (registration != null) {
    Tsuyu.removeEventListener(TsuyuConstants.EVENT_PACKAGES, registration);
}
```

`addEventListener` returns null when the stream is not available on this device or server.

| Stream | What | Keys |
|---|---|---|
| `EVENT_PACKAGES` | Apps were added, removed, changed or suspended. Android 14 QPR2 and later. | `EVENT_ACTION`, `EVENT_PACKAGE` or `EVENT_PACKAGES_LIST`, `EVENT_UID`, `EVENT_REPLACING` |
| `EVENT_APP_OPS` | The mode of an app op changed. | `EVENT_OP`, `EVENT_PACKAGE`, `EVENT_UID` |

- From Android 15 on the system does not tell the service about installed and removed apps, however it was
  started. `addEventListener` succeeds there, but do not rely on `EVENT_PACKAGES`.
- Events arrive on a binder thread. Post to your main thread before you touch the UI.
- You get only the events for apps of the Android user your app runs in. An app in the main profile
  does not see changes in the work profile.
- A listener that does not take its events in time is dropped.
- Listeners end with your app's process and when the user takes the grant or the scope away. Register
  again after the binder was received anew.

## Start info

```java
Bundle info = Tsuyu.startInfo();
if (info != null) {
    boolean root = info.getInt(TsuyuConstants.START_MODE) == TsuyuConstants.START_MODE_ROOT;
    long uptimeMs = info.getLong(TsuyuConstants.START_UPTIME);
    long idleTimeoutMs = info.getLong(TsuyuConstants.START_IDLE_TIMEOUT);
}
```

The helpers marked API 2 answer `RESULT_UNSUPPORTED` on a Tsuyu server of API 1, so an app can call
them on any server.

A server started through adb (`START_MODE_ADB`) ends when the device restarts and can end when
debugging is turned off or adb restarts. With wireless debugging that also happens when the Wi-Fi
network changes. `START_IDLE_TIMEOUT` is 0 when the server does not stop itself when idle.

## On plain Shizuku

The extension is optional. On a server without it:

- `isAvailable()` returns false, `capabilities()` and `startInfo()` return null.
- Operations return `RESULT_UNSUPPORTED`.
- `addEventListener` returns null.

Nothing throws for a missing extension, so you can call the helpers on any server and fall back to
your own code, for example a user service or a binder call through `ShizukuBinderWrapper`.

## Compatibility

- The Shizuku API stays as it is. The extension only adds to it.
- The methods of `ITsuyuService` are frozen: a method never changes its id or its parameters. New
  methods get new ids.
- Values in `TsuyuConstants` never change their meaning. `API_VERSION` goes up whenever methods or
  values are added. Compare `CAPABILITY_API_VERSION` with the value you need before you use something
  newer.
