#!/usr/bin/env python3
"""Offline UI smoke test on an empty, unlocked, single-user phone emulator.

Build :app:assembleDebug first. The test refuses a pre-existing Notes Test package,
restores rotation settings and removes only its own temporary installation.
"""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import time
import uuid
from xml.etree import ElementTree

APP = "com.weepwood.yuquecapture.debug"
NS = "com.weepwood.yuquecapture"
APK = Path(__file__).resolve().parents[1] / "app/build/outputs/apk/debug/app-debug.apk"
SDK = Path(os.environ.get("ANDROID_HOME", ""))
SERIAL = os.environ.get("ANDROID_SERIAL", "")
DUMP = "/data/local/tmp/notes-" + uuid.uuid4().hex + ".xml"


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(*args):
    return subprocess.run(args, check=True, timeout=60, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, encoding="utf-8").stdout.strip()


def adb(*args):
    return run(SDK / "platform-tools/adb", "-s", SERIAL, *args)


def shell(*args):
    return adb("shell", *map(str, args))


def installed_hash():
    path = re.fullmatch(r"package:(/data/app/[^ ]+/base\.apk)", shell("pm", "path", APP))
    check(path, "Cannot identify test installation")
    return shell("sha256sum", path[1]).split()[0]


def wait_node(description, predicate, rotation=None):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        if "dumped" in shell("uiautomator", "dump", DUMP):
            root = ElementTree.fromstring(shell("cat", DUMP))
            if rotation is not None and root.get("rotation") != str(rotation):
                time.sleep(0.25)
                continue
            for node in root.iter("node"):
                attrs = node.attrib
                if attrs.get("package") == APP and predicate(attrs):
                    return attrs
        time.sleep(0.25)
    raise RuntimeError("Timed out waiting for " + description)


def find(label, rotation=None):
    return wait_node(label, lambda n: label in (n["text"], n["content-desc"],
                                                n["resource-id"].split("/")[-1]), rotation)


def tap(label):
    node = find(label)
    check(node["enabled"] == "true", "Disabled action " + label)
    x, y, right, bottom = map(int, re.findall(r"\d+", node["bounds"]))
    shell("input", "tap", (x + right) // 2, (y + bottom) // 2)


def editor(expected, rotation=None):
    return wait_node("editable draft", lambda n: n["resource-id"].endswith("/editor")
                     and n["text"] == expected and n["enabled"] == "true" and n["focused"] == "true", rotation)


def start(activity, *args):
    status = shell("am", "start", "-W", "-n", f"{APP}/{NS}.{activity}", *args)
    check("Status: ok" in status, "Could not launch " + activity)


def setting(name, value):
    if value == "null":
        shell("settings", "delete", "system", name)
    else:
        shell("settings", "put", "system", name, value)


def rotate(quarter_turns):
    # Some emulators re-enable auto-rotation after settings changes. Verify the
    # hierarchy's actual rotation at the next assertion, even if the command succeeds.
    if int(shell("getprop", "ro.build.version.sdk")) >= 33:
        shell("wm", "user-rotation", "lock", quarter_turns)
    else:
        setting("accelerometer_rotation", "0")
        setting("user_rotation", str(quarter_turns))


def smoke():
    rotate(0)
    start("HistoryActivity")
    find("写下第一条小记", rotation=0)
    tap("创建小记")
    find("editor")
    shell("input", "text", "Ink430")
    editor("Ink430")
    shell("input", "keyevent", "DPAD_LEFT", "DPAD_LEFT", "DPAD_LEFT")
    rotate(1)
    node = editor("Ink430", rotation=1)
    x, y, right, bottom = map(int, re.findall(r"\d+", node["bounds"]))
    check(right - x > bottom - y > 40, "Expected a usable landscape editor")
    shell("input", "text", "Z")
    editor("InkZ430")
    tap("关闭编辑窗口")
    find("继续编辑草稿")
    shell("am", "force-stop", APP)
    start("HistoryActivity")
    # A launcher can change the display rotation while the app is stopped.
    # Check the recovered draft first, then rotate the resumed app itself.
    find("继续编辑草稿")
    rotate(0)
    find("继续编辑草稿", rotation=0)
    tap("继续编辑草稿")
    editor("InkZ430")
    tap("save")
    find("InkZ430")
    find("创建小记")
    print("PASS rotation, cursor, persisted draft and local save", flush=True)

    for action, extra, text in (("SEND", "TEXT", "Orbit195"), ("PROCESS_TEXT", "PROCESS_TEXT", "Pine201")):
        start("CaptureActivity", "-a", "android.intent.action." + action, "-t", "text/plain",
              "--es", "android.intent.extra." + extra, text)
        editor("Orbit195" if action == "SEND" else "Orbit195\n\nPine201")
    tap("save")
    find("Orbit195\n\nPine201")
    tap("搜索小记")
    wait_node("query input", lambda n: n["class"] == "android.widget.EditText" and n["focused"] == "true")
    shell("input", "text", "pine")
    find("共 1 条 · 本机和离线缓存")
    tap("Orbit195\n\nPine201")
    find("小记详情")
    find("复制正文")
    print("PASS sharing, selected text, offline search and full detail", flush=True)

    tap("移除本地")
    find("移除本地小记？")
    rotate(1)
    find("小记详情", rotation=1)
    find("Orbit195\n\nPine201")
    rotate(0)
    find("小记详情", rotation=0)
    tap("关闭")
    find("共 1 条 · 本机和离线缓存")
    tap("返回")
    tap("InkZ430")
    rotate(1)
    find("小记详情", rotation=1)
    find("InkZ430")
    tap("关闭")
    rotate(0)
    find("创建小记", rotation=0)
    find("Orbit195\n\nPine201")
    print("PASS details across rotation, cancelled removal and explicit close", flush=True)


def markdown_smoke():
    """Use an offline library. This must never require credentials or touch a GitHub repository."""
    def launch_app():
        start("HistoryActivity", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")

    def active_editor(text=None, rotation=None):
        return wait_node("Markdown input", lambda n: n["class"] == "android.widget.EditText"
                         and n["enabled"] == "true" and n["focused"] == "true"
                         and (text is None or n["text"] == text), rotation)

    tap("更多选项")
    tap("笔记库与 GitHub")
    find("本机小记与语雀 · 默认")
    tap("新建本机 Markdown 库")
    find("本机 Markdown · 不联网")
    tap("＋  写笔记")
    active_editor()
    shell("input", "text", "Note203")
    active_editor("Note203")
    shell("input", "keyevent", "DPAD_LEFT", "DPAD_LEFT")
    rotate(1)
    field = active_editor("Note203", rotation=1)
    x, y, right, bottom = map(int, re.findall(r"\d+", field["bounds"]))
    density = int(re.findall(r"\d+", shell("wm", "density"))[-1])
    check(right > x and bottom-y >= 48*density/160, "Markdown editor not visible in landscape")
    shell("input", "text", "a")
    active_editor("Note2a03")
    rotate(0)
    active_editor("Note2a03", rotation=0)
    tap("保存")
    tap("Note2a03")
    tap("编辑正文")
    active_editor("Note2a03")
    shell("input", "text", "new")
    active_editor("Note2a03new")
    tap("保存")
    find("Note2a03new")
    tap("返回")
    find("Note2a03new")
    print("PASS Markdown library, persisted edits, rotation and cursor", flush=True)
    tap("搜索笔记")
    active_editor()
    shell("input", "text", "note2a")
    find("Note2a03new")
    rotate(1)
    active_editor("note2a", rotation=1)
    found = find("Note2a03new", rotation=1)
    _, top, _, bottom = map(int, re.findall(r"\d+", found["bounds"]))
    check(bottom-top > 20, "Markdown search results not visible with keyboard")
    rotate(0)
    active_editor("note2a", rotation=0)
    tap("关闭搜索")
    find("笔记分类")
    print("PASS Markdown search results in landscape, query survived rotation", flush=True)

    tap("切换笔记库")
    tap("设为默认库")
    tap("设为默认")
    wait_node("default Markdown library", lambda n: "本机 Markdown · " in n["text"] and n["text"].endswith(" · 默认"))
    shell("am", "force-stop", APP)
    launch_app()
    find("Note2a03new")
    for action, extra, text in (("SEND", "TEXT", "Quartz806"), ("PROCESS_TEXT", "PROCESS_TEXT", "Oak389")):
        start("CaptureActivity", "-a", "android.intent.action." + action, "-t", "text/plain",
              "--es", "android.intent.extra." + extra, text)
        active_editor(text)
        tap("保存")
        find(text)
    tap("切换笔记库")
    tap("打开小记")
    find("InkZ430")
    find("Orbit195\n\nPine201")
    print("PASS explicit default, restart, isolated shares and return to Yuque", flush=True)


def main():
    check(re.fullmatch(r"emulator-\d+", SERIAL), "Set ANDROID_SERIAL to a dedicated phone emulator")
    check(APK.is_file() and SDK.is_absolute(), "Set ANDROID_HOME and build :app:assembleDebug first")
    info = run(SDK / "build-tools/35.0.0/aapt", "dump", "badging", APK)
    check(info.startswith("package: name='" + APP + "'") and "application-debuggable" in info,
          "Expected a Notes Test debug APK")
    check(shell("getprop", "ro.kernel.qemu") == "1" and shell("am", "get-current-user") == "0"
          and shell("pm", "list", "users").count("UserInfo{") == 1, "Need a single-user emulator")
    packages = shell("pm", "list", "packages", "-u", APP).splitlines()
    check("package:" + APP not in packages, "Notes Test already exists. Use a fresh emulator.")
    digest = hashlib.sha256(APK.read_bytes()).hexdigest()
    old = {k: shell("settings", "get", "system", k) for k in ("user_rotation", "accelerometer_rotation")}
    check("Success" in adb("install", APK), "Installation failed")
    check(installed_hash() == digest, "Refusing to use an unexpected package")
    try:
        smoke()
        markdown_smoke()
    finally:
        for name, value in old.items():
            setting(name, value)
        shell("rm", "-f", DUMP)
        check(installed_hash() == digest, "Refusing to remove a changed package")
        check("Success" in adb("uninstall", APP), "Failed to remove temporary UI test app")


if __name__ == "__main__":
    main()
