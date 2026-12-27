#!/usr/bin/env python3
"""Offline v0.3.0 -> current Debug upgrade. Requires an empty AOSP phone emulator with sqlite3."""
import hashlib
from pathlib import Path
import re
import runpy
import sys

ui = runpy.run_path(str(Path(__file__).with_name("test-ui.py")))
app, apk = ui["APP"], ui["APK"]
adb, shell, check = ui["adb"], ui["shell"], ui["check"]
start, tap, find = ui["start"], ui["tap"], ui["find"]
editor, installed_hash = ui["editor"], ui["installed_hash"]


def launcher():
    start("HistoryActivity", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")


def database(name, query):
    check(re.fullmatch(r"capture\.db|markdown-[0-9a-f-]{36}\.db", name), "Unexpected database")
    return shell(f'run-as {app} sqlite3 databases/{name} "{query}"')


def original():
    return database("capture.db", "PRAGMA user_version; SELECT id,created,state,body FROM notes ORDER BY id")


def private_databases():
    return [name for name in shell("run-as", app, "ls", "databases").splitlines()
            if name.startswith("markdown-") and name.endswith(".db")]


def copy_one():
    tap("从本机小记选择复制")
    find("仅复制勾选的本机原文")
    choice = ui["wait_node"]("original pending note", lambda n: n["text"].endswith("Legacy147")
                             and "待发" in n["text"])
    tap(choice["text"])
    tap("预览")
    ui["wait_node"]("one selected", lambda n: "已选 1 篇" in n["text"])
    tap("确认复制")
    find("从本机小记选择复制")


def main():
    check(len(sys.argv) == 2, "Pass a v0.3.0 debug APK signed with the same development key")
    previous = Path(sys.argv[1])
    check(re.fullmatch(r"emulator-\d+", ui["SERIAL"]), "Select a dedicated emulator with ANDROID_SERIAL")
    check(ui["SDK"].is_absolute(), "Set ANDROID_HOME")
    check(shell("getprop", "ro.kernel.qemu") == "1" and shell("am", "get-current-user") == "0" and
          shell("pm", "list", "users").count("UserInfo{") == 1, "Need a single-user emulator")
    check("package:" + app not in shell("pm", "list", "packages", "-u", app).splitlines(),
          "Existing installation, refusing to run")
    check(shell("command -v sqlite3").endswith("sqlite3"), "Use an AOSP image with sqlite3")
    for path in (previous, apk):
        info = ui["run"](ui["SDK"] / "build-tools/35.0.0/aapt", "dump", "badging", path)
        check(info.startswith("package: name='" + app + "'") and "application-debuggable" in info,
              "Expected Notes Test debug APKs")
        if path == previous:
            check("versionName='0.3.0'" in info, "Expected v0.3.0 as the baseline")
    old, new = [hashlib.sha256(path.read_bytes()).hexdigest() for path in (previous, apk)]
    check(old != new, "Expected a different candidate")
    check("Success" in adb("install", previous) and installed_hash() == old, "Could not install baseline")
    try:
        launcher()
        tap("创建小记")
        find("editor")
        shell("input", "text", "Legacy147")
        editor("Legacy147")
        tap("save")
        find("Legacy147")
        tap("创建小记")
        find("editor")
        shell("input", "text", "KeepDraft539")
        editor("KeepDraft539")
        tap("关闭编辑窗口")
        find("继续编辑草稿")
        shell("am", "force-stop", app)
        before = original()
        check(before.startswith("10\n") and before.endswith("|pending|Legacy147") and not private_databases(),
              "Unexpected baseline data")
        check("Success" in adb("install", "-r", apk) and installed_hash() == new, "Upgrade failed")
        launcher()
        find("Legacy147")
        tap("继续编辑草稿")
        editor("KeepDraft539")
        tap("关闭编辑窗口")
        find("继续编辑草稿")
        check(original() == before and not private_databases(), "Silent migration or data change")
        print("PASS v0.3.0 database v10, exact original, pending state and draft after upgrade", flush=True)
        tap("更多选项")
        tap("笔记库与 GitHub")
        find("本机小记与语雀 · 默认")
        tap("新建本机 Markdown 库")
        find("本机 Markdown · 不联网")
        tap("同步与备份")
        copy_one()
        shell("input", "keyevent", "BACK")
        find("Legacy147")
        tap("同步与备份")
        copy_one()
        shell("input", "keyevent", "BACK")
        find("Legacy147")
        library, = private_databases()
        check(database(library, "SELECT count(*) FROM pages; SELECT count(*) FROM imported; "
                      "SELECT count(*) FROM meta WHERE k IN ('binding','credential','batch')") == "1\n1\n0",
              "Duplicate import or unexpected authorization")
        shell("am", "force-stop", app)
        launcher()
        find("Legacy147")
        tap("继续编辑草稿")
        editor("KeepDraft539")
        check(original() == before, "Copy modified the source")
        print("PASS explicit copy, no duplicate or credentials, Yuque still default, source data unchanged", flush=True)
    finally:
        shell("rm", "-f", ui["DUMP"])
        check(installed_hash() in (old, new), "Refusing to remove a changed package")
        check("Success" in adb("uninstall", app), "Failed to remove temporary installation")


if __name__ == "__main__":
    main()
