"""Install two signed APKs on a disposable emulator and verify note retention."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "dev.juuri.noma.preview"
ACTIVITY = f"{PACKAGE}/dev.juuri.noma.MainActivity"
TITLE = "NomaUpgradeFixture"
BODY = "A note stays on this device after the update."


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=40).decode(errors="replace")


def find(*labels):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        adb("shell", "uiautomator", "dump", "/sdcard/noma-upgrade.xml")
        root = ET.fromstring(adb("shell", "cat", "/sdcard/noma-upgrade.xml"))
        for node in root.iter("node"):
            if node.get("text") in labels or node.get("content-desc") in labels:
                return node
    raise RuntimeError(f"Missing Noma control or content: {labels}")


def tap(*labels):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", find(*labels).attrib["bounds"]))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def start():
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)


def check_version(code):
    assert re.search(rf"\bversionCode={int(code)}\b", adb("shell", "dumpsys", "package", PACKAGE))


def main(old_apk, new_apk, old_code, new_code):
    assert int(new_code) > int(old_code)
    adb("install", old_apk)
    check_version(old_code)
    # User-visible share capture; no direct access to private app storage.
    command = ('am start -W -n ' + ACTIVITY +
               ' -a android.intent.action.SEND -t text/plain '
               f'--es android.intent.extra.SUBJECT {TITLE} --es android.intent.extra.TEXT "{BODY}"')
    adb("shell", command)
    tap("Save note", "Enregistrer")
    start()
    find(TITLE)

    adb("install", "-r", new_apk)
    check_version(new_code)
    start()
    tap(TITLE)
    find(BODY)
    start()
    tap("Appearance", "Apparence")
    tap("App Updates", "Mises à jour")
    find("Check for updates", "Vérifier les mises à jour")
    print("Signed upgrade retained the note and opened App Updates.")


if __name__ == "__main__":
    main(*sys.argv[1:])
