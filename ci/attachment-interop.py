"""Exchange real encrypted files between two apps on the disposable CI emulator."""

import hashlib
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET


CONVERSATIONS = "eu.siacs.conversations"
JARBOA = "com.youneshatti.jarboa.debug"
CAPTION = "Jarboa encrypted caption fixture"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=20)


def nodes():
    xml = adb("shell", "uiautomator dump /data/local/tmp/interop.xml >/dev/null && cat /data/local/tmp/interop.xml")
    Path("ci/interop-last-screen.txt").write_text(xml)
    return ET.fromstring(xml).iter("node")


def wait_for(predicate, description, seconds=40):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            if result := predicate():
                return result
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ET.ParseError):
            pass
        time.sleep(1)
    raise AssertionError(f"Timed out waiting for {description}")


def find(*labels, contains=False, seconds=40):
    def locate():
        for node in nodes():
            values = (node.get("text", ""), node.get("content-desc", ""), node.get("resource-id", "").split("/")[-1])
            if any(label in value if contains else label == value for label in labels for value in values):
                return node
        return None

    # ElementTree nodes without children are falsey, so return a truthy wrapper.
    return wait_for(lambda: [node] if (node := locate()) is not None else None, labels, seconds)[0]


def tap(*labels, **options):
    node = find(*labels, **options)
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def enter(text, *labels):
    tap(*labels)
    adb("shell", "input", "text", text.replace(" ", "%s"))


def back():
    adb("shell", "input", "keyevent", "KEYCODE_BACK")


def open_conversations_chat():
    adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", "xmpp:alice@jarboa.test", "-p", CONVERSATIONS)
    find("text_input")


def share_conversations_fixture():
    downloads = "content://media/external/downloads"

    def fixture_id():
        listing = adb("shell", "content", "query", "--uri", downloads, "--projection", "_id:_display_name")
        return re.search(r"_id=(\d+), _display_name=from-conversations\.txt", listing)

    file_id = wait_for(fixture_id, "the Conversations fixture in Android Downloads", seconds=30).group(1)
    uri = f"{downloads}/{file_id}"
    result = adb(
        "shell", "am", "start", "-W", "-a", "android.intent.action.SEND",
        "-t", "text/plain", "-d", uri, "--eu", "android.intent.extra.STREAM", uri,
        "--grant-read-uri-permission", "-n", f"{CONVERSATIONS}/.ui.ShareWithActivity",
    )
    if "Error:" in result:
        raise AssertionError(result)
    tap("alice", "alice@jarboa.test")
    tap("textSendButton")


def wait_for_download(filename, folders):
    expected = hashlib.sha256((Path(os.environ["RUNNER_TEMP"]) / filename).read_bytes()).hexdigest()
    command = (
        f"find {folders} -type f -name '*.txt' ! -name 'from-jarboa.txt' "
        "! -name 'from-conversations.txt' -exec sha256sum {} + 2>/dev/null || true"
    )
    wait_for(lambda: expected in adb("shell", command), filename)


print("Signing in to Conversations", flush=True)
adb("shell", "am", "start", "-n", f"{CONVERSATIONS}/.ui.EditAccountActivity")
enter("bob@jarboa.test", "account_jid")
enter("ci-bob-password", "account_password")
back()
enter("10.0.2.2", "hostname")
back()
tap("save_button")
signed_in = find("Publish avatar", "Online", "Conversations", "Start conversation", seconds=60)
if signed_in.get("text") == "Publish avatar":
    tap("Skip")

print("Sending the captioned file from Jarboa", flush=True)
instrumentation_log = Path("ci/interop-instrumentation.txt")
with instrumentation_log.open("w") as output:
    result = subprocess.Popen([
        "adb", "shell", "am", "instrument", "-w", "-e", "class",
        "com.youneshatti.jarboa.ConversationsMediaExchangeTest",
        f"{JARBOA}.test/androidx.test.runner.AndroidJUnitRunner",
    ], stdout=output, stderr=subprocess.STDOUT)
    try:
        wait_for(lambda: "Captioned file sent" in adb("logcat", "-d", "-s", "JarboaInterop:I"), "Jarboa to send the caption and file", seconds=100)
        open_conversations_chat()
        find(CAPTION, contains=True, seconds=55)
        try:
            tap("Download", contains=True, seconds=8)
        except AssertionError:
            pass  # Conversations may have already downloaded this small file.
        wait_for_download(
            "from-jarboa.txt",
            f"/sdcard/Download /sdcard/Android/media/{CONVERSATIONS} /sdcard/Android/data/{CONVERSATIONS}/files /sdcard/Conversations /data/user/0/{CONVERSATIONS}/files",
        )
        print("Conversations received the caption and decrypted the file byte for byte", flush=True)
        print("Sending a file from Conversations", flush=True)
        share_conversations_fixture()
        result.wait(timeout=100)
        instrumentation = instrumentation_log.read_text()
        if result.returncode or "OK (1 test)" not in instrumentation:
            raise AssertionError(instrumentation)
        print("Jarboa decrypted the Conversations file byte for byte", flush=True)
    finally:
        if result.poll() is None:
            result.terminate()
