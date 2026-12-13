"""
接続中の全端末からセッションを取り込み、機種ごとのフォルダに保存する。

  python ml/pull.py            # 接続中の全端末
  python ml/pull.py a66cc42    # シリアル指定

保存先: data/<メーカー>_<機種>/sessions/<セッションID>/
既にあるセッションは上書き（端末側が正）。
"""
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / "data"
REMOTE = "/storage/emulated/0/Android/data/com.example.touchtest/files/sessions"
ADB = os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe")
if not Path(ADB).exists():
    ADB = "adb"


def adb(*args, serial=None):
    cmd = [ADB] + (["-s", serial] if serial else []) + list(args)
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")


def device_dir_name(serial):
    """meta.json と同じ Build.MANUFACTURER / Build.MODEL から作る"""
    maker = adb("shell", "getprop", "ro.product.manufacturer", serial=serial).stdout.strip()
    model = adb("shell", "getprop", "ro.product.model", serial=serial).stdout.strip()
    return re.sub(r"[^\w.-]+", "-", f"{maker}_{model}")


def connected_serials():
    out = adb("devices").stdout.splitlines()[1:]
    return [l.split()[0] for l in out if l.strip().endswith("device")]


def pull(serial):
    name = device_dir_name(serial)
    dest = DATA / name
    dest.mkdir(parents=True, exist_ok=True)
    if adb("shell", "ls", REMOTE, serial=serial).returncode != 0:
        print(f"{serial} ({name}): セッションなし")
        return
    r = adb("pull", REMOTE, str(dest), serial=serial)
    print(f"{serial} -> data/{name}/sessions : {(r.stdout or r.stderr).strip().splitlines()[-1]}")


def main():
    serials = sys.argv[1:] or connected_serials()
    if not serials:
        print("端末が接続されていません")
        return
    for s in serials:
        pull(s)


if __name__ == "__main__":
    main()
