"""Runs Tsuyu through its life on an emulator: update, pairing, start, API, reboot, uninstall, reinstall.

Usage: emulator_test.py OLD_APK NEW_APK CHECKER_APK TARGET_APK OUTPUT_DIR [GROUP | STEP...]
The groups are at the end of this file: "quick", the default, is for pull requests. The others together are the full
run, each on an emulator of its own so that they can run side by side. Single steps are for working on the test:
they need the state that the steps before them leave. Both Tsuyu APKs have to carry the same signature. adb has to see exactly one device, in English.
"""
import contextlib
import hashlib
import html
import http.server
import json
import re
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from pathlib import Path

TSUYU = "moe.shizuku.privileged.api"
CHECKER = "moe.shizuku.apicheck"
# Where the server stores the access of the apps.
CONFIG = "/data/user_de/0/com.android.shell/shizuku.json"
# Checks of the API that fail although Tsuyu works as far as it can. Remove a line once it passes.
KNOWN_API_FAILURES = {
    # Android does not tell the server about removed packages.
    "event for the removal",
}
OPERATIONS = {"setAppEnabled", "setPackagesSuspended", "forceStop", "setAppHidden", "setComponentEnabled", "installPackage", "uninstallPackage",
              "installExistingPackage", "clearAppData", "clearAppCache", "setAppOpMode", "grantRuntimePermission", "revokeRuntimePermission", "putSetting"}
# The only ones an ADB start does not offer. Another one is missing if Android changed what it calls.
UNSUPPORTED_WITHOUT_ROOT = {"setAppHidden", "clearAppCache", "setComponentEnabled"}


class Failed(Exception):
    pass


def adb(*args, timeout=60, check=False):
    try:
        done = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        if check:
            raise Failed(f"adb {' '.join(args)} took longer than {timeout} s")
        return ""
    out = (done.stdout + done.stderr).decode("utf-8", "replace").replace("\r", "")
    if check and done.returncode:
        raise Failed(f"adb {' '.join(args)}: {out.strip()}")
    return out


def shell(command, **kwargs):
    return adb("shell", command, **kwargs)


def wait(what, condition, timeout=60, interval=1.0):
    deadline = time.monotonic() + timeout
    while True:
        result = condition()
        if result:
            return result
        if time.monotonic() > deadline:
            raise Failed(f"{what}: not within {timeout} s")
        time.sleep(interval)


# Screen

whats_new_shown = False


def nodes():
    """Everything on the screen with a text: (text, x, y, checked). Two things may cover any screen, so they are
    closed wherever they turn up: the release notes that Tsuyu shows after an update, which load in the background,
    and the message that System UI does not respond, which a busy emulator brings after a boot."""
    global whats_new_shown
    found = dump()
    for title, button in ("What's new in", "close"), ("System UI isn", "wait"):
        if any(node[0].startswith(title) for node in found):
            # The notes before an update have no such button, and stay.
            close = next((node for node in found if node[0].lower() == button), None)
            if close:
                whats_new_shown |= button == "close"
                shell(f"input tap {close[1]} {close[2]}")
                time.sleep(1.5)
            found = dump()
    return found


def dump():
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
    found = []
    for node in re.findall(r"<node [^>]*>", shell("cat /sdcard/ui.xml")):
        def get(key):
            match = re.search(rf' {key}="([^"]*)"', node)
            return html.unescape(match[1]) if match else ""
        left, top, right, bottom = map(int, re.findall(r"\d+", get("bounds")))
        # The cards call themselves checkable too, but are no switches.
        switch = get("checkable") == "true" and "CardView" not in get("class")
        found.append((get("text") or get("content-desc"), (left + right) // 2, (top + bottom) // 2,
                      get("checked") == "true" if switch else None))
    return found


def find(*texts):
    return next((node for text in texts for node in nodes() if node[0].lower() == text.lower()), None)


def tap(*texts, timeout=30):
    node = wait(f"'{' / '.join(texts)}' on the screen", lambda: find(*texts), timeout)
    shell(f"input tap {node[1]} {node[2]}")
    time.sleep(1.5)
    return node[0]


def tap_if_there(*texts):
    node = find(*texts)
    if node:
        shell(f"input tap {node[1]} {node[2]}")
        time.sleep(1.5)
    return node


def scroll_to(text):
    """Scrolls down to a text and returns it, with everything else on the screen."""
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    for _ in range(15):
        on_screen = nodes()
        node = next((node for node in on_screen if node[0] == text), None)
        # Not under the bar at the bottom, and high enough for the switch of its row.
        if node and height * 0.1 < node[2] < height * 0.85:
            return node, on_screen
        shell(f"input swipe {width // 2} {height * 3 // 4} {width // 2} {height * 3 // 10} 500")
        time.sleep(1)
    raise Failed(f"'{text}' not found by scrolling")


def tap_row(text):
    node, _ = scroll_to(text)
    shell(f"input tap {node[1]} {node[2]}")
    time.sleep(1.5)


def switch_near(text):
    """State of the first switch at the height of a row or below its title."""
    title, on_screen = scroll_to(text)
    switches = [node for node in on_screen if node[3] is not None and node[2] >= title[2] - 80]
    if not switches:
        raise Failed(f"no switch next to '{text}'")
    return min(switches, key=lambda node: node[2])


# Tsuyu

def server():
    """The process ID, or nothing. Fails if adb does not answer: that says nothing about the server."""
    for _ in range(5):
        out = shell("pidof shizuku_server; echo asked", timeout=20).strip()
        if re.fullmatch(r"[\d\s]*asked", out):
            return out[:-len("asked")].strip()
        time.sleep(3)
    raise Failed(f"adb: {out or 'no answer'}")


def wait_server(what, timeout=150):
    """A start that needs a second attempt takes a minute and a half."""
    return wait(what, server, timeout, 2)


def open_tsuyu():
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; cmd statusbar collapse")
    # As its icon does: Android tells a start without them apart, and then opens a second screen.
    shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {TSUYU}/moe.shizuku.manager.MainActivity")


def open_tab(tab, content):
    """Opens a tab and waits for a text on it. A tap right after the start of the app may get lost."""
    open_tsuyu()
    wait(f"'{content}' on the tab {tab}", lambda: find(content) or (tap_if_there(tab), None)[1])


def open_settings():
    shell(f"am force-stop {TSUYU}")
    open_tab("Settings", "Start on boot")


def set_switch(title, on):
    """Turns a switch of the shown settings on or off and waits until it says so."""
    switch = switch_near(title)
    if switch[3] == on:
        return
    shell(f"input tap {switch[1]} {switch[2]}")
    time.sleep(1)
    wait(f"'{title}' turned {'on' if on else 'off'}", lambda: switch_near(title)[3] == on, 20)


def start_is_over():
    """Waits for the end of a start in the background: Android repeats one that the next step cuts off, even after a reboot.
    Android does not tell the worker of a job, but it is the only one as long as no search for updates and no backup is planned."""
    wait("end of the start", lambda: not shell(f"dumpsys jobscheduler | grep 'JOB .*{TSUYU}/'").strip(), 60, 2)


def new_server(old, what, timeout=90):
    return wait(what, lambda: server() not in ("", old), timeout, 2)


def booted():
    adb("wait-for-device", timeout=300, check=True)
    wait("boot", lambda: shell("getprop sys.boot_completed", timeout=10).strip() == "1", 300, 3)
    # Apps without direct boot support cannot start before this.
    wait("unlock", lambda: "RUNNING_UNLOCKED" in shell("am get-started-user-state 0", timeout=10), 120, 2)
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")


# Steps

def prepare():
    booted()
    shell("settings put global development_settings_enabled 1; svc power stayon true")
    # Google apps that update themselves meanwhile are no concern of this test.
    shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
    wait("Wi-Fi", lambda: "AndroidWifi" in shell("cmd wifi status; dumpsys wifi | grep mWifiInfo"), 60, 2)
    shell("logcat -G 16M; logcat -c")
    # Only there when the test is repeated on the same emulator.
    adb("uninstall", TSUYU)
    adb("uninstall", CHECKER)
    shell("kill -9 $(pidof shizuku_server)")
    return " ".join(shell(f"getprop ro.build.{key}").strip() for key in
                    ("version.release_or_codename", "version.sdk_full", "id"))


def update():
    adb("install", OLD, timeout=180, check=True)
    old = version()
    open_tsuyu()
    wait("first screen of the old version", lambda: find("Pair", "Settings"))
    adb("install", "-r", NEW, timeout=180, check=True)
    time.sleep(3)  # Android 10 stops the app once more shortly after the update.
    open_tsuyu()
    wait("first screen of the new version", lambda: find("Pair", "Settings"))
    # Not a failure when they stay away: GitHub may refuse the runner, and an unreleased version has none.
    try:
        wait("release notes", lambda: nodes() and whats_new_shown, 8)
    except Failed:
        pass
    return f"{old} to {version()}, release notes {'shown' if whats_new_shown else 'not shown'}"


def version():
    found = re.search(r"versionName=(\S+)", shell(f"dumpsys package {TSUYU}"))
    return found and found[1]


def open_wireless_debugging():
    shell("am force-stop com.android.settings; am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
    time.sleep(2)
    tap_row("Wireless debugging")


def pairing_code():
    """Opens the window of Android that shows a pairing code, from the settings of Wireless debugging, and returns the code."""
    wait("settings of Wireless debugging", lambda: find("Use wireless debugging"))
    if not switch_near("Use wireless debugging")[3]:
        tap("Use wireless debugging")

    def turned_on():
        if find("Pair device with pairing code"):
            return True
        if not tap_if_there("OK"):
            tap_if_there("Always allow on this network", "Remember choice for this network")
            tap_if_there("Allow")
        return False

    wait("Wireless debugging turned on", turned_on)
    tap("Pair device with pairing code")
    return wait("pairing code", lambda: next((n[0] for n in nodes() if re.fullmatch(r"\d{6}", n[0])), None))


def pair(last_release=False):
    shell(f"pm grant {TSUYU} android.permission.POST_NOTIFICATIONS")
    open_tab("Status", "Pair")
    tap("Pair")

    def says(title):
        return title in shell("dumpsys notification --noredact | grep -F android.title=")

    # Android 17 and newer ask for the local network first, which may take a while to show.
    wait("search for the pairing code", lambda: says("Searching for pairing service") or tap_if_there("Allow") and False)

    open_wireless_debugging()
    # A window that is closed again takes its code along. The last release goes on asking for it.
    if not last_release:
        pairing_code()
        wait("question for the code", lambda: says("Pairing service found"))
        shell("input keyevent KEYCODE_BACK")
        wait("search after the window was closed", lambda: says("Searching for pairing service") and not says("Pairing service found"), 20)
    # "Pairing unsuccessful"
    tap_if_there("OK")
    code = pairing_code()
    wait("question for the next code", lambda: says("Pairing service found"))
    shell("cmd statusbar expand-notifications")

    def reply():
        on_screen = nodes()
        if any(node[0] == "Enter pairing code" for node in on_screen):
            return True
        # Another notification on top leaves this one collapsed.
        title = next((node for node in on_screen if node[0] == "Pairing service found"), None)
        arrow = title and next((node for node in on_screen if node[0] == "Expand" and abs(node[2] - title[2]) < 60), None)
        if arrow:
            shell(f"input tap {arrow[1]} {arrow[2]}")
        return False

    wait("field for the pairing code", reply)
    tap("Enter pairing code")
    # A busy emulator loses digits while the keyboard comes up.
    shell(f"sleep 2; input text {code}; sleep 1; input keyevent KEYCODE_ENTER")
    wait("notification of the pairing", lambda: says("Pairing successful"))
    shell("cmd statusbar collapse; input keyevent KEYCODE_HOME")


def tls_only():
    """The emulator keeps port 5555 open for adb. Without TCP mode Tsuyu has to connect as on a phone."""
    open_settings()
    if switch_near("TCP mode")[3]:
        tap("TCP mode")
        tap_if_there("OK")
    if switch_near("TCP mode")[3]:
        raise Failed("TCP mode is still on")


def start():
    open_tab("Status", "Tsuyu is not running")
    tap("Start")
    wait_server("server after a tap on Start")
    wait("'running' on the home screen", lambda: find("Tsuyu is running"), 30)


def logged(event):
    """How often an event is in the log of Tsuyu, which has more of them than fit on the screen."""
    return html.unescape(shell(f"su 0 cat /data/user_de/0/{TSUYU}/shared_prefs/settings.xml")).count(f"\t{event}\t")


def keeps_wireless():
    """Android 18 lets only the server turn wireless debugging on. For a start on boot it then stays on for good."""
    return 'name="keep_wireless_debugging" value="true"' in shell(f"su 0 cat /data/user_de/0/{TSUYU}/shared_prefs/settings.xml")


def says_started_on_boot():
    return any(node[0].startswith("Started on boot") for node in nodes())


def start_on_boot():
    # Also after the very first start, whose server only then gives Tsuyu the permission for it.
    if not keeps_wireless():
        wait("wireless debugging off again after the start", lambda: shell("settings get global adb_wifi_enabled").strip() == "0", 40, 2)
    # Only a notification tells that a start on boot failed, so Tsuyu has to ask for that permission.
    shell(f"pm revoke {TSUYU} android.permission.POST_NOTIFICATIONS")

    def notifications(state):
        return f"POST_NOTIFICATIONS: granted={state}" in shell(f"dumpsys package {TSUYU}")

    asks = notifications("false")
    open_settings()

    def turned_on():
        # The question about notifications may come late, and covers the switch then.
        if asks:
            tap_if_there("Allow")
        if switch_near("Start on boot")[3]:
            return True
        tap("Start on boot")
        # The exemption from battery optimization is offered for 6 seconds, then the system asks.
        if tap_if_there("Fix"):
            tap("Allow")
        if asks:
            tap_if_there("Allow")
        # From Android 18 on this comes with a warning: Wireless debugging has to stay on.
        if tap_if_there("OK"):
            tap_row("Keep wireless debugging on")
            tap("Always")
            open_settings()
        return False

    wait("Start on boot turned on", turned_on, 90)
    if asks:
        wait("notifications allowed", lambda: notifications("true") or (tap_if_there("Allow"), False)[1], 20)
    # From Android 15 on, an app hears of a boot again when it is opened after a force stop.
    boots = logged("DEVICE_BOOT")
    shell(f"for i in 1 2 3 4 5 6 7 8 9 10; do am force-stop {TSUYU}; am start -W -n {TSUYU}/moe.shizuku.manager.MainActivity; sleep 1.5; done",
          timeout=120, check=True)
    if logged("DEVICE_BOOT") != boots:
        raise Failed("opening after a force stop counts as a boot")


def refused_exemption():
    """Without the exemption from battery optimization start on boot stays off, and Tsuyu stays open."""
    open_settings()
    if switch_near("Start on boot")[3]:
        tap("Start on boot")
    shell(f"cmd deviceidle whitelist -{TSUYU}")
    open_settings()
    tap("Start on boot")
    tap("Fix")
    tap("Deny")
    time.sleep(3)
    if switch_near("Start on boot")[3]:
        raise Failed("start on boot is on although its condition was refused")
    start_on_boot()
    # Taken away later, there is a hint on the home screen, also after a question that Tsuyu asks on opening.
    permission = f"{TSUYU} android.permission.POST_NOTIFICATIONS"
    shell(f"cmd deviceidle whitelist -{TSUYU}; pm revoke {permission}; pm clear-permission-flags {permission} user-set user-fixed; "
          f"am force-stop {TSUYU}")
    open_tsuyu()
    # A tap while the question still moves gets lost.
    time.sleep(3)
    tap("Allow")
    wait("hint about battery optimization after the question",
         lambda: find("Start on boot and Watchdog need battery optimization turned off."), 15)
    shell(f"cmd deviceidle whitelist +{TSUYU}")


def install_checker():
    adb("install", "-r", CHECKER_APK, timeout=180, check=True)
    adb("push", TARGET_APK, "/data/local/tmp/target.apk", timeout=120, check=True)
    give_target()


def give_target(user=0):
    shell(f"run-as {CHECKER} --user {user} sh -c 'mkdir -p files; cat > files/target.apk' < /data/local/tmp/target.apk", check=True)


def run_checker(user=0, extras=""):
    # With a mark, because Android 10 does not always clear the log.
    # The pause is for Android, which drops a start that comes while it still clears away the ended app.
    begin = f"run {time.monotonic_ns()}"
    shell(f"logcat -b main -c; am force-stop --user {user} {CHECKER}; sleep 1; log -t TsuyuApiCheck {begin}; "
          f"am start --user {user} -n {CHECKER}/.CheckActivity {extras}")

    def answer():
        log = shell("logcat -d -v raw -s TsuyuApiCheck").partition(begin)[2]
        return log if re.search("DONE|Asking|not running", log) else None
    return wait("answer of the API check", answer, 180, 2)


def ask_for_access(button, user=0):
    """Starts the checker until Tsuyu asks, which a new install can do only a moment after its first start."""
    for _ in range(6):
        log = run_checker(user)
        if "Asking" in log:
            tap(button)
            return
        if "DONE" in log:
            raise Failed("the checker has access without asking")
        time.sleep(3)
    raise Failed("the checker does not find the server")


def has_access(user=0):
    return "DONE" in run_checker(user)


def check_access():
    """What the checker says about its access. Leaves out its other checks, which take a minute."""
    def answer():
        log = run_checker(extras="--ez access true")
        # Right after its start the server has not found the app yet.
        return None if "not running" in log else log
    return wait("the server in the checker", answer, 30)


def keeps_access():
    if "DONE" not in check_access():
        raise Failed("the app lost its access")


def api(unsupported=UNSUPPORTED_WITHOUT_ROOT):
    install_checker()
    ask_for_access("Allow all the time")
    log = run_checker()
    supported = re.search(r"supported: .*\[(.*)\]", log)
    missing = OPERATIONS - set(supported[1].split(", ")) if supported else OPERATIONS
    if missing != unsupported:
        raise Failed(f"operations this Android does not offer: {missing}, expected: {unsupported}\n{'' if supported else log}")
    failures = [line for line in log.splitlines() if line.startswith("FAIL")]
    unexpected = [line for line in failures if line[5:].split(" -> ")[0] not in KNOWN_API_FAILURES]
    done = re.search("DONE.*", log)
    if unexpected or not done:
        raise Failed("\n".join(unexpected) or log)
    # Only the user service that breaks is reported, not one the app gave up before, and none waits for its time limit.
    record = shell("logcat -d -s UserServiceRecord:W")
    broken, late = record.count("ended before it was ready"), record.count("is not started in")
    if (broken, late) != (1, 0):
        raise Failed(f"{broken} user services ended while they started, expected: 1, and {late} ran into the time limit, expected: 0")
    # The checker has unbound from this user service without removing it, so it has to end with the checker.
    service = f"pidof {CHECKER}:plain"
    if not shell(service).strip():
        raise Failed("the user service that the checker left does not run")
    shell(f"am force-stop {CHECKER}")
    wait("end of the user service with its client", lambda: shell(f"{service}; echo asked").strip() == "asked", 20)
    return done[0] + (f", known: {'; '.join(failures)}" if failures else "")


def shut_down():
    """Restarts the device and returns as soon as Android is down."""
    # The log ends with the boot.
    check_crashes()
    before = shell("cat /proc/sys/kernel/random/boot_id").strip()
    # As from the power menu. "adb reboot" cuts Android off before it has saved the latest changes.
    shell("svc power reboot")
    wait("shutdown", lambda: shell("cat /proc/sys/kernel/random/boot_id", timeout=10).strip() not in ("", before)
         and "error" not in shell("echo", timeout=10), 300, 3)


def restart_device():
    shut_down()
    booted()


def reboot():
    restart_device()
    begin = time.monotonic()
    wait_server("server after the reboot", 180)
    took = time.monotonic() - begin
    open_tab("Status", "Tsuyu is running")
    wait("'Started on boot' on the home screen", says_started_on_boot)
    keeps_access()
    return f"{took:.0f} s after the boot"


def boot_start_canceled():
    """A start on boot that waits for Wi-Fi must not come up any more once the setting is off."""
    def waiting():
        return "Waiting for Wi-Fi" in shell("dumpsys notification --noredact")

    shell("svc wifi disable; sleep 3")
    try:
        restart_device()
        wait("start on boot waiting for Wi-Fi", waiting, 120, 3)
        # Not through a force stop, which would end the start as well.
        open_tab("Settings", "Start on boot")
        set_switch("Start on boot", False)
        wait("end of the waiting start", lambda: not waiting(), 20)
    finally:
        shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
    time.sleep(45)
    if server():
        raise Failed("the canceled start came up with Wi-Fi")
    start_on_boot()
    start_from_computer()


def waiting_start_ends():
    """A start that waits for Wi-Fi is over once Tsuyu was started in another way, also when that one is stopped again."""
    def waiting():
        return "Waiting for Wi-Fi" in shell("dumpsys notification --noredact")

    shell("svc wifi disable; sleep 3")
    try:
        restart_device()
        wait("start on boot waiting for Wi-Fi", waiting, 120, 3)
        start_from_computer()
        wait("end of the waiting start", lambda: not waiting(), 20)
        time.sleep(3)
        stop()
    finally:
        shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
    time.sleep(45)
    if server():
        raise Failed("the start that waited came up with Wi-Fi after the stop")
    start_from_computer()


def usb_debugging_off():
    """Who turns USB debugging off wants it off. The watchdog must not turn it on again, and says that it is off."""
    pid = server()
    if not pid:
        raise Failed("no server to begin with")
    # Turning it off cuts this connection as well, so the device does the rest alone and turns it on again.
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; input keyevent KEYCODE_HOME")
    # Android ends all that adb started along with it, so it leaves that group first.
    script = ("echo 0 > /sys/fs/cgroup/cgroup.procs; settings put global adb_enabled 0; sleep 25; settings get global adb_enabled > /data/local/tmp/usb_off; "
              "dumpsys notification --noredact | grep -F android.title= >> /data/local/tmp/usb_off; settings put global adb_enabled 1")
    shell(f"rm -f /data/local/tmp/usb_off; su 0 setsid sh -c '{script}' > /dev/null 2>&1 < /dev/null &")
    time.sleep(35)
    subprocess.run(["adb", "wait-for-device"], timeout=60)
    result = shell("cat /data/local/tmp/usb_off")
    if not result.startswith("0"):
        raise Failed("USB debugging came back on: " + result[:200])
    if "Watchdog turned off" not in result:
        raise Failed("nothing tells that the watchdog is off: " + result[:300])
    if server():
        raise Failed("the server runs again")
    # The answer in the notification. Its time is half an hour away, so the clock of the choice is turned back.
    shell("cmd statusbar expand-notifications")
    wait("choices in the notification", lambda: find("In 30 minutes") or tap_if_there("Expand") and False, 30)
    tap("In 30 minutes")
    wait("time of the return in the notification",
         lambda: "Turn on again: In 30 minutes" in shell("dumpsys notification --noredact"), 20)
    shell("cmd statusbar collapse")
    if "WatchdogReturnReceiver" not in shell(f"dumpsys alarm | grep -A 12 {TSUYU}"):
        raise Failed("no alarm brings the watchdog back")
    prefs = shell(f"su 0 grep -rl watchdog_return_at /data/user_de/0/{TSUYU} /data/user/0/{TSUYU}").split()[0]
    shell(f"am force-stop {TSUYU}; su 0 sed -i 's/name=\"watchdog_return_at\" value=\"[0-9]*\"/name=\"watchdog_return_at\" value=\"1\"/' {prefs}")
    open_tsuyu()
    wait_server("server after the chosen time", 90)
    wait("watchdog after the chosen time", lambda: "WatchdogService" in shell(f"dumpsys activity services {TSUYU}"), 20)


def start_before_unlock():
    """The server starts Tsuyu before the first unlock, where the watchdog cannot run yet. It has to come after that."""
    def watchdog_runs():
        return "WatchdogService" in shell(f"dumpsys activity services {TSUYU}")

    open_settings()
    set_switch("Watchdog", True)
    # It starts the watchdog too, once the user is unlocked.
    set_switch("Start on boot", False)
    shell("locksettings set-pin 1234")
    try:
        shut_down()
        adb("wait-for-device", timeout=300, check=True)
        wait("boot", lambda: shell("getprop sys.boot_completed", timeout=10).strip() == "1", 300, 3)
        start_from_computer()
        process = wait("Tsuyu before the unlock", lambda: shell(f"pidof {TSUYU}").strip(), 30)
        if "RUNNING_LOCKED" not in shell("am get-started-user-state 0"):
            raise Failed("the user is unlocked already")
        shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; sleep 2; input text 1234; input keyevent KEYCODE_ENTER")
        wait("unlock", lambda: "RUNNING_UNLOCKED" in shell("am get-started-user-state 0"), 60)
        wait("the watchdog after the unlock", watchdog_runs, 30)
        if shell(f"pidof {TSUYU}").strip() != process:
            raise Failed("Tsuyu started anew at the unlock, so this proves nothing")
    finally:
        shell("locksettings clear --old 1234")
    start_on_boot()


def boot_after_force_stop():
    """Android tells an app that was force-stopped of the boot only once it is opened. Then Tsuyu starts, and once."""
    boots, attempts = logged("DEVICE_BOOT"), logged("BOOT_ATTEMPT")
    shell(f"am force-stop {TSUYU}")
    restart_device()
    time.sleep(15)
    if server():
        raise Failed("the server runs although Tsuyu was force-stopped before the boot")
    open_tsuyu()
    wait_server("server once Tsuyu was opened")
    open_tab("Status", "Tsuyu is running")
    if (logged("DEVICE_BOOT"), logged("BOOT_ATTEMPT")) != (boots + 1, attempts + 1):
        raise Failed("not exactly one boot with one attempt in the log")


def stays_up():
    pid = server()
    if not pid:
        raise Failed("the server ended")
    time.sleep(20)
    if server() != pid:
        raise Failed(f"the server {pid} was replaced by '{server()}' or ended")


def damaged_config():
    """A file that was cut off costs the access once. What the user allows after that is stored again."""
    before = logged("ACCESS_LOST")
    shell(f"kill -9 {server()}; head -c 40 {CONFIG} > {CONFIG}.cut && mv {CONFIG}.cut {CONFIG}", check=True)
    start_from_computer()
    # In its start the server takes the permission from the apps it does not know, which ends them.
    open_tab("Status", "Tsuyu is running")
    wait("lost access in the log", lambda: logged("ACCESS_LOST") > before, 20)
    ask_for_access("Allow all the time")
    time.sleep(2)
    shell(f"kill -9 {server()}")
    start_from_computer()
    keeps_access()


def empty_entries_in_config():
    """An empty entry must not keep the server from starting."""
    pid = server()
    shell(f"kill -9 {pid}; sed -i 's/\"packages\":\\[/\"packages\":[null,/' {CONFIG}", check=True)
    if "[null," not in shell(f"cat {CONFIG}"):
        raise Failed("the config has no empty entry")
    start_from_computer()
    keeps_access()


def missing_config():
    """Without the file no app has access, although Android still knows the permission. Before, every app got all rights."""
    before = logged("ACCESS_LOST")
    shell(f"kill -9 {server()}; rm {CONFIG}")
    start_from_computer()
    open_tab("Status", "Tsuyu is running")
    wait("end of the permission", lambda: "API_V23: granted=true" not in shell(f"dumpsys package {CHECKER}"), 20)
    wait("lost access in the log", lambda: logged("ACCESS_LOST") == before + 1, 20)
    ask_for_access("Allow all the time")
    time.sleep(2)
    keeps_access()


def unseen_restart():
    """While Tsuyu itself does not run, one server ends and another one comes. That is a start in the log, connecting to it
    again is none."""
    starts = logged("SERVICE_STARTED")
    shell(f"input keyevent KEYCODE_HOME; sleep 1; su 0 kill -9 $(pidof {TSUYU}); kill -9 $(pidof shizuku_server); sleep 2")
    start_from_computer()
    wait("start in the log", lambda: logged("SERVICE_STARTED") > starts, 20)
    for _ in range(2):
        shell(f"am force-stop {TSUYU}")
        open_tab("Status", "Tsuyu is running")
    if logged("SERVICE_STARTED") != starts + 1:
        raise Failed("connecting to the same server counts as a start")


def clear_storage():
    """Android leaves this to Tsuyu, which asks the same question first."""
    shell(f"su 0 am start -n {TSUYU}/moe.shizuku.manager.settings.ManageSpaceActivity")
    tap("OK")
    wait("end of the settings of Tsuyu", lambda: "No such file" in
         shell(f"su 0 ls /data/user_de/0/{TSUYU}/shared_prefs/settings.xml 2>&1"), 20)


def uninstall():
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)


def start_from_computer(prefix=""):
    if not version():
        adb("install", NEW, timeout=180, check=True)
        shell(f"pm grant {TSUYU} android.permission.POST_NOTIFICATIONS")
    folder = re.search(r"package:(.*)/base\.apk", shell(f"pm path {TSUYU}"))[1]
    shell(f"{prefix}{folder}/lib/*/libshizuku.so", check=True)
    wait_server("server after the command from a computer", 30)


def starts_at_once():
    """Starts from different sides leave one server, and it leaves the processes of other apps alone."""
    def servers():
        """Of the shell user, so without the process of the app below."""
        return shell("ps -A -o USER,PID,NAME | grep '^shell .* shizuku_server$'").split()[1::3]

    starter = shell(f"pm path {TSUYU}").splitlines()[0].removeprefix("package:").replace("base.apk", "lib/*/libshizuku.so")
    other = f"run-as {CHECKER} sh -c 'exec -a shizuku_server sh -c \"while :; do sleep 1; done\"'"
    left = "ps -A -o USER,NAME | grep -c '^u.*shizuku_server$'"
    try:
        shell(f"{other} >/dev/null 2>&1 &")
        wait("the process of the app", lambda: shell(left).strip() == "1", 10)
        for _ in range(3):
            shell(f"for i in 1 2 3 4; do LD_LIBRARY_PATH=/data/local/tmp {starter} >/dev/null 2>&1 & done; wait")
            time.sleep(3)
            if len(servers()) != 1:
                raise Failed(f"four starts at once left {len(servers())} servers")
        if shell(left).strip() != "1":
            raise Failed("a start ended the process of an app")
        if "LD_LIBRARY_PATH" in shell(f"tr '\\0' '\\n' < /proc/{servers()[0]}/environ"):
            raise Failed("the server has the libraries of the terminal")
        # A start that cannot go on.
        before = servers()
        out = shell(f"{starter} --apk=/data/app/gone/base.apk; echo exit $?")
        if "exit 0" in out or servers() != before:
            raise Failed(f"a failed start cost the server: {out}")
    finally:
        shell("su 0 pkill -9 -f 'while :'")
    wait_server("server after the starts")


def service_ends():
    """The process of a user service has the rights of the server, so it ends with it, also after a garbage collection."""
    process = f"{CHECKER}:daemon"
    check_access()
    run_checker(extras="--ez access true --ez daemon true")
    pid = wait("the user service", lambda: shell(f"pidof {process}").strip(), 30)
    shell(f"kill -10 {pid}")
    time.sleep(3)
    shell(f"kill -9 {server()}")
    wait("end of the user service", lambda: not shell(f"pidof {process}").strip(), 15)
    start_from_computer()


def boot_offer():
    """The hint after the first start has a button, and nothing happens without a tap on it."""
    open_tsuyu()
    hint = "Start automatically when the device restarts?"
    wait("hint about start on boot with its button", lambda: {hint, "Turn on"} <= {node[0] for node in nodes()}, 30)
    # It comes before the screen has its first layout, and must not lie over the tabs for that.
    screen = shell("cat /sdcard/ui.xml")
    button = re.search(r'text="Turn on"[^>]*bounds="\[\d+,\d+\]\[\d+,(\d+)\]"', screen)
    tabs = re.search(r'text="Settings"[^>]*bounds="\[\d+,(\d+)\]', screen)
    if not button or not tabs or int(button[1]) > int(tabs[1]):
        raise Failed("the hint about start on boot lies over the tabs")
    wait("end of the hint", lambda: not find(hint), 60)
    time.sleep(3)
    if not find("Tsuyu is running"):
        raise Failed("the hint did something on its own")


def reinstall():
    """The new installation has another UID, which the running server does not know."""
    # Its process is there before it has loaded its libraries, which the removal takes away.
    open_tab("Status", "Tsuyu is running")
    pid = server()
    adb("uninstall", TSUYU, check=True)
    adb("install", NEW, timeout=180, check=True)
    wait("end of the old server", lambda: server() != pid, 30, 2)
    open_tsuyu()
    wait("home screen of the new installation", lambda: find("Tsuyu is not running"), 30)


def check_crashes():
    # The server is no app, so its own exceptions carry no process name, only its classes.
    crash = shell("logcat -d -b crash")
    blocks = [b for b in re.split(r"(?=^.*FATAL EXCEPTION|^.*\*\*\* \*\*\*)", crash, flags=re.M)
              if re.search(f"{re.escape(TSUYU)}|shizuku_server|rikka\\.shizuku|moe\\.shizuku\\.(manager|server)", b)]
    # Android tells here of an app that did not react for five seconds, which is no crash.
    blocks += [line for line in shell("logcat -d -b events -s am_anr").splitlines() if "moe.shizuku" in line]
    if blocks:
        raise Failed("\n".join(blocks)[:6000])


# Steps of the full run

def force_stopped():
    return "stopped=true" in shell(f"dumpsys package {CHECKER} | grep -m1 -o 'stopped=[a-z]*'")


def revoke_is_no_force_stop():
    """Taking the access away ends the process of the app, but leaves its alarms, jobs and accessibility service alone."""
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true; input keyevent KEYCODE_HOME")
    wait("the app at the server", lambda: "DONE" in check_access(), 20)
    pid = shell(f"pidof {CHECKER}").strip()
    open_tab("Status", "Tsuyu is running")
    set_switch("Tsuyu API check", False)
    wait("end of the process after the revoke", lambda: pid not in shell(f"pidof {CHECKER}; echo asked").split(), 10)
    if force_stopped():
        raise Failed("the revoke force-stopped the app")
    if "DONE" in check_access():
        raise Failed("the app still has access after the revoke")
    open_tab("Status", "Tsuyu is running")
    set_switch("Tsuyu API check", True)
    keeps_access()


def timed_access():
    adb("uninstall", CHECKER)
    install_checker()
    ask_for_access("Allow for a custom time")
    wait("field for the minutes", lambda: find("Time in minutes", "OK"))
    shell("input text 1")
    tap("OK")
    # Without all its checks, which take longer than the minute.
    keeps_access()
    left = "ps -A -o ARGS | grep -c '^sleep 7777'"
    push_rish()
    rish("nohup sleep 7777 >/dev/null 2>&1 &")
    if shell(left).strip() != "1":
        raise Failed("no command runs in the minute")
    time.sleep(75)
    if shell(left).strip() != "0":
        raise Failed("a command outlived the access it was started with")
    # From this version on, the server may end the app without a force stop. Only it does so here, not Android.
    if int(shell("getprop ro.build.version.sdk")) >= 36 and force_stopped():
        raise Failed("the end of the minute force-stopped the app")
    if has_access():
        raise Failed("access did not end after a minute")
    shell("input keyevent KEYCODE_BACK")


def other_answers():
    """Access until the app ends, and none at all, after which the app may ask again. Each request gets one answer."""
    def log():
        return shell("logcat -d -v raw -s TsuyuApiCheck")

    def answers():
        return re.findall(r"answer to request (\d+): (\w+)", log())

    def asking():
        return "RequestPermissionActivity" in shell("dumpsys activity activities | grep -i resumedactivity")

    adb("uninstall", CHECKER)
    install_checker()
    wait("a request", lambda: "Asking" in run_checker() and wait("its dialog", asking, 10), 40)
    adb("uninstall", CHECKER, check=True)
    wait("end of the request of an app that was removed", lambda: not asking(), 10)
    install_checker()
    wait("the first request", lambda: "Asking" in run_checker(), 30)
    # The app asks from a new process, and then once more with another code. The dialog is for its last request.
    run_checker()
    shell(f"am start --activity-clear-task -n {CHECKER}/.CheckActivity --ei code 2")
    wait("a no for the request before the last", lambda: answers() == [("1", "no")], 10)
    tap("Only this time")
    wait("a yes for the last request", lambda: answers() == [("1", "no"), ("2", "yes")], 10)
    # In the same process, which has the access.
    shell(f"am start --activity-clear-task -n {CHECKER}/.CheckActivity --ez access true")
    wait("access until the app ends", lambda: "DONE" in log(), 20)
    # What it leaves running loses the access with it, although it is no part of the app.
    left = f"pidof {CHECKER}:daemon; ps -A -o ARGS | grep '^sleep 6666'"
    shell(f"am start --activity-clear-task -n {CHECKER}/.CheckActivity --ez access true --ez daemon true")
    wait("a user service and a command of the app", lambda: len(shell(left).split("\n")) == 3, 30)
    shell(f"am force-stop {CHECKER}")
    wait("their end with the app", lambda: shell(f"{left}; echo asked").strip() == "asked", 15)
    ask_for_access("Deny")
    ask_for_access("Allow all the time")
    keeps_access()


def block_requests():
    open_settings()
    set_switch("Block new requests", True)
    adb("uninstall", CHECKER)
    install_checker()
    # Tells "not running" until the new app got the binder.
    wait("the checker asking", lambda: "Asking" in run_checker(), 60)
    for _ in range(2):
        # The dialog would come a moment after the request.
        time.sleep(8)
        if find("Allow all the time"):
            raise Failed("Tsuyu asks although requests are blocked")
        if has_access():
            raise Failed("access without asking")
    open_settings()
    set_switch("Block new requests", False)
    ask_for_access("Allow all the time")
    if not has_access():
        raise Failed("no access after Allow")


def app_lock():
    """Lock Tsuyu: a new process shows nothing before the PIN, and other apps can still ask for access."""
    def asked():
        return "BiometricPrompt" in shell("dumpsys window | grep mCurrentFocus")

    def answer():
        wait("the question for the PIN", asked, 30)
        time.sleep(1)
        shell("input text 1234; input keyevent KEYCODE_ENTER")

    offer_backup({"app_lock": False})
    shell("locksettings set-pin 1234")
    try:
        open_settings()
        switch = switch_near("Lock Tsuyu")
        shell(f"input tap {switch[1]} {switch[2]}")
        answer()
        wait("the lock turned on", lambda: switch_near("Lock Tsuyu")[3], 20)
        shell(f"am force-stop {TSUYU}")
        open_tsuyu()
        wait("the question for the PIN", asked, 30)
        if find("Templates", "Settings"):
            raise Failed("Tsuyu shows its screen before the PIN")
        shell("input keyevent KEYCODE_BACK")
        wait("Tsuyu gone after a no", lambda: TSUYU not in shell("dumpsys activity activities | grep topResumedActivity"), 20)
        if not has_access():
            raise Failed("the lock of Tsuyu keeps an app from its access")
        open_tsuyu()
        answer()
        wait("Tsuyu after the PIN", lambda: find("Templates"), 30)
        # A backup that turns the lock off asks as well.
        tap("Settings")
        tap_row("Restore")
        wait("the lock in the list of the restore", lambda: any("turned off" in node[0] and "Lock Tsuyu" in node[0] for node in nodes()), 20)
        tap("OK")
        wait("the question for the PIN before the restore", asked, 20)
        shell("input keyevent KEYCODE_BACK")
        time.sleep(3)
        # Clearing the storage would end the lock, so that takes the PIN too. A no leaves everything as it was.
        shell(f"su 0 am start -n {TSUYU}/moe.shizuku.manager.settings.ManageSpaceActivity")
        wait("the question for the PIN before the storage is cleared", asked, 30)
        shell("input keyevent KEYCODE_BACK")
        time.sleep(2)
        # The question stays on top after a no. Without a PIN it must not keep the user out.
        shell(f"am force-stop {TSUYU}")
        open_tsuyu()
        wait("the question for the PIN", asked, 30)
        shell("input keyevent KEYCODE_BACK")
        time.sleep(2)
    finally:
        # Without a screen lock there is nothing to ask with, and the switch turns off freely.
        shell("locksettings clear --old 1234")
    open_settings()
    if not switch_near("Lock Tsuyu")[3]:
        raise Failed("a restore turned the lock off without the PIN")
    set_switch("Lock Tsuyu", False)


def push_rish():
    with tempfile.TemporaryDirectory() as folder:
        dex = zipfile.ZipFile(NEW).extract("assets/rish_shizuku.dex", folder)
        adb("push", dex, "/data/local/tmp/rish.dex", check=True)
    shell(f"run-as {CHECKER} sh -c 'cat > files/rish.dex; chmod 400 files/rish.dex' < /data/local/tmp/rish.dex", check=True)


def terminal():
    """rish, as a terminal app runs it."""
    push_rish()
    out = rish("id -u; exit 7")
    if out.split()[-2:] != ["2000", "exit=7"]:
        raise Failed(f"rish answered: {out}")
    # Android ends the process of Tsuyu in the background. Then the request starts it, and the binder follows a moment later.
    for _ in range(5):
        shell(f"su 0 kill -9 $(pidof {TSUYU})")
        time.sleep(3)
        out = rish("id -u")
        if out.split()[-2:] != ["2000", "exit=0"]:
            raise Failed(f"rish answered while Tsuyu did not run: {out}")
    # Some systems do not deliver the broadcast. The terminal is in front then, and may open the activity.
    receiver = f"{TSUYU}/moe.shizuku.manager.receiver.BinderRequestReceiver"
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true; su 0 pm disable {receiver}", check=True)
    try:
        out = rish("id -u")
    finally:
        shell(f"su 0 pm enable {receiver}")
    if out.split()[-2:] != ["2000", "exit=0"]:
        raise Failed(f"rish answered without the broadcast: {out}")


def rish_without_environment():
    """A job of cron and a widget start rish without the variables of Android."""
    push_rish()
    with tempfile.TemporaryDirectory() as folder:
        adb("push", zipfile.ZipFile(NEW).extract("assets/rish", folder), "/data/local/tmp/rish.sh", check=True)
    files = f"/data/data/{CHECKER}/files"
    shell(f"run-as {CHECKER} sh -c 'cat > {files}/rish; cp {files}/rish.dex {files}/rish_shizuku.dex; chmod 400 {files}/rish_shizuku.dex' "
          "< /data/local/tmp/rish.sh", check=True)
    bare = f"env -i RISH_APPLICATION_ID={CHECKER} /system/bin/sh {files}/rish -c \"id -u\""
    out = shell(f"run-as {CHECKER} sh -c '{bare}; echo exit=$?'")
    if out.split()[-2:] != ["2000", "exit=0"]:
        raise Failed(f"with another process to ask, rish answered: {out}")
    # Without a shell around it, nobody has the variables.
    out = shell(f"am force-stop {CHECKER}; run-as {CHECKER} {bare}; echo exit=$?")
    if "BOOTCLASSPATH is not set" not in out or "exit=1" not in out:
        raise Failed(f"without the variables, rish answered: {out}")


def rish_in_shared_folder():
    """There other apps could replace the dex, also for root, which may write everywhere."""
    folder = "/sdcard/Download/rish-test"
    with tempfile.TemporaryDirectory() as local:
        archive = zipfile.ZipFile(NEW)
        shell(f"mkdir -p {folder}")
        for name in "rish", "rish_shizuku.dex":
            adb("push", archive.extract(f"assets/{name}", local), f"{folder}/{name}", check=True)
    try:
        for prefix in "", "su 0 ":
            out = shell(f"{prefix}sh {folder}/rish -c 'id -u' 2>&1; echo exit=$?")
            if "Cannot remove the write permission" not in out or "exit=1" not in out:
                raise Failed(f"{prefix}rish in a shared folder answered: {out}")
    finally:
        shell(f"rm -r {folder}")


def system_restarts():
    """The system restarts without the device. The service goes on and has to become known to the new system."""
    old = server()
    before = shell("pidof system_server").strip()
    shell("su 0 kill -9 $(pidof system_server)")
    wait("new system", lambda: shell("pidof system_server").strip() not in ("", before), 60, 2)
    booted()
    wait("new server", lambda: server() not in ("", None, old), 60, 2)
    # It comes to the front last, over what was opened before.
    wait("home screen", lambda: "auncher" in shell("wm dismiss-keyguard; dumpsys window | grep mCurrentFocus"), 90, 2)
    if "before system ready" in shell(f"logcat -d --pid={server()}"):
        raise Failed("the server came too early for the system")
    open_tab("Status", "Tsuyu is running")
    keeps_access()


def rish(command):
    return shell(f"""run-as {CHECKER} sh -c 'RISH_APPLICATION_ID={CHECKER} /system/bin/app_process """
                 f"""-Djava.class.path=/data/data/{CHECKER}/files/rish.dex /system/bin --nice-name=rish """
                 f"""rikka.shizuku.shell.ShizukuShellLoader -c "{command}"; echo exit=$?'""")


def commands_end():
    """What an app started in the background outlives the terminal, but not the access of the app."""
    left = "ps -A -o ARGS | grep -c '^sleep 7777'"
    rish("nohup sleep 7777 >/dev/null 2>&1 &")
    time.sleep(3)
    if shell(left).strip() != "1":
        raise Failed("the command did not outlive the terminal")
    open_tab("Status", "Tsuyu is running")
    set_switch("Tsuyu API check", False)
    wait("end of the command after the revoke", lambda: shell(left).strip() == "0", 10)
    set_switch("Tsuyu API check", True)


def stays_ended(app):
    """Ends the process and tells whether nothing brings it back at once."""
    shell(f"su 0 kill -9 $(pidof {app})")
    time.sleep(3)
    return not shell(f"pidof {app}").strip()


def hanging_app():
    """An app that does not answer keeps neither Tsuyu nor the other apps from getting the binder. Nor does Tsuyu."""
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true")
    open_tab("Status", "Tsuyu is running")
    # Behind Tsuyu, where Android does not notice it.
    shell(f"su 0 kill -STOP $(pidof {CHECKER})", check=True)
    shell(f"kill -9 {server()}")
    wait("end of the server on the home screen", lambda: find("Tsuyu is not running"), 30)
    start_from_computer()
    wait("'running' while an app hangs", lambda: find("Tsuyu is running"), 30)

    # One that hangs from its start on. Android tells the server of the starts of all apps in a row.
    shell("input keyevent KEYCODE_HOME")
    wait("end of both apps", lambda: stays_ended(CHECKER) and stays_ended(TSUYU), 40)

    def sent(app):
        return shell("logcat -d -s Service:I").count(f"send binder to user app {app} ")

    before = sent(TSUYU)
    shell(f"am set-debug-app -w {CHECKER}; am start -n {CHECKER}/.CheckActivity --ez idle true")
    try:
        time.sleep(2)
        # Starts Tsuyu without a screen.
        shell(f"content call --uri content://{TSUYU}.shizuku --method start")
        wait("binder for Tsuyu while another app hangs in its start", lambda: sent(TSUYU) > before, 5)
    finally:
        shell(f"am clear-debug-app; am force-stop {CHECKER}")

    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true; su 0 kill -STOP $(pidof {TSUYU})", check=True)
    shell(f"kill -9 {server()}")
    before = sent(CHECKER)
    start_from_computer()
    wait("binder for another app while Tsuyu hangs", lambda: sent(CHECKER) > before, 10)
    shell(f"am force-stop {TSUYU}")


def other_signer():
    """Access belongs to the certificate it was given to, so an app that got the UID of another one has to ask."""
    # An app that is installed again gets another UID. So the stored certificate changes here instead of the app.
    shell(f"""kill -9 {server()}; sed -i -E 's/("signers":\\[")[0-9a-f]+/\\1{'0' * 64}/g' {CONFIG}""", check=True)
    if "0" * 64 not in shell(f"cat {CONFIG}"):
        raise Failed("no stored certificate to change")
    start_from_computer()
    open_tab("Status", "Tsuyu is running")
    ask_for_access("Allow all the time")


def revoked_in_android():
    """Access that the user takes away in the settings of Android is over, also for a command that runs on."""
    left = "ps -A -o ARGS | grep -c '^sleep 7777'"
    push_rish()
    rish("nohup sleep 7777 >/dev/null 2>&1 &")
    time.sleep(3)
    if shell(left).strip() != "1":
        raise Failed("no command that runs on")
    # Android ends the app, which tells the server.
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true")
    shell(f"pm revoke {CHECKER} moe.shizuku.manager.permission.API_V23", check=True)
    wait("end of the command after the access was taken away in Android", lambda: shell(left).strip() == "0", 20)
    ask_for_access("Allow all the time")


def uninstalled_app():
    """Nothing of an app that was uninstalled stays: neither its access nor a command."""
    left = "ps -A -o ARGS | grep -c '^sleep 7778'"
    push_rish()
    rish("nohup sleep 7778 >/dev/null 2>&1 &")
    time.sleep(3)
    if shell(left).strip() != "1" or not stored_access():
        raise Failed("no command that runs on, or no stored access")
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true")
    adb("uninstall", CHECKER, check=True)
    wait("end of the command after its app was uninstalled", lambda: shell(left).strip() == "0", 30)
    wait("end of the stored access", lambda: CHECKER not in shell(f"cat {CONFIG}"), 30)
    install_checker()
    ask_for_access("Allow all the time")


def force_stop_holds():
    """The end of an app that ran before the server must not look like a start, for which the server would call it."""
    shell(f"am start -W -n {CHECKER}/.CheckActivity --ez idle true; kill -9 {server()}")
    start_from_computer()
    time.sleep(5)
    shell(f"am force-stop {CHECKER}")
    time.sleep(5)
    if shell(f"pidof {CHECKER}").strip():
        raise Failed("the server started an app again that was force-stopped")


def stored_access(user=0):
    """Whether the server has stored access for the checker, which is what counts after its next start."""
    config = json.loads(shell(f"cat {CONFIG}"))
    return any(CHECKER in entry["packages"] and entry["uid"] // 100000 == user and entry["flags"] & 2 for entry in config["packages"])


def revoke_while_hanging():
    """A user service that does not answer keeps neither its app from losing access nor Tsuyu from answering."""
    if not (has_access() and stored_access()):
        raise Failed("no access to take away")
    service = f"pidof {CHECKER}:plain"
    shell(f"kill -STOP $({service})", check=True)
    open_tab("Status", "Tsuyu is running")
    switch = switch_near("Tsuyu API check")
    shell(f"input tap {switch[1]} {switch[2]}")
    wait("end of the access while a user service hangs", lambda: not stored_access(), 10)
    wait("end of the user service that hangs", lambda: shell(f"{service}; echo asked").strip() == "asked", 10)
    set_switch("Tsuyu API check", True)


def new_template():
    """Makes one named "Lab" that takes the two strongest permissions away, and one that Tsuyu checks for each operation."""
    open_tab("Status", "Templates")
    tap("Templates")
    tap("New template")
    tap("Template name")
    shell("input text Lab; input keyevent KEYCODE_BACK")
    set_switch("Shell commands", False)
    set_switch("User service", False)
    set_switch("Install and uninstall apps", False)
    tap("OK")
    wait("the new template in the list", lambda: {"Lab", "8 of 11 permissions"} <= {node[0] for node in nodes()})
    tap("Close")


def template_for_new_apps(name):
    """Opens the templates and lets new apps get one of them."""
    open_tab("Status", "Templates")
    tap("Templates")
    row = wait(f"template '{name}'", lambda: find(name))

    def radio():
        # Between the name and the line below it.
        return min((node for node in nodes() if node[3] is not None), key=lambda node: abs(node[2] - row[2] - 26))

    shell(f"input tap {radio()[1]} {radio()[2]}")
    wait(f"'{name}' for new apps", lambda: radio()[3], 10)
    tap("Close")


def named_service():
    """The limit to single system services, and the pause for all apps at once."""
    open_tab("Status", "Tsuyu is running")
    tap("Tsuyu API check")
    tap("Limit to specific services (all)")
    tap("Select none")
    tap("Search services")
    shell("input text .IPackageManager; input keyevent KEYCODE_BACK")
    service = wait("the service in the list", lambda: next(
        (node for node in nodes() if node[0].endswith("android.content.pm.IPackageManager")), None))
    shell(f"input tap {service[1]} {service[2]}")
    wait("the choice", lambda: find("Limit to specific services (1 selected)"))
    tap("OK")
    wait("the limit in the list of apps", lambda: find("Allowed · 11 of 11 permissions"))
    reached = re.search("services that answer: (.*)", check_access())
    if not reached or reached[1].split() != ["package"]:
        raise Failed(f"with access to the package service only, the app reaches: {reached and reached[1]}")
    open_tab("Status", "Tsuyu is running")
    tap("Apps: More options")
    tap("Pause active")
    wait("end of the access of all apps", lambda: "API_V23: granted=true" not in shell(f"dumpsys package {CHECKER}"), 10)
    tap("Resume")
    keeps_access()


def templates():
    """A template of the user limits the next app that gets access. Then several apps get another one at once."""
    new_template()
    template_for_new_apps("Lab")
    adb("uninstall", CHECKER)
    install_checker()
    ask_for_access("Allow all the time")
    log = run_checker()
    if "PASS operations follow the permissions" not in log:
        raise Failed(f"an operation does not ask for its permission, or there is no access: {log}")
    push_rish()
    if "uid=2000" in rish("id"):
        raise Failed("the new app may run shell commands although its template says no")
    open_tab("Status", "Tsuyu is running")
    wait("the limit in the list of apps", lambda: find("Allowed · 8 of 11 permissions"))

    def select():
        """A long press starts the selection."""
        app = find("Tsuyu API check")
        shell(f"input swipe {app[1]} {app[2]} {app[1]} {app[2]} 900")

    select()
    tap("Apply template (1)")
    tap("Everything")
    wait("all permissions after the other template", lambda: find("Allowed · all permissions"))
    if "uid=2000" not in rish("id"):
        raise Failed("no shell commands although the app got all permissions again")
    select()
    tap("Turn off (1)")
    wait("end of the access of the selection", lambda: "API_V23: granted=true" not in shell(f"dumpsys package {CHECKER}"), 10)
    select()
    tap("Turn on (1)")
    if not has_access():
        raise Failed("no access although it was allowed for the selection")
    template_for_new_apps("Everything")


def before_wireless_debugging():
    """The app itself before Android 11. A TCP port is the only way to start there without a computer, whatever the
    backup of a newer device says about TCP mode."""
    shell(f"cmd deviceidle whitelist +{TSUYU}")
    open_settings()
    set_switch("Watchdog", True)
    tap_row("Diagnostics")
    wait("state of the server in the diagnostics", lambda: any(node[0].startswith("Running over") for node in nodes()))
    # The list is searched downwards only.
    open_settings()
    set_switch("Watchdog", False)
    stop()
    settings_file = f"/data/user_de/0/{TSUYU}/shared_prefs/settings.xml"
    shell(f"am force-stop {TSUYU}; su 0 sed -i -e /tcp_mode/d -e 's,</map>,<boolean name=\"tcp_mode\" value=\"false\" /></map>,' {settings_file}; "
          "su 0 setprop service.adb.tcp.port 5555", check=True)
    try:
        open_tab("Status", "Tsuyu is not running")
        tap("Start")
        # The adbd of this emulator does not listen on the port, so the start itself fails.
        wait("screen of the start", lambda: any(node[0].startswith("Starting with wireless adb") for node in nodes()), 20)
    finally:
        shell(f"su 0 setprop service.adb.tcp.port 0; am force-stop {TSUYU}")
    start_from_computer()


@contextlib.contextmanager
def adb_refused():
    """Tsuyu cannot reach adb meanwhile. Gives a function that tells whether it tried."""
    uid = shell(f"pm list packages -U {TSUYU}").split("uid:")[1].split()[0]
    refuse = f"OUTPUT -o lo -p tcp -m owner --uid-owner {uid} -j REJECT --reject-with tcp-reset"
    shell(f"su 0 iptables -I {refuse}")
    try:
        # The count of packets comes first. Now and then iptables answers with an error instead.
        yield lambda: bool(re.match(r"\s*[1-9]", shell("su 0 iptables -L OUTPUT 1 -n -v -x")))
    finally:
        shell(f"su 0 iptables -D {refuse}")


def allow_intents():
    """Lets automation apps start and stop Tsuyu. Gives a function that sends such an intent."""
    open_tab("Tools", "View intents")
    tap("View intents")
    set_switch("Allow start, stop and status intents", True)
    token = next((node[0] for node in nodes() if re.fullmatch(r"[\w-]{16,}", node[0])), None)
    if not token:
        raise Failed("no token in the sheet")
    # The sheet would cover the tabs.
    shell("input keyevent KEYCODE_BACK")

    def send(action, secret=token):
        return shell(f"am broadcast -a {TSUYU}.{action.upper()} --es auth {secret} "
                     f"-n {TSUYU}/moe.shizuku.manager.receiver.Manual{action}Receiver")
    return send


def started_elsewhere(send):
    """A start in the background gives up its search once a server came up in another way, and leaves that one alone."""
    def wireless():
        return shell("settings get global adb_wifi_enabled").strip()

    stop()
    if not keeps_wireless():
        wait("wireless debugging off while Tsuyu is stopped", lambda: wireless() == "0", 20)
    with nothing_found():
        send("Start")
        wait("the search", lambda: wireless() == "1", 20, 0.5)
        time.sleep(2)
        start_from_computer()
        pid = server()
        # The search itself turns it off for a moment, but not before 15 seconds.
        if not keeps_wireless():
            wait("end of the search", lambda: wireless() == "0", 8, 0.5)
        time.sleep(25)
        if server() != pid:
            raise Failed("the start in the background ended the server that was started in another way")


def automation():
    send = allow_intents()
    started_elsewhere(send)

    def expect(state):
        wait(f"status '{state}'", lambda: f'data="{state}"' in send("Status"), 30)

    def starting():
        return "Starting Tsuyu" in shell("dumpsys notification --noredact | grep -F android.title=")

    pid = server()
    expect("running")
    send("Stop", "wrong")
    time.sleep(5)
    if server() != pid:
        raise Failed("stopped with a wrong token")
    send("Stop")
    wait("end of the server after the stop intent", lambda: not server(), 30)
    expect("stopped")

    # A start that fails has to end as well, or the button to start stays off.
    with adb_refused() as refused:
        send("Start")
        wait("refused connection", refused, 90)
        # The first one comes before the start itself, which then tries for ten seconds.
        time.sleep(15)
        expect("stopped")
    send("Start")
    wait_server("server after the start intent")
    expect("running")

    # Every app can open the home screen, but only Tsuyu itself knows the secret that makes it start or pair.
    request = f"am start -f 0x30000000 -n {TSUYU}/moe.shizuku.manager.MainActivity"

    def another_app_requests(extra):
        shell(f"{request} --ez {extra} true; sleep 3; {request} --es {extra} wrong; sleep 12")

    # Pairing turns on the accessibility service of Tsuyu, on a phone only for a moment.
    shell("settings delete secure enabled_accessibility_services")
    another_app_requests("show_pairing_dialog")
    if "name:enabled_accessibility_services" in shell("dumpsys settings"):
        raise Failed("every app can start pairing")
    pid = server()
    another_app_requests("start_service_via_wadb")
    if server() != pid:
        raise Failed("every app can restart the server")
    send("Stop")
    wait("end of the server", lambda: not server(), 30)
    another_app_requests("start_service_via_wadb")
    if server():
        raise Failed("every app can start the server")
    shell(f"{request} --es start_service_via_wadb {request_secret()}")
    wait_server("server after the request of the notification")
    # Stopped before it is there, the server would leave the screen of the start waiting for it.
    expect("running")

    # On a busy device the server of a start may come only after the stop, which has to end it all the same.
    shell("for i in 1 2 3 4 5 6; do timeout 300 sh -c 'while :; do :; done' >/dev/null 2>&1 & done")
    try:
        for _ in range(3):
            send("Stop")
            wait("end of the server", lambda: not server(), 30)
            send("Start")
            time.sleep(1)
            send("Stop")
            time.sleep(20)
            if server():
                raise Failed("the stop during a start got lost")
            if starting():
                raise Failed("a notification still tells of a start that was stopped")
        send("Start")
        time.sleep(1)
        send("Stop")
        send("Start")
        wait_server("server after a start right behind that stop")
        # The one of the stopped start may come first.
        time.sleep(15)
        stays_up()
    finally:
        shell("pkill -f 'while :; do'")

    # A start that waits ends with a stop as well.
    send("Stop")
    wait("end of the server", lambda: not server(), 30)
    shell("svc wifi disable; sleep 3")
    try:
        send("Start")
        wait("start waiting for Wi-Fi", lambda: "Waiting for Wi-Fi" in shell("dumpsys notification --noredact"), 30)
        open_tab("Status", "Waiting for Wi-Fi. Tsuyu starts automatically once Wi-Fi is connected.")
        send("Stop")
        wait("end of the notification with the start", lambda: not starting(), 10)
    finally:
        shell("svc wifi enable")
    send("Start")
    wait_server("server after a start with Wi-Fi back")

    # Android turns wireless debugging off again on a network that it does not trust. Behind a locked screen the start then
    # waits for the unlock to turn it on once more, but not after a stop.
    def wireless():
        return shell("settings get global adb_wifi_enabled").strip()
    send("Stop")
    wait("end of the server", lambda: not server(), 30)
    with nothing_found():
        # The image has no lock screen.
        shell("locksettings set-disabled false; input keyevent KEYCODE_SLEEP; sleep 6")
        send("Start")
        wait("wireless debugging on for the search", lambda: wireless() == "1", 20)
        shell("for on in 0 1 0; do settings put global adb_wifi_enabled $on; sleep 2; done")
        send("Stop")
        shell("sleep 3; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; sleep 4; locksettings set-disabled true")
        if wireless() != "0":
            raise Failed("unlocking the screen turns wireless debugging on for a start that was stopped")
    if keeps_wireless():
        # Tsuyu could not turn it on again without its server.
        shell("settings put global adb_wifi_enabled 1")
    send("Start")
    wait_server("server at the end")


def request_secret():
    """What the notifications of Tsuyu send to its home screen."""
    found = shell(f"su 0 grep -rhoE 'update_request.>[^<]+' /data/user/0/{TSUYU}/shared_prefs /data/user_de/0/{TSUYU}/shared_prefs")
    return found.split(">")[1].strip()


@contextlib.contextmanager
def nothing_found():
    """A search for wireless debugging gets no answers meanwhile."""
    def rules(action):
        for tool in "iptables", "ip6tables":
            shell(f"su 0 {tool} -{action} OUTPUT -p udp --dport 5353 -j DROP; su 0 {tool} -{action} INPUT -p udp --dport 5353 -j DROP")
    rules("I")
    try:
        yield
    finally:
        rules("D")


def lost_search():
    """The process ends in a search, and Tsuyu is only opened after that: wireless debugging must not stay on."""
    def wireless():
        return shell("settings get global adb_wifi_enabled").strip()

    stop()
    if keeps_wireless():
        start()
        return
    wait("wireless debugging off while Tsuyu is stopped", lambda: wireless() == "0", 30)
    with nothing_found():
        open_tab("Status", "Start")
        tap("Start")
        wait("wireless debugging on for the search", lambda: wireless() == "1", 15)
        time.sleep(1)
        shell(f"su 0 kill -9 $(pidof {TSUYU})")
        time.sleep(2)
        open_tsuyu()
        # From Android 17 on only a server may turn it off.
        if int(shell("getprop ro.build.version.sdk")) < 37:
            wait("wireless debugging off after the lost search", lambda: wireless() == "0", 30)
    start()
    wait("wireless debugging off after the start", lambda: wireless() == "0", 60)


def covered_question():
    """Another app dims the screen. Before Android 12 its window stays over the question of Tsuyu."""
    def ask():
        shell(f"am force-stop {CHECKER}; pm revoke {CHECKER} moe.shizuku.manager.permission.API_V23")
        time.sleep(2)
        shell(f"am start -W -n {CHECKER}/.CheckActivity --ez cover true")
        wait("question", lambda: find("Allow all the time"), 40)
        time.sleep(3)

    shell(f"appops set {CHECKER} SYSTEM_ALERT_WINDOW allow")
    try:
        ask()
        tap("Allow all the time")
        wait("hint about the window of another app", lambda: any("covers this one" in node[0] for node in nodes()), 10)
        tap("Deny")
        wait("end of the question", lambda: not find("Allow all the time"), 10)
    finally:
        shell(f"am force-stop {CHECKER}; appops set {CHECKER} SYSTEM_ALERT_WINDOW default")
    ask_for_access("Allow all the time")
    keeps_access()


def start_error():
    """What the user reads when a start fails, and what the report of the diagnostics says about it."""
    def wireless(value, when):
        if value == "1" or not keeps_wireless():
            wait(f"wireless debugging {value} {when}", lambda: shell("settings get global adb_wifi_enabled").strip() == value, 10)

    def reason():
        return any(node[0].startswith("Can't connect to Wireless debugging") for node in nodes())

    stop()
    wireless("0", "while Tsuyu is stopped")
    with nothing_found():
        open_tab("Status", "Start")
        tap("Start")
        wireless("1", "during the search")
        # Without a start after the search nothing else would turn it off again.
        tap("Cancel")
        wireless("0", "after the search was canceled")
    with adb_refused():
        open_tab("Status", "Start")
        tap("Start")
        wait("reason of the failed start", reason, 90)
        tap("Diagnostics")
    tap_row("Show report")
    report = wait("report", lambda: next((node[0] for node in nodes() if "Tsuyu " + version().removesuffix("-tsuyu") in node[0]), None))
    if "START_FAILED" not in report:
        raise Failed(f"the report does not tell of the failed start: {report}")
    private = [word for word in ("AndroidWifi", "Tsuyu API check", CHECKER) if word in report]
    if private:
        raise Failed(f"the report names {private}")
    tap("Copy")
    # Out of the diagnostics. The screen of the start then starts anew, as after turning the device.
    shell("input keyevent KEYCODE_BACK; sleep 1; cmd uimode night yes; sleep 3; cmd uimode night no; sleep 3")
    if reason():
        raise Failed("the reason of the failed start comes back although it was closed")
    shell("input keyevent KEYCODE_BACK")
    start()


def without_local_network():
    """From Android 17 on a start on boot needs access to the local network. Who refused it stays in Tsuyu all the same,
    and a "no" to the device picker, which Android shows for a search without the access, is asked for once."""
    if int(shell("getprop ro.build.version.sdk")) < 37:
        return "not asked for on this Android"
    permission = f"{TSUYU} android.permission.ACCESS_LOCAL_NETWORK"

    def in_front(message):
        time.sleep(5)
        if TSUYU not in shell("dumpsys activity activities | grep topResumedActivity"):
            raise Failed(message)

    try:
        shell(f"pm revoke {permission}; pm set-permission-flags {permission} user-set user-fixed; am force-stop {TSUYU}")
        open_tsuyu()
        in_front("opening Tsuyu leads to the settings of Android after the access was refused for good")
        shell(f"pm clear-permission-flags {permission} user-set user-fixed; am force-stop {TSUYU}")
        open_tsuyu()
        wait("question about the local network", lambda: find("Allow"), 30)
        shell("input keyevent KEYCODE_BACK")
        in_front("Back at the question about the local network leads to the settings of Android")
        shell(f"pm set-permission-flags {permission} user-set user-fixed")
        stop()
        tap("Start")
        tap("Don't connect")
        in_front("the device picker of Android comes back after a no")
        tap("Cancel")
        # The next one, answered with this device, leads to it.
        tap("Start")
        device = wait("this device in the picker", lambda: next((node for node in nodes() if node[0].startswith("adb-")), None), 30)
        shell(f"input tap {device[1]} {device[2]}")
        wait_server("server after the device was picked")
    finally:
        shell(f"pm grant {permission}")


def pairing_guide_rotates():
    """The dialog of the pairing guide asks for the split screen, which builds the guide anew. That must neither start
    the search of the notification next to it nor, without access to the local network, end Tsuyu."""
    permission = f"{TSUYU} android.permission.ACCESS_LOCAL_NETWORK"
    denied = int(shell("getprop ro.build.version.sdk")) >= 37

    def searches():
        return "Searching for pairing service" in shell("dumpsys notification --noredact | grep -F android.title=")

    def refuse_picker():
        # Without the access Android 17 shows its own device picker for each search.
        if denied:
            time.sleep(3)
            tap_if_there("Don't connect")
            time.sleep(1)

    def rotate(to):
        pid = shell(f"pidof {TSUYU}")
        shell(f"settings put system accelerometer_rotation 0; settings put system user_rotation {to}; sleep 5")
        refuse_picker()
        if shell(f"pidof {TSUYU}") != pid:
            raise Failed("Tsuyu ended when the screen was turned")
        if "AdbPairingTutorialActivity" not in shell("dumpsys activity activities | grep topResumedActivity"):
            raise Failed("the pairing guide is gone after the screen was turned")
        if searches():
            raise Failed("the notification searches next to the dialog after the screen was turned")

    try:
        if denied:
            shell(f"pm revoke {permission}; pm set-permission-flags {permission} user-set user-fixed; am force-stop {TSUYU}")
        open_tsuyu()
        shell(f"su 0 am start -n {TSUYU}/moe.shizuku.manager.adb.AdbPairingTutorialActivity")
        refuse_picker()
        tap("Enter the pairing code in a dialog instead of a notification")
        refuse_picker()
        wait("end of the search by the notification", lambda: not searches(), 20)
        rotate(1)
        rotate(0)
    finally:
        shell(f"settings put system user_rotation 0; input keyevent KEYCODE_BACK; input keyevent KEYCODE_BACK; am force-stop {TSUYU}")
        if denied:
            shell(f"pm clear-permission-flags {permission} user-set user-fixed; pm grant {permission}")


def usb_setting():
    """With another default than "No data transfer" Android restarts adb when the screen locks, and the server dies."""
    def functions():
        return shell("dumpsys usb | grep screen_unlocked_functions")

    shell("svc usb setScreenUnlockedFunctions mtp")
    booted()
    if "MTP" not in functions().upper():
        return "not available here"
    if not server():
        start()
    open_settings()
    tap_row("Diagnostics")
    tap_row("Default USB configuration")
    tap("Change")
    wait("'No data transfer'", lambda: "MTP" not in functions().upper(), 30)
    # The change restarts adb as well. Tsuyu brings its server back.
    wait_server("server after the change")
    stays_up()
    shell("input keyevent KEYCODE_BACK")


def update_while_running():
    """The last release pairs and starts, then the update has to replace its server on its own.

    This finds the texts of the last release on the screen, so a renamed one fails here until the next release."""
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)
    adb("install", OLD, timeout=180, check=True)
    pair(last_release=True)
    tls_only()
    start()
    pid = server()
    # The running server starts the new one, so this works without a network. Not with Tsuyu on the screen: Android 17
    # opens such an app again after its update.
    shell("svc wifi disable; input keyevent KEYCODE_HOME")
    adb("install", "-r", NEW, timeout=180, check=True)
    new_server(pid, "new server after the update, without opening Tsuyu")
    open_tsuyu()
    wait("'running' after the update", lambda: find("Tsuyu is running"), 30)
    shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
    start_is_over()
    time.sleep(5)


def old_server_after_update():
    """Without the restart after an update the old server goes on, and Tsuyu says so."""
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)
    adb("install", OLD, timeout=180, check=True)
    old = version().removesuffix("-tsuyu")
    start_from_computer()
    open_settings()
    set_switch("Restart service after updates", False)
    pid = server()
    adb("install", "-r", NEW, timeout=180, check=True)
    time.sleep(3)
    open_tsuyu()
    wait("version of the old server", lambda: any(old in node[0] and "Start again to update" in node[0] for node in nodes()), 30)
    if server() != pid:
        raise Failed("the server was replaced although the switch is off")


ENDLESS = "/endless.apk"


@contextlib.contextmanager
def update_server():
    """Stands in for GitHub and offers NEW as version 99. Tsuyu trusts it because the emulator lets root add a
    certificate, in the view of the system that new processes get. Gives a function that offers another version. With
    the path ENDLESS its download never ends, and the event that the function returns tells when it was asked for.
    Notes are the release notes of the installed version."""
    host = "api.github.com"
    apk = Path(NEW).read_bytes()
    answers = {"/update.apk": apk}
    asked = threading.Event()

    installed = version()

    def offer(version, path="/update.apk", notes=None):
        # The first one is another app, which must not be taken for the update.
        release = {"tag_name": f"v{version}-tsuyu", "prerelease": False, "body": f"Notes of {version}", "assets": [
            {"name": name, "browser_download_url": f"https://{host}{path}", "digest": "sha256:" + hashlib.sha256(apk).hexdigest()}
            for name, path in (("checker.apk", "/missing"), (f"shizuku-v{version}-tsuyu.apk", path))]}
        own = [{"tag_name": f"v{installed}", "prerelease": False, "body": notes, "assets": []}] if notes else []
        answers["/repos/HyperCriSiS/Tsuyu/releases"] = json.dumps([release] + own).encode()
        return asked

    offer("99.0.0")

    class Answer(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == ENDLESS:
                asked.set()
                time.sleep(300)
                return
            body = answers.get(self.path)
            self.send_response(200 if body else 404)
            self.send_header("Content-Length", str(len(body or b"")))
            self.end_headers()
            self.wfile.write(body or b"")

        def log_message(self, *_):
            pass

    with tempfile.TemporaryDirectory() as folder:
        cert, key = Path(folder, "cert.pem"), Path(folder, "key.pem")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", f"/CN={host}",
                        "-addext", f"subjectAltName=DNS:{host}", "-out", cert, "-keyout", key], check=True, capture_output=True)
        name = subprocess.run(["openssl", "x509", "-subject_hash_old", "-noout", "-in", cert], check=True, capture_output=True,
                              text=True).stdout.strip()
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        adb("push", str(cert), "/data/local/tmp/cert.pem", check=True)
    def each_view(command):
        """In what the zygotes, and with them all new apps, see of the files."""
        shell(f"for zygote in $(pidof zygote64 zygote); do su 0 nsenter --mount=/proc/$zygote/ns/mnt -- {command}; done", check=True)

    # Before Android 14 only the second one.
    store = shell("ls -d /apex/com.android.conscrypt/cacerts /system/etc/security/cacerts 2>/dev/null").split()[0]
    copy = "/data/local/tmp/cacerts"
    shell(f"su 0 rm -rf {copy}; su 0 cp -r {store} {copy}; su 0 cp /data/local/tmp/cert.pem {copy}/{name}.0; su 0 chmod 755 {copy}; "
          f"su 0 sh -c 'chmod 644 {copy}/*'; su 0 chcon -R u:object_r:system_security_cacerts_file:s0 {copy}", check=True)
    each_view(f"mount --bind {copy} {store}")
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Answer)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", "tcp:8443", f"tcp:{server.server_port}", check=True)
    uid = shell(f"pm list packages -U {TSUYU}").split("uid:")[1].split()[0]
    redirect = f"OUTPUT -p tcp --dport 443 -m owner --uid-owner {uid} -j REDIRECT --to-ports 8443"
    shell(f"su 0 iptables -t nat -I {redirect}", check=True)
    # From Android 17 on a certificate has to be in the public logs. Older versions do not know the name.
    logged = f"DEFAULT_ENABLE_CERTIFICATE_TRANSPARENCY {TSUYU}"
    shell(f"am compat disable {logged}")
    try:
        yield offer
    finally:
        shell(f"su 0 iptables -t nat -D {redirect}; am compat reset {logged}")
        adb("reverse", "--remove", "tcp:8443")
        each_view(f"umount {store}")
        server.shutdown()


def advanced_protection():
    """Android's installer refuses updates under Advanced Protection. The running server still installs them."""
    def installed():
        return re.search(r"lastUpdateTime=(.*)", shell(f"dumpsys package {TSUYU}"))[1].strip()

    def check_for_update():
        # Otherwise the diagnostics stay in front.
        shell(f"am force-stop {TSUYU}")
        open_tsuyu()
        tap("More options")
        tap("About")
        tap("Check for updates")
        tap("Update")

    if "set-protection-enabled" not in shell("cmd advanced_protection help"):
        print("  no Advanced Protection before Android 16")
        return
    shell("cmd advanced_protection set-protection-enabled true")
    try:
        with update_server():
            before = installed()
            check_for_update()
            wait("update by the server", lambda: installed() != before, 90)
            wait("'running' after the update", lambda: find("Tsuyu is running"), 60)

            open_settings()
            tap_row("Diagnostics")
            wait("Advanced Protection in the diagnostics", lambda: find("Advanced Protection"), 20)
            if find("Blocks updates while Tsuyu is not running."):
                raise Failed("the diagnostics warn although the server can install updates")
            shell(f"am force-stop {TSUYU}")
            stop()
            open_settings()
            tap_row("Diagnostics")
            wait("warning about Advanced Protection", lambda: find("Blocks updates while Tsuyu is not running."), 20)
            before = installed()
            check_for_update()
            # The switch for unknown apps would be locked, so Tsuyu must not lead there.
            time.sleep(8)
            if TSUYU not in shell("dumpsys activity activities | grep topResumedActivity"):
                raise Failed("Tsuyu opened a settings page that Advanced Protection locks")
            if installed() != before:
                raise Failed("the update was installed without the server")
            # It stays open and would cover the home screen.
            tap_if_there("Close")
    finally:
        shell("cmd advanced_protection set-protection-enabled false")
    start()


def update_itself():
    """Check for updates downloads one, and the running server installs it without a question of Android."""
    def installed():
        return re.search(r"lastUpdateTime=(.*)", shell(f"dumpsys package {TSUYU}"))[1].strip()

    global whats_new_shown
    pid = server()
    before = installed()
    with update_server() as offer:
        shell(f"am force-stop {TSUYU}")
        # As if an older version had been here: it has not seen the release notes of this one.
        shell(f"su 0 sed -i /whats_new_/d $(su 0 grep -l whats_new_ -r /data/user_de/0/{TSUYU}/shared_prefs /data/user/0/{TSUYU}/shared_prefs)", check=True)
        open_tab("Status", "Tsuyu is running")
        # The hint about it stays until it is answered. It must not lie over the tabs.
        wait("hint about the update", lambda: find("An update is available"), 30)
        tap("Settings")
        wait("settings after a tap on their tab", lambda: find("Start on boot"), 10)
        if installed() != before:
            raise Failed("a tap on a tab installed the update")
        tap("More options")
        tap("About")
        whats_new_shown = False
        offer("99.0.0", notes="Notes")
        tap("Check for updates")
        wait("release notes before the update", lambda: find("What's new in 99.0.0") and find("Notes of 99.0.0"), 20)
        tap("Cancel")
        time.sleep(5)
        if installed() != before:
            raise Failed("a canceled update was installed")
        tap("Check for updates")
        tap("Update")
        wait("installed update", lambda: installed() != before, 90)
        # The app was open, so it opens again, once, and shows the release notes.
        wait("release notes after the update", lambda: nodes() and whats_new_shown, 30)
        wait("'running' after the update", lambda: find("Tsuyu is running"), 60)
        screens = shell("dumpsys activity activities | grep -cE '^ *\\* Hist .*" + TSUYU + "'").strip()
        if screens != "1":
            raise Failed(f"{screens} screens of Tsuyu after the update")
        shell(f"am force-stop {TSUYU}")
        whats_new_shown = False
        open_tab("Status", "Tsuyu is running")
        if whats_new_shown:
            raise Failed("the release notes came back after they were closed")
        # The notification opens the home screen with a secret, which offers the update. Other apps do not know it.
        # The flags are those of the notification: a new task, and the screen that is open already.
        request = f"am start -f 0x30000000 -n {TSUYU}/moe.shizuku.manager.MainActivity --es update"
        before = installed()
        shell(f"{request} wrong")
        time.sleep(15)
        if installed() != before or find("Update"):
            raise Failed("every app can start an update")
        shell(f"{request} {request_secret()}")
        tap("Update")
        wait("update from the notification", lambda: installed() != before, 90)
        wait("'running' after that update", lambda: find("Tsuyu is running"), 60)

        # The search in the background. The first one of a new plan comes at once.
        open_settings()
        set_switch("Search in the background", True)
        wait("notification about the update", lambda: "Tsuyu 99.0.0" in
             shell("dumpsys notification --noredact | grep -F android.title="), 60)
        set_switch("Install updates automatically", True)
        # Each version is offered once.
        set_switch("Search in the background", False)
        offer("100.0.0")
        before = installed()
        # Not looked at afterwards: the update ends the app at once.
        tap_row("Search in the background")
        wait("update installed in the background", lambda: installed() != before, 90)
        # The app was open here as well.
        wait("'running' after the update in the background", lambda: find("Tsuyu is running"), 60)
        # Tsuyu ends in the middle of the next one. There is no second try, but the user hears of the version.
        # A known version while the settings open: the hint about a new one would lie over them.
        offer("99.0.0")
        open_settings()
        set_switch("Search in the background", False)
        asked = offer("101.0.0", ENDLESS)
        tap_row("Search in the background")
        wait("the download of an update", asked.is_set, 60)
        shell(f"am force-stop {TSUYU}")
        open_tsuyu()
        # WorkManager waits half a minute before it repeats what was cut off.
        wait("notification about the update that was cut off", lambda: "Tsuyu 101.0.0" in
             shell("dumpsys notification --noredact | grep -F android.title="), 120)
    open_settings()
    set_switch("Install updates automatically", False)
    set_switch("Search in the background", False)
    if server() != pid:
        raise Failed("the server did not survive an update to the same version")


def search_fails():
    """The search for updates when Tsuyu opens was not asked for, so it does not complain. The one by hand does."""
    uid = shell(f"pm list packages -U {TSUYU}").split("uid:")[1].split()[0]
    refuse = f"OUTPUT -p tcp --dport 443 -m owner --uid-owner {uid} -j REJECT"
    shell(f"su 0 iptables -I {refuse}; su 0 ip6tables -I {refuse}", check=True)

    def complains():
        return "Unable to check for updates" in shell("dumpsys notification")

    try:
        shell(f"am force-stop {TSUYU}")
        open_tsuyu()
        for _ in range(12):
            if complains():
                raise Failed("Tsuyu complains about a search that nobody asked for")
            time.sleep(0.5)
        tap("More options")
        tap("About")
        tap("Check for updates")
        wait("message about the failed search", complains, 10, 0.3)
    finally:
        shell(f"su 0 iptables -D {refuse}; su 0 ip6tables -D {refuse}")
    shell("input keyevent KEYCODE_BACK")


def update_keeps_access():
    """What the user chose in the last release: which apps have access, with which limits, and the settings."""
    adb("uninstall", TSUYU)
    adb("install", OLD, timeout=180, check=True)
    # What "Start on boot" asks for. Older versions of Android do not know all of it.
    for permission in "POST_NOTIFICATIONS", "ACCESS_LOCAL_NETWORK":
        shell(f"pm grant {TSUYU} android.permission.{permission}")
    shell(f"dumpsys deviceidle whitelist +{TSUYU}")
    start_from_computer()
    install_checker()
    ask_for_access("Allow all the time")
    open_tab("Status", "Tsuyu is running")
    tap("Tsuyu API check")
    set_switch("Shell commands", False)
    set_switch("User service", False)
    tap("OK")
    wait("the limit in the list of apps", lambda: find("Allowed · 9 of 11 permissions"))
    open_settings()
    # A receiver that has to stay on, a service that has to run again, and a plain setting.
    chosen = "Start on boot", "Watchdog", "Show app search"
    for title in chosen:
        set_switch(title, True)

    adb("install", "-r", NEW, timeout=180, check=True)
    # Without opening Tsuyu, which would start it as well.
    wait("the watchdog after the update", lambda: "WatchdogService" in shell(f"dumpsys activity services {TSUYU}"), 60)
    if server():
        shell(f"kill -9 {server()}")
    start_from_computer()
    keeps_access()
    push_rish()
    if "uid=2000" in rish("id"):
        raise Failed("the app may run shell commands again after the update")
    open_settings()
    for title in chosen:
        if not switch_near(title)[3]:
            raise Failed(f"'{title}' is off after the update")


def update_open_app():
    """The server must not call Tsuyu while Android updates it: the two starts get in each other's way.

    It takes a server that started while Tsuyu was open: the end of Tsuyu is the first it hears of it. Under load,
    because on an idle device the call is often over before it does harm."""
    def lost_calls():
        return shell("logcat -d -s Service:E").count(f"provider is null {TSUYU}")

    shell("for i in 1 2 3 4 5 6; do timeout 300 sh -c 'while :; do :; done' >/dev/null 2>&1 & done")
    for _ in range(4):
        open_tsuyu()
        start_from_computer()
        wait("'running'", lambda: find("Tsuyu is running"), 90)
        pid = server()
        before = lost_calls()
        adb("install", "-r", NEW, timeout=180, check=True)
        time.sleep(5)
        if lost_calls() > before:
            raise Failed("the server called Tsuyu in the middle of its update")
        if server() != pid:
            raise Failed("the server did not survive an update to the same version")
    shell("pkill -f 'while :; do'")
    open_tsuyu()
    wait("'running' after the update", lambda: find("Tsuyu is running"), 30)


def watchdog():
    open_settings()
    set_switch("Watchdog", True)
    # Opened from the app info of Android, the settings are there before the service of the watchdog is.
    shell(f"am force-stop {TSUYU}; su 0 am start -W -n {TSUYU}/moe.shizuku.manager.settings.SettingsActivity")
    on = switch_near("Watchdog")[3]
    open_settings()
    if not (on and switch_near("Watchdog")[3]):
        raise Failed("opening the settings turned the watchdog off")
    # Ten seconds after it starts it looks for a missing server once. This is about what comes later.
    time.sleep(15)
    pid = server()
    shell(f"kill -9 {pid}")
    new_server(pid, "server restarted by the watchdog")
    keeps_access()
    # Canceled, such a start must not leave its reason to the next server, which comes from elsewhere.
    shell("svc wifi disable; sleep 3")
    try:
        shell(f"kill -9 {server()}")
        wait("start waiting for Wi-Fi", lambda: "Waiting for Wi-Fi" in shell("dumpsys notification --noredact"), 30)
        shell(f"su 0 am broadcast -n {TSUYU}/moe.shizuku.manager.receiver.NotifCancelReceiver")
        time.sleep(2)
        start_from_computer()
    finally:
        shell("svc wifi enable")
    open_tab("Status", "Tsuyu is running")
    if any(node[0].startswith("Restarted by the watchdog") for node in nodes()):
        raise Failed("the reason of a canceled start is shown for a server from a computer")


def watchdog_pauses():
    """A server that ends right after each start would be started forever, with a notification each time."""
    for _ in range(2):
        pid = server()
        shell(f"kill -9 {pid}")
        new_server(pid, "server restarted by the watchdog")
        # Tsuyu has to know the server before it ends again.
        time.sleep(5)
    shell(f"kill -9 {server()}")
    time.sleep(45)
    if server():
        raise Failed("the watchdog goes on although the server ended three times in a row")
    if "watchdog paused" not in shell("dumpsys notification --noredact"):
        raise Failed("nothing tells that the watchdog paused")
    # The pause ends by itself. The alarm for it is 15 minutes away, so its work is asked for right now.
    if "ACTION_RETRY" not in shell(f"dumpsys alarm | grep -A 12 {TSUYU}"):
        raise Failed("no alarm ends the pause")
    shell(f"su 0 am startservice -n {TSUYU}/moe.shizuku.manager.service.WatchdogService -a ACTION_RETRY")
    pid = wait_server("server after the pause", 90)
    time.sleep(5)
    shell(f"kill -9 {pid}")
    time.sleep(30)
    if server():
        raise Failed("the watchdog does not pause again after a server that ended quickly once more")
    # A stop on purpose holds, so nothing may promise or make another try.
    allow_intents()("Stop")
    time.sleep(3)
    if "watchdog paused" in shell("dumpsys notification --noredact"):
        raise Failed("a stop during the pause does not end it")
    start_from_computer()
    time.sleep(5)
    pid = server()
    shell(f"kill -9 {pid}")
    new_server(pid, "server restarted by the watchdog after a start by the user")
    # Tsuyu has to know this one, or the start of the watchdog counts for the next.
    time.sleep(5)
    # Such a start over a running server is no crash, and the watchdog must not start one more over it.
    start_from_computer()
    pid = server()
    time.sleep(10)
    if server() != pid:
        raise Failed("the watchdog replaced the server that was started from a computer")
    open_tab("Status", "Tsuyu API check")
    if any("Restarted by the watchdog" in node[0] for node in nodes()):
        raise Failed("a start from a computer counts as one by the watchdog")


def wifi_without_internet():
    """Next to mobile data such a Wi-Fi is never the default network, but wireless debugging works over it. The start
    has to use one that is there, and one that comes while it waits, as after a boot."""
    def internet(allowed):
        for tool in "iptables", "ip6tables":
            for port in "tcp --dport 80", "tcp --dport 443", "tcp --dport 853", "udp --dport 53":
                shell(f"su 0 {tool} -{'D' if allowed else 'I'} OUTPUT -o wlan0 -p {port} -j DROP")

    def connect():
        shell("svc wifi enable")

        def second_network():
            networks = shell("dumpsys connectivity")
            default = re.search(r"Active default network: (\d+)", networks)
            agents = dict(re.findall(r"NetworkAgentInfo\{network\{(\d+)\}.*?ni\{(\w+)", networks))
            return default and agents.get(default[1]) == "MOBILE" and "WIFI" in agents.values()
        wait("Wi-Fi next to mobile data as the default network", second_network, 60, 2)

    def crash():
        pid = server()
        shell(f"kill -9 {pid}")
        return pid

    internet(False)
    try:
        shell("svc wifi disable; sleep 3")
        connect()
        new_server(crash(), "server restarted over a Wi-Fi without internet", 60)
        shell("svc wifi disable; sleep 3")
        pid = crash()
        wait("start waiting for Wi-Fi", lambda: "Waiting for Wi-Fi" in shell("dumpsys notification --noredact"), 30)
        connect()
        new_server(pid, "server started over a Wi-Fi without internet that came later", 60)
    finally:
        internet(True)
        shell("svc wifi disable; sleep 3; svc wifi enable; cmd wifi connect-network AndroidWifi open")
    start_from_computer()
    time.sleep(5)


def other_ways():
    """The ways into Tsuyu that no other step takes."""
    def asks_for_code():
        return "Pairing service found" in shell("dumpsys notification --noredact | grep -F android.title=")

    stop()
    # Without notifications the guide only asks for them. Allowed meanwhile, it has to search, also if it starts anew then,
    # as after turning the device.
    permission = f"{TSUYU} android.permission.POST_NOTIFICATIONS"
    shell(f"pm revoke {permission}; pm set-permission-flags {permission} user-set user-fixed")
    open_tab("Status", "Tsuyu is not running")
    tap_row("Pair")
    wait("question of the guide for notifications", lambda: find("Notification settings"), 20)
    shell(f"input keyevent KEYCODE_HOME; pm clear-permission-flags {permission} user-set user-fixed; pm grant {permission}; "
          "cmd uimode night yes; sleep 2")
    open_tsuyu()
    time.sleep(3)
    open_wireless_debugging()
    pairing_code()
    wait("notification that asks for the pairing code", asks_for_code)
    # Back in the guide after another such change. Android closes the window with the code once it is not in front any more,
    # so the search goes on, and finds the next window.
    shell("cmd uimode night no; sleep 2")
    open_tsuyu()
    wait("end of the question for a code that is gone", lambda: not asks_for_code(), 20)
    open_wireless_debugging()
    pairing_code()
    wait("notification that asks for the next code", asks_for_code)
    # Stopped with this window open, the settings leave Android waiting for the code, and the next one ends its system server.
    shell("input keyevent KEYCODE_BACK; sleep 2")
    shell(f"am force-stop com.android.settings; am force-stop {TSUYU}")

    # The dialog for the split screen. On a screen as high as two, both halves show all they have.
    open_settings()
    set_switch("Legacy pairing", True)
    paired = logged("PAIRED")
    open_tab("Status", "Tsuyu is not running")
    task = re.search(rf"Task\{{\S+ #(\d+) type=standard A=\d+:{re.escape(TSUYU)}", shell("dumpsys activity activities"))[1]
    open_wireless_debugging()
    shell("wm size 1080x4800")
    try:
        shell(f"sleep 2; dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage {task} 0; sleep 3")

        def focus(y):
            """Only the half with the focus can be read. A tap on its title bar, away from the buttons, gives it."""
            shell(f"sleep 2; input tap 540 {y}; sleep 1")
        upper, lower = 200, 2490
        focus(upper)
        tap("Pair")
        focus(lower)
        code = pairing_code()
        focus(upper)
        tap("Pairing code")
        shell(f"input text {code}")
        tap("OK")
        wait("end of the pairing in the dialog", lambda: find("Tsuyu is not running") and not find("Pair with device"), 20)
        if logged("PAIRED") == paired:
            raise Failed("the log says nothing about pairing in the dialog")
    finally:
        shell("wm size reset; am force-stop com.android.settings")
    open_settings()
    set_switch("Legacy pairing", False)
    start()

    # The tile of the quick settings and the shortcuts of the launcher.
    def shortcut(action):
        target = re.search(rf"act=(\S*{action}) .*?cmp=({re.escape(TSUYU)}/\S+)", shell("dumpsys shortcut"))
        return f"su 0 am start -a {target[1]} -n {target[2]}"

    service = f"{TSUYU}/moe.shizuku.manager.service.StateTileService"
    shell(f"cmd statusbar add-tile {service}")
    # Android passes a tap on only while the panel is open.
    tile = f"cmd statusbar expand-settings; sleep 3; cmd statusbar click-tile {service}; sleep 1; cmd statusbar collapse"
    for way, off, on in ("tile", tile, tile), ("shortcut", shortcut("shortcut.STOP"), shortcut("shortcut.START")):
        shell(off)
        wait(f"end of the server with the {way}", lambda: not server(), 30)
        shell(on)
        # Right behind the last search Android still knows the port from before. That must not cost a second attempt.
        wait_server(f"server started with the {way} right after a stop", 20)
        time.sleep(3)
    # In a process that has just started, which gets the service only a moment later.
    shell(f"am force-stop {TSUYU}; {shortcut('MAIN')}")
    wait("app in the list behind the shortcut", lambda: find("Tsuyu API check"), 30)


def hanging_server():
    """A server that does not answer must not freeze Tsuyu, least of all "Stop", and the watchdog replaces it."""
    def responds():
        # Android gives an app five seconds to take a tap. This one hits nothing.
        shell("input tap 540 200; sleep 7")
        check_crashes()

    # The step before may have scrolled the settings.
    shell(f"am force-stop {TSUYU}")
    open_tab("Status", "Tsuyu API check")
    pid = server()
    shell(f"kill -STOP {pid}")
    try:
        switch = switch_near("Tsuyu API check")
        shell(f"input tap {switch[1]} {switch[2]}")
        responds()
        shell("cmd uimode night yes; sleep 2; cmd uimode night no; sleep 2")
        responds()
        tap("Apps: More options")
        tap("Pause active")
        responds()
        # A setting that the server has to know as well. In this process, a new one would not get to know of the server.
        open_tab("Settings", "Start on boot")
        tap_row("Usage indicator")
        responds()
        open_tab("Status", "Tsuyu API check")
        tap("Stop")
        tap("OK")
        responds()
    finally:
        shell(f"kill -CONT {pid}")
    wait("end of the server once it answers", lambda: not server(), 30)
    start()
    open_tab("Status", "Tsuyu API check")
    set_switch("Tsuyu API check", True)

    open_settings()
    set_switch("Check that Tsuyu responds", True)
    set_switch("Usage indicator", False)
    shell("input keyevent KEYCODE_HOME")
    pid = server()
    shell(f"kill -STOP {pid}")
    begin = time.monotonic()
    # Two checks in a row have to fail, five minutes apart.
    new_server(pid, "new server in place of the one that hangs", 780)
    took = time.monotonic() - begin
    start_is_over()
    return f"after {took:.0f} s"


# In the order of the screen.
SWITCHES = [
    "Restart service after updates", "Disable adb authorization timeout", "Usage indicator", "Pure black",
    "Use system colors", "Show apps list while stopped", "Show app search", "Keep a log",
    "Record system services per app", "Announce state changes", "Legacy pairing",
]


def choose(title, option):
    tap_row(title)
    tap(option)
    wait(f"'{title}' showing '{option}'", lambda: any(node[0] == option for node in scroll_to(title)[1]), 20)


def settings():
    """Every plain setting: changes, survives the end of the app, and changes back."""
    before = {}
    open_settings()
    for title in SWITCHES:
        before[title] = switch_near(title)[3]
        set_switch(title, not before[title])
    open_settings()
    for title in SWITCHES:
        if switch_near(title)[3] == before[title]:
            raise Failed(f"'{title}' was not kept")
        set_switch(title, before[title])
    open_settings()
    choose("Light or dark", "Always dark")
    choose("Gold style", "Rich")
    open_settings()
    choose("Light or dark", "Follow system")
    if not any(node[0] == "Rich" for node in scroll_to("Gold style")[1]):
        raise Failed("the gold style was not kept")
    tap_row("Diagnostics")
    wait("state of the server in the diagnostics", lambda: any(node[0].startswith("Running over") for node in nodes()))
    shell("input keyevent KEYCODE_BACK")


def restart():
    open_tab("Status", "Restart")
    pid = server()
    tap("Restart")
    new_server(pid, "new server after Restart")


def stop():
    open_tab("Status", "Stop")
    tap("Stop")
    tap_if_there("OK")
    wait("end of the server", lambda: not server(), 30)


def wireless_modes():
    """What Tsuyu leaves of wireless debugging after a start."""
    def expect(mode, value):
        restart()
        if value == "1":
            # It is on during the start anyway. Tsuyu decides up to 20 seconds later.
            time.sleep(30)
        wait(f"wireless debugging {value} after a start with '{mode}'",
             lambda: shell("settings get global adb_wifi_enabled").strip() == value, 40, 2)

    title = "Keep wireless debugging on"
    open_settings()
    tap_row(title)
    tap("Only on trusted Wi-Fi")
    network = "AndroidWifi (connected)"
    if not wait("connected network", lambda: find(network))[3]:
        tap(network)
    tap("OK")
    expect("Only on trusted Wi-Fi", "1")
    open_settings()
    tap_row(title)
    tap("Off")
    # Android 18 on: start on boot needs it, so this comes with a warning.
    tap_if_there("OK")
    expect("Off", "0")
    open_settings()
    tap_row(title)
    tap("Always")
    shell("settings put global adb_wifi_enabled 1")
    expect("Always", "1")


def trusted_wifi_asleep():
    """The server follows the network, so this also works while Android has ended the app."""
    def choose(network, trusted):
        open_settings()
        tap_row("Trusted networks")
        wait(network, lambda: find(network))
        if bool(find(network)[3]) != trusted:
            tap(network)

    def join_again(what, value):
        shell("input keyevent KEYCODE_HOME; sleep 2")
        wait("end of the app", lambda: not shell(f"am kill {TSUYU}; sleep 1; pidof {TSUYU}").strip(), 60, 2)
        shell("svc wifi disable; sleep 4")
        if shell(f"pidof {TSUYU}").strip():
            raise Failed("the app came back before the network did")
        shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
        wait("app woken by the server", lambda: shell(f"pidof {TSUYU}").strip(), 60, 1)
        wait(f"wireless debugging {value} {what}", lambda: shell("settings get global adb_wifi_enabled").strip() == value, 30, 2)

    open_settings()
    tap_row("Keep wireless debugging on")
    tap("Only on trusted Wi-Fi")
    network = "AndroidWifi (connected)"
    if not wait("connected network", lambda: find(network))[3]:
        tap(network)
    tap("OK")
    shell("settings put global adb_wifi_enabled 1; sleep 2")
    join_again("back on the trusted network", "1")
    # Saved, but out of reach.
    shell("cmd wifi connect-network Elsewhere open; sleep 5; cmd wifi connect-network AndroidWifi open; sleep 5")
    choose("Elsewhere", True)
    tap(network)
    tap("OK")
    # The dialog asks before it goes off on the network the device is on.
    tap_if_there("OK")
    shell("sleep 3; settings put global adb_wifi_enabled 1; sleep 2")
    join_again("on another network", "0")
    server() or wait("server", server)
    open_settings()
    tap_row("Keep wireless debugging on")
    tap("Always")


def idle_stop():
    """The shortest time there is, so this takes a quarter of an hour."""
    open_settings()
    tap_row("Stop when no app uses Tsuyu")
    tap("After 15 minutes")
    shell(f"am force-stop {CHECKER}; input keyevent KEYCODE_HOME")
    pid = server()
    begin = time.monotonic()
    wait("end of the idle server", lambda: server() != pid, 22 * 60, 10)
    if time.monotonic() - begin < 14 * 60:
        raise Failed("the server ended too early")
    if server():
        raise Failed("the idle server was started again")
    open_settings()
    tap_row("Stop when no app uses Tsuyu")
    tap("Off")
    start()


def start_on_app():
    open_settings()
    set_switch("Start when a chosen app opens", True)
    tap_row("Apps that start Tsuyu")
    tap("Tsuyu API check")
    tap("OK")
    stop()
    shell("input keyevent KEYCODE_HOME")
    time.sleep(5)
    if server():
        raise Failed("the server is back before the app was opened")
    shell(f"am start -n {CHECKER}/.CheckActivity")
    wait_server("server after the chosen app opened")
    open_settings()
    set_switch("Start when a chosen app opens", False)


def reminder():
    open_settings()
    if switch_near("Start on boot")[3]:
        set_switch("Start on boot", False)
    set_switch("Remind me to start after reboot", True)
    restart_device()
    wait("reminder after the reboot", lambda: "Tsuyu is not running" in
         shell("dumpsys notification --noredact | grep -F android.title="), 120, 3)
    if server():
        raise Failed("the server runs although start on boot is off")


def hidden_version():
    """Hiding builds a copy with another package name, which has to install and run."""
    folder = "/sdcard/Documents/TsuyuHidden"
    shell(f"rm -rf {folder}; mkdir -p {folder}")
    open_tab("Tools", "Hide Tsuyu from other apps")
    tap("Hide Tsuyu from other apps")
    tap_row("Hide")
    # The dialog has the title of its button, which comes last.
    button = wait("'Choose folder'", lambda: [node for node in nodes() if node[0] == "Choose folder"])[-1]
    shell(f"input tap {button[1]} {button[2]}")
    pick_folder("TsuyuHidden")
    wait("hidden copy", lambda: ".apk" in shell(f"ls {folder}"), 120, 3)
    wait("question about the uninstall", lambda: find("Uninstall required"), 60)
    shell("cmd uimode night yes")
    time.sleep(3)
    still_asks = find("Uninstall required")
    shell("cmd uimode night no")
    if not still_asks:
        raise Failed("the question about the uninstall went away with the light screen")
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)
    shell(f"cp {folder}/*.apk /data/local/tmp/hidden.apk; pm install /data/local/tmp/hidden.apk", timeout=180, check=True)
    package = re.search(rf"package:({re.escape(TSUYU)}\.\S+|(?!{re.escape(TSUYU)}$)\S*shizuku\.privileged\S*)", shell("pm list packages"))
    if not package:
        raise Failed("the hidden copy is not installed")
    wait("shortcuts of the hidden copy that open itself", lambda: set(re.findall(
        r"cmp=([\w.]+)/moe\.shizuku\.manager\.", shell("dumpsys shortcut"))) == {package[1]}, 20)
    # Android gives a permission to another package only after a reboot, which the app asks for.
    restart_device()
    path = re.search(r"package:(.*)/base\.apk", shell(f"pm path {package[1]}"))[1]
    shell(f"{path}/lib/*/libshizuku.so", check=True)
    wait_server("server of the hidden copy", 30)
    shell(f"am start -W -n {package[1]}/moe.shizuku.manager.MainActivity")
    wait("home screen of the hidden copy", lambda: any(node[0].endswith("is running") for node in nodes()), 30)
    adb("uninstall", package[1], check=True)
    wait("end of the hidden server", lambda: not server(), 30, 2)


def work_profile():
    created = shell("pm create-user --profileOf 0 --managed Work", timeout=120)
    found = re.search(r"created user id (\d+)", created)
    if not found:
        raise Failed(f"no work profile: {created}")
    user = found[1]
    try:
        shell(f"am start-user -w {user}; pm install-existing --user {user} {CHECKER}", timeout=120)
        ask_for_access("Allow all the time", user)
        shell(f"am force-stop {TSUYU}")
        open_tab("Status", "Tsuyu is running")
        # Only the switches, which carry the name of the app like the rows do.
        wait("the app twice in the list", lambda: sum(node[0].startswith("Tsuyu API check") and node[3] is not None
                                                      for node in nodes()) == 2, 30)
        give_target(user)
        if not (has_access(user) and has_access()):
            raise Failed("the app has no access in one of the profiles")
        # The call that gave it the binder is over, so the one in the profile is an app in the background like any other.
        if re.search(rf"{CHECKER}/u{user}a\d+ \(ext-provider\)", shell("dumpsys activity processes")):
            raise Failed("Android still counts the call of the server to the app in the profile")
        services = lambda: len(shell(f"pidof {CHECKER}:plain").split())
        wait("a user service in each profile", lambda: services() == 2, 10)
        open_tab("Status", "Tsuyu is running")
        set_switch("Tsuyu API check", False)
        wait("end of the user service in the profile without access", lambda: services() < 2, 10)
        time.sleep(3)
        if services() != 1:
            raise Failed("the user service in the profile with access ended too")
        set_switch("Tsuyu API check", True)
        # Gone from the profile only and installed again, the app has the same UID, but it is a new one.
        shell(f"pm uninstall --user {user} {CHECKER}; am force-stop {TSUYU}", check=True)
        open_tab("Status", "Tsuyu is running")
        time.sleep(3)
        shell(f"pm install-existing --user {user} {CHECKER}", check=True)
        # Nor does a new server know it. With an entry it would pass for the old one, which has its limits already.
        shell(f"kill -9 {server()}")
        start_from_computer()
        open_tab("Status", "Tsuyu is running")
        if re.search(rf'"uid":{user}\d{{5}}\b', shell(f"cat {CONFIG}")):
            raise Failed("the server has an entry for an app that is new in the profile")
        # Both ask, each for itself. The second one waits until the first one has its answer.
        set_switch("Tsuyu API check", False)
        wait("the request from the profile", lambda: "Asking" in run_checker(user), 30)
        wait("the request of the other one", lambda: "Asking" in run_checker(), 30)
        tap("Allow all the time")
        tap("Deny")
        wait("access of the first one only", lambda: stored_access(int(user)) and not stored_access(), 10)
        wait("the answer for the second one", lambda: "answer to request 1: no" in shell("logcat -d -v raw -s TsuyuApiCheck"), 10)
        open_tab("Status", "Tsuyu is running")
        set_switch("Tsuyu API check", True)
        give_target(user)
        run_checker(user, "--ez daemon true")
        left = shell(f"pidof {CHECKER}:daemon").strip()
        if not (left and stored_access(int(user))):
            raise Failed("no user service and no access to end with the profile")
    finally:
        shell(f"pm remove-user {user}", timeout=120)
    # Tsuyu makes the server look when it starts.
    shell(f"am force-stop {TSUYU}")
    open_tab("Status", "Tsuyu is running")
    wait("end of the user service with its profile", lambda: not shell(f"ps -o PID= -p {left}").strip(), 20)
    wait("end of the stored access with its profile", lambda: not stored_access(int(user)), 20)


def language_in_android():
    """Another language for Tsuyu in the settings of Android shows at once, not only after a restart of the app."""
    if int(shell("getprop ro.build.version.sdk")) < 33:
        return "skipped, Android has no language per app"
    open_tab("Status", "Tsuyu is running")
    process = shell(f"pidof {TSUYU}").strip()
    try:
        for tag, text in ("de-DE", "Tsuyu l\u00e4uft"), ("fr-FR", "Tsuyu est"), ("en-US", "Tsuyu is running"):
            shell(f"cmd locale set-app-locales {TSUYU} --user 0 --locales {tag}")
            wait(f"Tsuyu in {tag}", lambda: any(node[0].startswith(text) for node in nodes()), 15)
        if shell(f"pidof {TSUYU}").strip() != process:
            raise Failed("Tsuyu started anew, so this shows nothing")
    finally:
        shell(f"cmd locale set-app-locales {TSUYU} --user 0")


def language_of_notifications():
    """The language chosen in Tsuyu counts for its notifications too, also for one that is there already."""
    def shown(text):
        return text in shell("dumpsys notification --noredact")

    def open_in_german():
        shell(f"am force-stop {TSUYU}")
        open_tab("Einstellungen", "Beim Booten starten")

    def choose(row, language):
        def list_open():
            """A tap while the page still moves only stops it."""
            if not find("Settings" if row == "Language" else "Einstellungen"):
                return True
            # The heading of the group is the same word.
            _, x, y, _ = [node for node in scroll_to(row)[1] if node[0] == row][-1]
            shell(f"input tap {x} {y}; sleep 2")

        wait("list of the languages", list_open, 30)
        # The list opens at the current language, so go to its top.
        shell(f"input swipe 540 600 540 2000 200; input swipe 540 600 540 2000 200; sleep 1")
        # Each entry has its own name first, and then the one in the current language.
        entry = wait(language, lambda: next((node for node in nodes() if re.split(r"\W*\n", node[0].strip("\u200e\u200f"))[0] == language), None), 10)
        shell(f"input tap {entry[1]} {entry[2]}")

    # Without it the switch asks for it first.
    shell(f"cmd deviceidle whitelist +{TSUYU}")
    open_settings()
    set_switch("Watchdog", True)
    wait("notification of the watchdog", lambda: shown("Watchdog is running"), 20)
    # The list is searched downwards only.
    open_settings()
    choose("Language", "Deutsch")
    try:
        wait("notification in German", lambda: shown("Watchdog l\u00e4uft"), 20)
        open_in_german()
        wait("notification in German after a new start of the app", lambda: shown("Watchdog l\u00e4uft"), 20)
    finally:
        open_in_german()
        choose("Sprache", "Wie System")
    wait("notification in the language of the system again", lambda: shown("Watchdog is running"), 20)
    open_settings()
    set_switch("Watchdog", False)


def last_used(unused):
    """The order by the last use puts the app that used its access above the unused one and says when that was, also
    after a restart of the server."""
    if not has_access():
        raise Failed("the checker has no access")
    open_tab("Status", "Tsuyu is running")
    tap("Sort order: By name")
    tap("Last used")

    def order():
        on_screen = nodes()
        used = [node for node in on_screen if re.search(r"\nToday\b.* \d+:\d\d", node[0])]
        other = next((node for node in on_screen if node[0] == unused), None)
        return len(used) == 1 and other and used[0][2] < other[2]

    wait("used app above the unused one", order, 20)
    # The time is written with a delay.
    time.sleep(12)
    stop()
    start_from_computer()
    open_tab("Status", "Tsuyu is running")
    wait("same order after a restart of the server", order, 20)
    tap("Sort order: Last used")
    tap("By name")
    wait("rows without a time", lambda: find(unused) and not any("\nToday" in node[0] for node in nodes()), 10)


def cloned_app():
    """Tsuyu is not in a clone profile and cannot ask there. The request is in the log, and the list turns the app on."""
    created = shell("pm create-user --profileOf 0 --user-type android.os.usertype.profile.CLONE Clone", timeout=120)
    found = re.search(r"created user id (\d+)", created)
    if not found:
        raise Failed(f"no clone profile: {created}")
    user = found[1]
    try:
        shell(f"am start-user -w {user}; pm install-existing --user {user} {CHECKER}", timeout=120)
        # Tells "not running" until the new app got the binder.
        wait("the clone asking", lambda: "Asking" in run_checker(user), 60)
        time.sleep(5)
        if find("Allow all the time"):
            raise Failed("Tsuyu asks for an app that is not in its profile")
        # By its package name, because the checker has no icon in the launcher and so stays hidden from Tsuyu.
        open_tab("Log", f"{CHECKER}: request blocked")
        open_tab("Status", "Tsuyu is running")
        set_switch(f"Tsuyu API check - Clone ({user})", True)
        wait("access of the clone", lambda: stored_access(int(user)), 20)
        last_used(f"Tsuyu API check - Clone ({user})")
    finally:
        shell(f"pm remove-user {user}", timeout=120)


def pick_folder(folder, anew=False):
    """In the folder picker of Android, which starts anywhere. [anew]: the screen that asked changes meanwhile."""
    for _ in range(6):
        on_screen = {node[0] for node in nodes()}
        if f"Files in {folder}" in on_screen:
            break
        if not tap_if_there(folder) and not tap_if_there("Documents"):
            tap_if_there("Show roots")
    if anew:
        # Android draws the screen behind anew once it is back.
        shell("cmd uimode night yes")
        time.sleep(1)
    tap("Use this folder")
    tap("Allow")


def offer_backup(settings):
    """Chooses a folder with a backup that holds nothing but these settings."""
    folder = "/sdcard/Documents/TsuyuTest"
    content = json.dumps({"format": 1, "settings": settings})
    shell(f"rm -rf {folder}; mkdir -p {folder}; echo '{content}' > {folder}/Tsuyu-Backup-2026.01.01-12.00.00.json", check=True)
    open_settings()
    tap_row("Backup folder")
    pick_folder("TsuyuTest")


def backup():
    shell("rm -rf /sdcard/Documents/TsuyuTest; mkdir -p /sdcard/Documents/TsuyuTest")
    open_settings()
    set_switch("Watchdog", True)
    set_switch("Start when a chosen app opens", True)
    set_switch("Show app search", True)
    tap_row("Back up now")
    try:
        pick_folder("TsuyuTest", anew=True)
        wait("file of the backup", lambda: shell("ls /sdcard/Documents/TsuyuTest").strip())
    finally:
        shell("cmd uimode night no")


def automatic_backup():
    """The first one comes right after it is turned on, then one per interval."""
    shell("rm /sdcard/Documents/TsuyuTest/*")
    open_settings()
    tap_row("Automatic backup")
    tap("Daily")
    shell("input keyevent KEYCODE_HOME")
    wait("file of the automatic backup", lambda: shell("ls /sdcard/Documents/TsuyuTest").strip(), 180, 3)


def android_backup():
    """What Android's own backup brings into a new installation has to work there, or must not come along."""
    transport = "com.android.localtransport/.LocalTransport"
    open_settings()
    set_switch("Watchdog", True)
    set_switch("Start when a chosen app opens", True)
    set_switch("Search in the background", True)
    before = re.search(r"\* (\S+)", shell("bmgr list transports"))[1]
    # From Android 16 on the transport can have an app run while its settings come back. Tsuyu does not allow that.
    parameters = "secure backup_local_transport_parameters"
    shell(f"bmgr enable true; settings put {parameters} no_restricted_mode_packages={TSUYU}; bmgr transport {transport}")
    try:
        done = shell(f"bmgr backupnow {TSUYU}", timeout=120)
        if f"Package {TSUYU} with result: Success" not in done:
            raise Failed(f"Android made no backup: {done}")
        adb("uninstall", TSUYU, check=True)
        adb("install", NEW, timeout=180, check=True)
        shell(f"pm grant {TSUYU} android.permission.POST_NOTIFICATIONS; logcat -b main -c")
        open_tsuyu()
        # The first search of a new plan comes at once.
        wait("search for updates in the background", lambda: "UpdateCheckWorker" in shell("logcat -d -s WM-WorkerWrapper"), 30)
        # Nobody has paired this installation. Ten seconds after its start the watchdog looks for a missing server.
        wait("steps to pair on the home screen", lambda: find("Set up Tsuyu"), 20)
        for _ in range(20):
            titles = shell(f"dumpsys notification --noredact | grep -A 60 'pkg={TSUYU}' | grep -F android.title=")
            if "Tsuyu" in titles or server():
                raise Failed(f"the new installation starts what the old one ran: {titles}")
            time.sleep(1)
        open_settings()
        if not switch_near("Watchdog")[3]:
            raise Failed("the watchdog did not come back")
        if switch_near("Start when a chosen app opens")[3]:
            raise Failed("the start with chosen apps is on without the access it needs")
        # Android keeps no access to the folder of the backups. After a no to the question for it none can come.
        def interval():
            return re.search(r'"backup_interval" value="(\d+)"', shell(f"su 0 cat /data/user_de/0/{TSUYU}/shared_prefs/settings.xml"))[1]

        if interval() != "1":
            raise Failed("the automatic backup went off before the question for its folder")
        start_from_computer()
        open_tab("Status", "A backup folder from before was found. Restore?")
        tap("Cancel")
        open_settings()
        wait("the automatic backup turned off without its folder", lambda: interval() == "0", 10)
    finally:
        # Else every later installation gets the settings again.
        shell(f"bmgr wipe {transport} {TSUYU}; bmgr transport {before}; bmgr enable false; settings delete {parameters}")


def restore():
    """Into a new installation, which has neither the setting nor the grant. Its templates go, with the one for new apps."""
    # A second app with access, which will be gone before the restore.
    adb("install", TARGET_APK, check=True)
    target = shell("pm list packages moe.shizuku.apicheck.").strip().removeprefix("package:")
    folder = "/sdcard/Documents/TsuyuTest"
    old = shell(f"ls {folder}").strip()
    data = json.loads(shell(f"cat {folder}/{old}"))
    data["grants"].append(data["grants"][0] | {"package": target})
    data["settings"] |= {"backup_interval": 1, "backup_keep": 1}
    shell(f"echo '{json.dumps(data)}' > {folder}/{old}", check=True)
    new_template()
    template_for_new_apps("Lab")
    open_settings()
    if switch_near("Show app search")[3]:
        raise Failed("the new installation has the old setting already")
    tap_row("Backup folder")
    pick_folder("TsuyuTest")
    tap_row("Restore")
    wait("app in the list of the restore", lambda: any(CHECKER in node[0] or "Tsuyu API check" in node[0] for node in nodes()))
    said = "\n".join(node[0] for node in nodes())
    if "Template for new apps: Everything" not in said:
        raise Failed("the restore does not say that new apps get everything afterwards")
    if "Delete template: Lab" not in said:
        raise Failed("the restore does not say that it deletes the template")
    adb("uninstall", target, check=True)
    tap("OK")
    wait("message about the app that gets no access", lambda: f"1 saved. Not saved: {target}" in shell("dumpsys notification"), 10, 0.3)
    time.sleep(5)
    # With start on boot back on, Tsuyu asks for the local network when it opens, from Android 17 on.
    shell(f"am force-stop {TSUYU}")
    open_tsuyu()
    time.sleep(3)
    tap_if_there("Allow")
    open_settings()
    wait("restored setting", lambda: switch_near("Show app search")[3])
    usage = shell(f"appops get {TSUYU} GET_USAGE_STATS")
    if "allow" not in usage:
        raise Failed(f"Tsuyu is to start with chosen apps and cannot see them open: {usage}")
    if not has_access():
        raise Failed("the access was not restored")
    # The first automatic backup comes at once. It must hold that access, and leave the file of the restore alone: the
    # app that was not installed gets its access only from there.
    wait("automatic backup with the access that came back", lambda: any(
        CHECKER in shell(f"cat {folder}/{name}") for name in shell(f"ls {folder}").split() if name != old), 120, 3)
    if old not in shell(f"ls {folder}").split():
        raise Failed("the automatic backup deleted the file of the restore")


def tcp_mode():
    """The port lets Tsuyu start without Wi-Fi."""
    open_settings()
    pid = server()
    tap_row("TCP mode")
    # "Restart required"
    tap("OK")
    new_server(pid, "server after turning TCP mode on")
    start_is_over()
    open_settings()
    if not switch_near("TCP mode")[3]:
        raise Failed("TCP mode is off")
    shell("svc wifi disable")
    try:
        time.sleep(5)
        pid = server()
        shell(f"kill -9 {pid}")
        new_server(pid, "server restarted without Wi-Fi")
        keeps_access()
        # By hand as well, while the port is all there is.
        stop()
        start()
    finally:
        shell("svc wifi enable")
    # A backup that turns it off has the port closed too, which takes a restart.
    # The emulator has the port open from the start and says nothing of it, unlike a phone where TCP mode opened it.
    shell("su 0 setprop service.adb.tcp.port 5555")
    offer_backup({"tcp_mode": False})
    tap_row("Restore")
    wait("TCP mode in the list of the restore", lambda: any("turned off" in node[0] and "TCP mode" in node[0] for node in nodes()), 20)
    pid = server()
    tap("OK")
    wait("the question about the restart", lambda: find("Restart required"), 20)
    tap("OK")
    new_server(pid, "server after a restore without TCP mode", 150)
    if shell("getprop service.adb.tcp.port").strip() not in ("", "0", "-1"):
        raise Failed("the port of TCP mode stays open after the restore")


def adb_root():
    """Start with adb root: the server gets root rights, and adbd has them only for the start. Needs the watchdog."""
    title = "Start with adb root"

    def expect(what, user):
        wait(f"adbd without root rights {what}", lambda: shell("id -u").strip() == "2000", 40, 2)
        if shell("getprop service.adb.root").strip() == "1":
            raise Failed(f"adbd would be root after its next restart {what}")
        # The restart of adbd must not take the server along.
        time.sleep(5)
        found = shell("ps -o USER= -p $(pidof shizuku_server)").strip()
        if found != user:
            raise Failed(f"the server runs as '{found}' {what}")

    def switch(on):
        open_settings()
        pid = server()
        tap_row(title)
        # "Restart required"
        tap("OK")
        new_server(pid, f"server after turning '{title}' {'on' if on else 'off'}", 150)
        start_is_over()

    if not server():
        start()
    switch(True)
    expect("after a restart over wireless debugging", "root")
    keeps_access()
    # The start with adb stays the way to start, so this does not ask for su.
    stop()
    start()
    expect("after a start by hand", "root")
    pid = server()
    shell("su 0 kill -9 " + pid)
    new_server(pid, "server restarted by the watchdog", 90)
    start_is_over()
    expect("after a restart by the watchdog", "root")
    open_settings()
    pid = server()
    tap_row("TCP mode")
    if tap_if_there("OK"):
        new_server(pid, "server after turning TCP mode on", 150)
        start_is_over()
    restart()
    expect("after a restart in TCP mode", "root")
    open_settings()
    pid = server()
    tap_row("TCP mode")
    if tap_if_there("OK"):
        new_server(pid, "server after turning TCP mode off", 150)
        start_is_over()
    # A server with the rights of adb cannot end the one with root rights.
    switch(False)
    expect("after turning it off", "shell")


def root():
    """A server started as root, where every operation has to work."""
    shell("kill -9 $(pidof shizuku_server)")
    wait("end of the server", lambda: not server(), 30)
    start_from_computer("su 0 ")
    if shell("ps -o USER= -p $(pidof shizuku_server)").strip() != "root":
        raise Failed("the server does not run as root")
    adb("uninstall", CHECKER)
    return api(unsupported=set())


def root_from_app():
    """Start with root on the home screen. The su of the image refuses apps, so one that does not stands in for it."""
    folder = "/data/local/tmp/xbin"
    with tempfile.TemporaryDirectory() as local:
        # One connection for input and output, one for the errors, which the app waits for as well.
        Path(local, "su").write_bytes(b"#!/system/bin/sh\n"
                                      b"/system/bin/nc 127.0.0.1 5600 < /dev/null >&2 &\n"
                                      b"exec /system/bin/nc 127.0.0.1 5599\n")
        shell(f"su 0 rm -rf {folder}; mkdir {folder}")
        adb("push", str(Path(local, "su")), f"{folder}/su", check=True)
    shell(f"chmod 755 {folder} {folder}/su; su 0 setenforce 0; su 0 mkfifo {folder}/errors", check=True)
    for port, command in (5599, f"sh -c 'exec sh 2>{folder}/errors'"), (5600, f"cat {folder}/errors"):
        shell(f"""su 0 sh -c "nohup nc -s 127.0.0.1 -p {port} -L {command} >/dev/null 2>&1 &" """)
    shell(f"su 0 mount --bind {folder} /system/xbin")
    if "uid=0" not in shell("echo 'id; exit' | su"):
        raise Failed("the stand-in for su does not work")
    if server():
        stop()
    shell(f"am force-stop {TSUYU}")
    open_tab("Status", "via root")
    tap("Start")
    wait_server("server after a start with root")
    if shell("ps -o USER= -p $(pidof shizuku_server)").strip() != "root":
        raise Failed("the server does not run as root")
    wait("end of the root shell", lambda: not shell("ps -A -o USER,ARGS | grep '^u0.* 5599$'").strip(), 15)
    # A start intent may have to start Tsuyu itself first, which then does not know the server yet.
    send = allow_intents()
    pid = server()
    for _ in range(2):
        shell(f"input keyevent KEYCODE_HOME; echo 'kill -9 $(pidof {TSUYU}); exit' | su")
        time.sleep(2)
        send("Start")
        time.sleep(12)
        if server() != pid:
            raise Failed("a start intent replaced the running server")
    stop()
    shell("echo 'umount /system/xbin; setenforce 1; pkill nc; exit' | su")


SETUP = [prepare, update, pair, tls_only, start, start_on_boot]
GROUPS = {
    "quick": SETUP + [api, starts_at_once, service_ends, reboot, stays_up, uninstall, start_from_computer, boot_offer, reinstall],
    "access": SETUP + [api, timed_access, other_answers, block_requests, app_lock, language_in_android, language_of_notifications, terminal, rish_without_environment, rish_in_shared_folder, commands_end, revoke_is_no_force_stop, hanging_app, force_stop_holds, other_signer, revoked_in_android, uninstalled_app, revoke_while_hanging, automation, settings, work_profile, cloned_app, wireless_modes, trusted_wifi_asleep],
    # Waits most of the time, so it takes what found no place in the others.
    "idle": SETUP + [api, refused_exemption, templates, named_service, start_error, lost_search, without_local_network, pairing_guide_rotates, usb_setting, search_fails,
             update_itself, advanced_protection, idle_stop],
    # For Android before 11, which has no wireless debugging.
    "old": [prepare, update, start_from_computer, api, starts_at_once, service_ends, language_of_notifications, terminal, rish_without_environment, rish_in_shared_folder, revoked_in_android, uninstalled_app, system_restarts, revoke_is_no_force_stop, covered_question, templates, named_service,
            before_wireless_debugging, update_itself,
            uninstall, start_from_computer, reinstall],
    # The watchdog stays on for the steps after it, which need it.
    "recovery": SETUP + [api, reboot, boot_start_canceled, waiting_start_ends, stays_up, empty_entries_in_config, damaged_config, missing_config, unseen_restart, system_restarts, boot_after_force_stop, watchdog, watchdog_pauses, usb_debugging_off, start_before_unlock, wifi_without_internet,
                 other_ways, start_on_app, hanging_server, adb_root, tcp_mode],
    "lifecycle": SETUP + [api, backup, automatic_backup, android_backup, clear_storage, uninstall, start_from_computer, boot_offer, restore, reinstall,
                          start_from_computer, root, root_from_app, update_while_running, update_open_app, reminder, update_keeps_access, old_server_after_update, hidden_version],
}


def evidence():
    """What can be had of it: the emulator itself may hang."""
    for name, read in {
        "logcat.txt": lambda: adb("logcat", "-d", "-b", "all", timeout=120).encode(),
        "screen.txt": lambda: "\n".join(map(str, nodes())).encode(),
        "screen.png": lambda: subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout,
    }.items():
        try:
            (OUTPUT / name).write_bytes(read())
        except Exception as error:
            print(f"no {name}: {error}", flush=True)


def main(steps):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for step in steps:
        begin = time.monotonic()
        try:
            detail = step()
            check_crashes()
        except Exception as error:
            if not isinstance(error, Failed):
                import traceback
                traceback.print_exc()
            print(f"FAIL {step.__name__}: {error}", flush=True)
            evidence()
            return 1
        print(f"PASS {step.__name__} ({time.monotonic() - begin:.0f} s){': ' + detail if detail else ''}", flush=True)
    return 0


if __name__ == "__main__":
    OLD, NEW, CHECKER_APK, TARGET_APK, output, *chosen = sys.argv[1:]
    OUTPUT = Path(output)
    chosen = chosen or ["quick"]
    sys.exit(main(GROUPS.get(chosen[0]) or [globals()[name] for name in chosen]))
