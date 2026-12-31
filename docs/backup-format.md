# Backup format

Tsuyu writes its backups as JSON files into a folder the user chooses in Settings, under Backup. The
format is meant to be read and written by other backup tools as well.

## File

- Name: `Tsuyu-Backup-YYYY.MM.DD-HH.MM.SS.json`, local time of the device. The name is the same for a
  hidden copy of the app. Older versions wrote `moe.shizuku.privileged.api.backup-YYYYMMDD-HHMMSS.json`.
- Encoding: UTF-8, at most 4 MiB.
- Tsuyu only lists, restores and deletes files with exactly these two name patterns. With "Keep backups"
  set to N it deletes its own oldest files beyond the newest N and never touches other files. The file of
  the last restore stays.

## Content

```json
{
  "format": 1,
  "app_version": "13.6.0",
  "created": 1767225600000,
  "settings": {
    "watchdog": true,
    "idle_stop": 30,
    "tcp_port": "5555",
    "trusted_networks": ["Example network"]
  },
  "grants": [
    {
      "package": "com.example.app",
      "user": 0,
      "scopes": 511,
      "services": ["android.content.pm.IPackageManager"],
      "signers": ["0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"]
    }
  ]
}
```

| Key | Type | Meaning |
|---|---|---|
| `format` | integer | Format version, `1`. A file with another value is not restored. |
| `app_version` | string | Version name of the app that wrote the file. Informational. |
| `created` | integer | Creation time in milliseconds since the Unix epoch. Informational. |
| `settings` | object | The settings of the settings screen by their preference key. Values are booleans, integers, strings or arrays of strings. |
| `grants` | array | The apps that are allowed all the time. Grants for a limited time are not backed up. |
| `templates` | array | Optional. The templates the user saved in the "Allowed access" dialog, each with `name` (string, at most 50 characters), `scopes` and `services` as in a grant. Restoring replaces the saved templates. A file without the key leaves them alone. |

A grant:

| Key | Type | Meaning |
|---|---|---|
| `package` | string | Package name of the app. |
| `user` | integer | Android user the app is installed for, `0` for the owner. |
| `scopes` | integer | Bit set of the `SCOPE_` values of `TsuyuConstants`. All known bits set, `2047`, means the app is not limited. In a file without `templates`, `511` means that too: these were all bits before the last two were added. |
| `services` | array of strings | Interface names of the system services the app may call, at most 512 (32 before Tsuyu 14.4). Empty means all. |
| `signers` | array of strings | SHA-256 digests of the certificates the app was signed with, 64 lowercase hex digits each. |

## What is left out

- The automation token and everything else that is secret or belongs to one device (logs, caches,
  state of the running service).
- Settings that Android keeps itself, such as the battery optimization exemption or the adb
  authorization timeout.
- Apps that are paused, because they have no access meanwhile. "Resume" before the backup brings them in.

The file holds the names of the trusted Wi-Fi networks and of the apps with access, so keep the
folder private.

## Restore

A file is treated as untrusted input:

- Unknown keys are ignored. A setting with an unknown key, or with a value of the wrong type or out of range, such as
  a TCP port above 65535, is skipped. So is one that the device has no switch for, such as `app_lock` before Android 11.
  Other numbers are taken as they are and limited where they are used.
- The template for new apps counts only if it is there after the restore. Else the one of the device
  stays, if it is still there, or new apps get everything, which the user is told before confirming.
- A grant is dropped if a value is missing or out of range: more than 512 services, scope bits that
  are not known, a digest that is not 64 lowercase hex digits. Tsuyu reads at most 1000 grants and 32 signers
  per grant, and texts up to 200 characters. Of two grants for the same app and user the first counts.
- A grant is restored only if the package is installed for that user and every certificate it is
  signed with now is listed in `signers`. Everything else is shown as skipped.
- Nothing is granted before the user has confirmed the list of apps and their access. With "Confirm
  access with screen lock" switched on, the screen lock is asked for as well.
- Restoring adds and updates grants. It does not revoke the access of apps that are not in the file.

## Finding the folder again

The app stores the URI of the folder and the name of the last backup in the shared preferences file
`backup_pointer.xml` (keys `folder` and `last_file`) in device-protected storage. This file is part
of Android's own backup and device transfer. After a reinstall or on a new device the app still knows
the folder, but Android has dropped the permission for it, so the app asks once to open the folder
again and then offers the restore.
