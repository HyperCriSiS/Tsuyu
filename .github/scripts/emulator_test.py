"""Runs Tsuyu through its life on an emulator: update, pairing, start, API, reboot, uninstall, reinstall.

Usage: emulator_test.py OLD_APK NEW_APK CHECKER_APK TARGET_APK OUTPUT_DIR [GROUP | STEP...]
The groups are at the end of this file: "quick", the default, is for pull requests. The others together are the full
run, each on an emulator of its own so that they can run side by side. Single steps are for working on the test:
they need the state that the steps before them leave. Both Tsuyu APKs have to carry the same signature. adb has to see exactly one device, in English.
"""
import html
import re
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

TSUYU = "moe.shizuku.privileged.api"
CHECKER = "moe.shizuku.apicheck"
# Checks of the API that fail although Tsuyu works as far as it can. Remove a line once it passes.
KNOWN_API_FAILURES = {
    # Since Android 16 the server is not told about removed packages.
    "event for the removal",
}
# The only operations an ADB start does not offer. One more is missing if Android changed what it calls.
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
    """Everything on the screen with a text: (text, x, y, checked). The release notes that Tsuyu shows after
    an update load in the background and may cover any screen, so they are closed wherever they turn up."""
    global whats_new_shown
    found = dump()
    if any(node[0].startswith("What's new in") for node in found):
        whats_new_shown = True
        close = next((node for node in found if node[0].lower() == "close"), None)
        if close:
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
        # Not under the bar at the bottom.
        if node and height * 0.1 < node[2] < height * 0.88:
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


def wait_server(what, timeout=90):
    return wait(what, server, timeout, 2)


def open_tsuyu():
    shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; cmd statusbar collapse")
    shell(f"am start -W -n {TSUYU}/moe.shizuku.manager.MainActivity")


def open_tab(tab, content):
    """Opens a tab and waits for a text on it. A tap right after the start of the app may get lost, and
    with start on boot on, the app asks for access to the local network first."""
    open_tsuyu()
    wait(f"'{content}' on the tab {tab}", lambda: find(content) or (tap_if_there("Allow", tab), None)[1])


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
    wait("Wi-Fi", lambda: "AndroidWifi" in shell("cmd wifi status"), 60, 2)
    shell("logcat -G 16M; logcat -c")
    # Only there when the test is repeated on the same emulator.
    adb("uninstall", TSUYU)
    shell("kill -9 $(pidof shizuku_server)")
    return " ".join(shell(f"getprop ro.build.{key}").strip() for key in
                    ("version.release_or_codename", "version.sdk_full", "id"))


def update():
    adb("install", OLD, timeout=180, check=True)
    old = version()
    open_tsuyu()
    wait("first screen of the old version", lambda: find("Pair", "Settings"))
    adb("install", "-r", NEW, timeout=180, check=True)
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


def pair():
    shell(f"pm grant {TSUYU} android.permission.POST_NOTIFICATIONS")
    open_tab("Status", "Pair")
    tap("Pair")
    time.sleep(2)
    # Permission for the local network, asked from Android 17 on.
    for _ in range(3):
        if not tap_if_there("Allow"):
            break
    shell("am force-stop com.android.settings; am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
    time.sleep(2)
    tap_row("Wireless debugging")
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
    code = wait("pairing code", lambda: next((n[0] for n in nodes() if re.fullmatch(r"\d{6}", n[0])), None))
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
    shell(f"input text {code}; input keyevent KEYCODE_ENTER")
    wait("notification of the pairing", lambda: "Pairing successful" in
         shell(f"dumpsys notification --noredact | grep -F android.title="))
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


def start_on_boot():
    open_settings()

    def turned_on():
        if switch_near("Start on boot")[3]:
            return True
        tap("Start on boot")
        # The exemption from battery optimization is offered for 6 seconds, then the system asks.
        if tap_if_there("Fix"):
            tap("Allow")
        # From Android 18 on this comes with a warning: Wireless debugging has to stay on.
        if tap_if_there("OK"):
            tap_row("Keep wireless debugging on")
            tap("Always")
            open_settings()
        return False

    wait("Start on boot turned on", turned_on, 90)


def install_checker():
    adb("install", "-r", CHECKER_APK, timeout=180, check=True)
    adb("push", TARGET_APK, "/data/local/tmp/target.apk", timeout=120, check=True)
    give_target()


def give_target(user=0):
    shell(f"run-as {CHECKER} --user {user} sh -c 'mkdir -p files; cat > files/target.apk' < /data/local/tmp/target.apk", check=True)


def run_checker(user=0):
    shell(f"logcat -b main -c; am force-stop --user {user} {CHECKER}; am start --user {user} -n {CHECKER}/.CheckActivity")

    def answer():
        log = shell("logcat -d -v raw -s TsuyuApiCheck")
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


def api(unsupported=len(UNSUPPORTED_WITHOUT_ROOT)):
    install_checker()
    ask_for_access("Allow all the time")
    log = run_checker()
    supported = re.search(r"supported: (\d+) of (\d+) .*", log)
    if not supported or int(supported[2]) - int(supported[1]) > unsupported:
        raise Failed(f"an operation is gone on this Android: {supported[0] if supported else log}")
    failures = [line for line in log.splitlines() if line.startswith("FAIL")]
    unexpected = [line for line in failures if line[5:].split(" -> ")[0] not in KNOWN_API_FAILURES]
    done = re.search("DONE.*", log)
    if unexpected or not done:
        raise Failed("\n".join(unexpected) or log)
    # The checker has unbound from this user service without removing it, so it has to end with the checker.
    service = f"pidof {CHECKER}:plain"
    if not shell(service).strip():
        raise Failed("the user service that the checker left does not run")
    shell(f"am force-stop {CHECKER}")
    wait("end of the user service with its client", lambda: shell(f"{service}; echo asked").strip() == "asked", 20)
    return done[0] + (f", known: {'; '.join(failures)}" if failures else "")


def restart_device():
    before = shell("cat /proc/sys/kernel/random/boot_id").strip()
    # As from the power menu. "adb reboot" cuts Android off before it has saved the latest changes.
    shell("svc power reboot")
    wait("shutdown", lambda: shell("cat /proc/sys/kernel/random/boot_id", timeout=10).strip() not in ("", before)
         and "error" not in shell("echo", timeout=10), 300, 3)
    booted()


def reboot():
    restart_device()
    begin = time.monotonic()
    wait_server("server after the reboot", 180)
    return f"{time.monotonic() - begin:.0f} s after the boot"


def stays_up():
    pid = server()
    if not pid:
        raise Failed("the server ended")
    time.sleep(20)
    if server() != pid:
        raise Failed(f"the server {pid} was replaced by '{server()}' or ended")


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


def boot_offer():
    """The hint after the first start has a button, and nothing happens without a tap on it."""
    open_tsuyu()
    hint = "Start automatically when the device restarts?"
    wait("hint about start on boot with its button", lambda: {hint, "Turn on"} <= {node[0] for node in nodes()}, 30)
    wait("end of the hint", lambda: not find(hint), 60)
    time.sleep(3)
    if not find("Tsuyu is running"):
        raise Failed("the hint did something on its own")


def reinstall():
    """The new installation has another UID, which the running server does not know."""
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
    if blocks:
        raise Failed("\n".join(blocks)[:6000])


# Steps of the full run

def timed_access():
    adb("uninstall", CHECKER)
    install_checker()
    ask_for_access("Allow for a custom time")
    wait("field for the minutes", lambda: find("Time in minutes", "OK"))
    shell("input text 1")
    tap("OK")
    if not has_access():
        raise Failed("no access although it was allowed for a minute")
    time.sleep(75)
    if has_access():
        raise Failed("access did not end after a minute")
    shell("input keyevent KEYCODE_BACK")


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


def terminal():
    """rish, as a terminal app runs it."""
    with tempfile.TemporaryDirectory() as folder:
        dex = zipfile.ZipFile(NEW).extract("assets/rish_shizuku.dex", folder)
        adb("push", dex, "/data/local/tmp/rish.dex", check=True)
    shell(f"run-as {CHECKER} sh -c 'cat > files/rish.dex; chmod 400 files/rish.dex' < /data/local/tmp/rish.dex", check=True)
    out = rish("id -u; exit 7")
    if out.split()[-2:] != ["2000", "exit=7"]:
        raise Failed(f"rish answered: {out}")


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


def frozen_apps():
    """Reads who froze an app from a system dump whose format may change with Android."""
    target = f"{CHECKER}.target"
    shell(f"pm install /data/local/tmp/target.apk; pm suspend --user 0 {target}; pm disable-user --user 0 {target}", check=True)

    def state():
        dump = shell(f"dumpsys package {target}")
        return re.search(r"suspended=(\w+)", dump)[1], re.search(r"User 0:.*?enabled=(\d)", dump)[1]

    if state() != ("true", "3"):
        raise Failed(f"not frozen: {state()}")
    open_tab("Tools", "Frozen apps")
    tap("Frozen apps")
    tap("Tsuyu API target")
    tap("Bring back (1)")
    wait("the app back", lambda: state() == ("false", "1"), 20)
    adb("uninstall", target)


def automation():
    open_tab("Tools", "View intents")
    tap("View intents")
    set_switch("Allow start, stop and status intents", True)
    token = next((node[0] for node in nodes() if re.fullmatch(r"[\w-]{16,}", node[0])), None)
    if not token:
        raise Failed("no token in the sheet")

    def send(action, secret=token):
        return shell(f"am broadcast -a {TSUYU}.{action.upper()} --es auth {secret} "
                     f"-n {TSUYU}/moe.shizuku.manager.receiver.Manual{action}Receiver")

    def expect(state):
        wait(f"status '{state}'", lambda: f'data="{state}"' in send("Status"), 30)

    pid = server()
    expect("running")
    send("Stop", "wrong")
    time.sleep(5)
    if server() != pid:
        raise Failed("stopped with a wrong token")
    send("Stop")
    wait("end of the server after the stop intent", lambda: not server(), 30)
    expect("stopped")

    # A start that fails has to end as well, or the button to start stays off. The app cannot reach adb here.
    uid = shell(f"pm list packages -U {TSUYU}").split("uid:")[1].split()[0]
    refuse = f"OUTPUT -o lo -p tcp -m owner --uid-owner {uid} -j REJECT --reject-with tcp-reset"
    shell(f"su 0 iptables -I {refuse}")
    try:
        send("Start")
        wait("refused connection", lambda: int(shell("su 0 iptables -L OUTPUT 1 -n -v -x").split()[0]) > 0, 90)
        # The first one comes before the start itself, which then tries for ten seconds.
        time.sleep(15)
        expect("stopped")
    finally:
        shell(f"su 0 iptables -D {refuse}")
    send("Start")
    wait_server("server after the start intent")
    expect("running")


def update_while_running():
    """The last release pairs and starts, then the update has to replace its server on its own.

    This finds the texts of the last release on the screen, so a renamed one fails here until the next release."""
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)
    adb("install", OLD, timeout=180, check=True)
    pair()
    tls_only()
    start()
    pid = server()
    # The running server starts the new one, so this works without a network.
    shell("svc wifi disable")
    adb("install", "-r", NEW, timeout=180, check=True)
    # Android does not always tell an app that it was updated. Then opening it has to be enough.
    try:
        new_server(pid, "new server after the update", 45)
        how = "on its own"
    except Failed:
        how = "once the app was opened"
    open_tsuyu()
    new_server(pid, "new server after the update and opening the app")
    wait("'running' after the update", lambda: find("Tsuyu is running"), 30)
    shell("svc wifi enable; cmd wifi connect-network AndroidWifi open")
    # The start has to be over: Android repeats one that the next step cuts off, even after a reboot.
    wait("end of the start", lambda: "AdbStartWorker" not in
         shell("dumpsys jobscheduler | grep -F AdbStartWorker | grep -F JOB"), 60, 2)
    time.sleep(5)
    return how


def watchdog():
    open_settings()
    set_switch("Watchdog", True)
    # Ten seconds after it starts it looks for a missing server once. This is about what comes later.
    time.sleep(15)
    pid = server()
    shell(f"kill -9 {pid}")
    new_server(pid, "server restarted by the watchdog")


def hanging_server():
    open_settings()
    set_switch("Check that Tsuyu responds", True)
    shell("input keyevent KEYCODE_HOME")
    pid = server()
    shell(f"kill -STOP {pid}")
    begin = time.monotonic()
    # Two checks in a row have to fail, five minutes apart.
    new_server(pid, "new server in place of the one that hangs", 780)
    return f"after {time.monotonic() - begin:.0f} s"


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
    # An app that was force-stopped, as open_settings does, is told about the boot again when it opens.
    # So start on boot may have brought the server back already.
    time.sleep(5)
    if not server():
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
    adb("uninstall", TSUYU, check=True)
    wait("end of the server", lambda: not server(), 30, 2)
    shell(f"cp {folder}/*.apk /data/local/tmp/hidden.apk; pm install /data/local/tmp/hidden.apk", timeout=180, check=True)
    package = re.search(rf"package:({re.escape(TSUYU)}\.\S+|(?!{re.escape(TSUYU)}$)\S*shizuku\.privileged\S*)", shell("pm list packages"))
    if not package:
        raise Failed("the hidden copy is not installed")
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
        services = lambda: len(shell(f"pidof {CHECKER}:plain").split())
        wait("a user service in each profile", lambda: services() == 2, 10)
        open_tab("Status", "Tsuyu is running")
        set_switch("Tsuyu API check", False)
        wait("end of the user service in the profile without access", lambda: services() < 2, 10)
        time.sleep(3)
        if services() != 1:
            raise Failed("the user service in the profile with access ended too")
        set_switch("Tsuyu API check", True)
    finally:
        shell(f"pm remove-user {user}", timeout=120)


def pick_folder(folder):
    """In the folder picker of Android, which starts anywhere."""
    for _ in range(6):
        on_screen = {node[0] for node in nodes()}
        if f"Files in {folder}" in on_screen:
            break
        if not tap_if_there(folder) and not tap_if_there("Documents"):
            tap_if_there("Show roots")
    tap("Use this folder")
    tap("Allow")


def backup():
    shell("rm -rf /sdcard/Documents/TsuyuTest; mkdir -p /sdcard/Documents/TsuyuTest")
    open_settings()
    set_switch("Show app search", True)
    tap_row("Backup folder")
    pick_folder("TsuyuTest")
    tap_row("Back up now")
    wait("file of the backup", lambda: shell("ls /sdcard/Documents/TsuyuTest").strip())


def automatic_backup():
    """The first one comes right after it is turned on, then one per interval."""
    shell("rm /sdcard/Documents/TsuyuTest/*")
    open_settings()
    tap_row("Automatic backup")
    tap("Daily")
    shell("input keyevent KEYCODE_HOME")
    wait("file of the automatic backup", lambda: shell("ls /sdcard/Documents/TsuyuTest").strip(), 180, 3)


def restore():
    """Into a new installation, which has neither the setting nor the grant."""
    open_settings()
    if switch_near("Show app search")[3]:
        raise Failed("the new installation has the old setting already")
    tap_row("Backup folder")
    pick_folder("TsuyuTest")
    tap_row("Restore")
    wait("app in the list of the restore", lambda: any(CHECKER in node[0] or "Tsuyu API check" in node[0] for node in nodes()))
    tap("OK")
    time.sleep(5)
    open_settings()
    wait("restored setting", lambda: switch_near("Show app search")[3])
    if not has_access():
        raise Failed("the access was not restored")


def tcp_mode():
    """The port lets Tsuyu start without Wi-Fi."""
    open_settings()
    pid = server()
    tap_row("TCP mode")
    # "Restart required"
    tap("OK")
    new_server(pid, "server after turning TCP mode on")
    open_settings()
    if not switch_near("TCP mode")[3]:
        raise Failed("TCP mode is off")
    shell("svc wifi disable")
    try:
        time.sleep(5)
        pid = server()
        shell(f"kill -9 {pid}")
        new_server(pid, "server restarted without Wi-Fi")
    finally:
        shell("svc wifi enable")


def root():
    """A server started as root, where every operation has to work."""
    shell("kill -9 $(pidof shizuku_server)")
    wait("end of the server", lambda: not server(), 30)
    start_from_computer("su 0 ")
    if shell("ps -o USER= -p $(pidof shizuku_server)").strip() != "root":
        raise Failed("the server does not run as root")
    adb("uninstall", CHECKER)
    return api(unsupported=0)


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
    stop()
    shell("echo 'umount /system/xbin; setenforce 1; pkill nc; exit' | su")


SETUP = [prepare, update, pair, tls_only, start, start_on_boot]
GROUPS = {
    "quick": SETUP + [api, reboot, stays_up, uninstall, start_from_computer, boot_offer, reinstall],
    "access": SETUP + [api, timed_access, block_requests, terminal, commands_end, frozen_apps, automation, settings, work_profile, wireless_modes],
    "idle": SETUP + [idle_stop],
    # The watchdog stays on for the steps after it, which need it.
    "recovery": SETUP + [api, reboot, stays_up, watchdog, start_on_app, hanging_server, tcp_mode],
    "lifecycle": SETUP + [api, backup, automatic_backup, uninstall, start_from_computer, boot_offer, restore, reinstall,
                          start_from_computer, root, root_from_app, update_while_running, reminder, hidden_version],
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
            # After every step: a reboot empties the log.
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
