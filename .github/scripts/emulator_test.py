"""Runs Tsuyu through its life on an emulator: update, pairing, start, API, reboot, uninstall, reinstall.

Usage: emulator_test.py OLD_APK NEW_APK CHECKER_APK TARGET_APK OUTPUT_DIR
Both Tsuyu APKs have to carry the same signature. adb has to see exactly one device, in English.
"""
import html
import re
import subprocess
import sys
import time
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

def nodes():
    """Everything on the screen with a text: (text, x, y, checked)."""
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
    found = []
    for node in re.findall(r"<node [^>]*>", shell("cat /sdcard/ui.xml")):
        def get(key):
            match = re.search(rf' {key}="([^"]*)"', node)
            return html.unescape(match[1]) if match else ""
        left, top, right, bottom = map(int, re.findall(r"\d+", get("bounds")))
        found.append((get("text") or get("content-desc"), (left + right) // 2, (top + bottom) // 2,
                      get("checked") == "true" if get("checkable") == "true" else None))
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
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    for _ in range(15):
        node = find(text)
        # Not under the bar at the bottom, and with room for the switch of a row.
        if node and height * 0.1 < node[2] < height * 0.8:
            return node
        shell(f"input swipe {width // 2} {height * 2 // 3} {width // 2} {height * 2 // 5} 500")
        time.sleep(1)
    raise Failed(f"'{text}' not found by scrolling")


def switch_near(text):
    """State of the first switch at the height of a row or below its title."""
    title = scroll_to(text)
    switches = [node for node in nodes() if node[3] is not None and node[2] >= title[2] - 80]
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
    """Opens a tab and waits for a text on it. A tap right after the start of the app may get lost."""
    open_tsuyu()
    wait(f"'{content}' on the tab {tab}", lambda: find(content) or (tap_if_there(tab), None)[1])


def open_settings():
    shell(f"am force-stop {TSUYU}")
    open_tab("Settings", "Start on boot")


def booted():
    adb("wait-for-device", timeout=300, check=True)
    wait("boot", lambda: shell("getprop sys.boot_completed", timeout=10).strip() == "1", 300, 3)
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
    return f"{old} to {version()}"


def version():
    return re.search(r"versionName=(\S+)", shell(f"dumpsys package {TSUYU}"))[1]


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
    node = scroll_to("Wireless debugging")
    shell(f"input tap {node[1]} {node[2]}")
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
            scroll_to("Keep wireless debugging on")
            tap("Keep wireless debugging on")
            tap("Always")
            open_settings()
        return False

    wait("Start on boot turned on", turned_on, 90)


def api():
    adb("install", "-r", CHECKER_APK, timeout=180, check=True)
    adb("push", TARGET_APK, "/data/local/tmp/target.apk", timeout=120, check=True)
    shell(f"run-as {CHECKER} sh -c 'mkdir -p files; cat > files/target.apk' < /data/local/tmp/target.apk", check=True)

    def run():
        shell(f"logcat -b main -c; am force-stop {CHECKER}; am start -n {CHECKER}/.CheckActivity")

        def answer():
            log = shell("logcat -d -v raw -s TsuyuApiCheck")
            return log if re.search("DONE|Asking|not running", log) else None
        return wait("answer of the API check", answer, 180, 2)

    # A new install gets the binder a moment after its first start, then Tsuyu asks for access.
    for _ in range(6):
        log = run()
        if "Asking" in log:
            tap("Allow all the time")
        elif "not running" in log:
            time.sleep(3)
        else:
            break
    supported = re.search(r"supported: (\d+) of (\d+) .*", log)
    if not supported or int(supported[2]) - int(supported[1]) > len(UNSUPPORTED_WITHOUT_ROOT):
        raise Failed(f"an operation is gone on this Android: {supported[0] if supported else log}")
    failures = [line for line in log.splitlines() if line.startswith("FAIL")]
    unexpected = [line for line in failures if line[5:].split(" -> ")[0] not in KNOWN_API_FAILURES]
    done = re.search("DONE.*", log)
    if unexpected or not done:
        raise Failed("\n".join(unexpected) or log)
    return done[0] + (f", known: {'; '.join(failures)}" if failures else "")


def reboot():
    before = shell("cat /proc/sys/kernel/random/boot_id").strip()
    adb("reboot")
    wait("shutdown", lambda: shell("cat /proc/sys/kernel/random/boot_id", timeout=10).strip() not in ("", before)
         and "error" not in shell("echo", timeout=10), 300, 3)
    booted()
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


def start_from_computer():
    adb("install", NEW, timeout=180, check=True)
    folder = re.search(r"package:(.*)/base\.apk", shell(f"pm path {TSUYU}"))[1]
    shell(f"{folder}/lib/*/libshizuku.so", check=True)
    wait_server("server after the command from a computer", 30)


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


STEPS = [prepare, update, pair, tls_only, start, start_on_boot, api, reboot, stays_up, uninstall,
         start_from_computer, reinstall]


def main():
    OUTPUT.mkdir(parents=True, exist_ok=True)
    for step in STEPS:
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
            with open(OUTPUT / "screen.png", "wb") as file:
                subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=file, timeout=60)
            (OUTPUT / "screen.txt").write_text("\n".join(map(str, nodes())), "utf-8")
            (OUTPUT / "logcat.txt").write_text(adb("logcat", "-d", "-b", "all", timeout=120), "utf-8")
            return 1
        print(f"PASS {step.__name__} ({time.monotonic() - begin:.0f} s){': ' + detail if detail else ''}", flush=True)
    return 0


if __name__ == "__main__":
    OLD, NEW, CHECKER_APK, TARGET_APK, output = sys.argv[1:]
    OUTPUT = Path(output)
    sys.exit(main())
