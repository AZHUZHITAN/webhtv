"""重签 APK 后刷新 Release 下双端更新 JSON 的 size/sha256（不动版本、描述与 changelog）。

用法：python scripts/refresh_release_json_digest.py --version 5.6.81
"""
import argparse
import hashlib
import json
import os
from collections import OrderedDict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RELEASE = os.path.join(ROOT, "Release")
APK_DIR = os.path.join(RELEASE, "apk")

TARGETS = [
    ("leanback-armeabi_v7a.json", "leanback-armeabi_v7a"),
    ("mobile-arm64_v8a.json", "mobile-arm64_v8a"),
]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    args = ap.parse_args()

    for json_name, base in TARGETS:
        apk = os.path.join(APK_DIR, "%s-%s.apk" % (base, args.version))
        if not os.path.isfile(apk):
            raise SystemExit("缺少 APK：%s" % apk)
        size = os.path.getsize(apk)
        digest = sha256(apk)
        path = os.path.join(RELEASE, json_name)
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f, object_pairs_hook=OrderedDict)
        old = (data.get("size"), data.get("sha256"))
        data["size"] = size
        data["sha256"] = digest
        packages = data.get("packages") or []
        if packages:
            packages[0]["size"] = size
            packages[0]["sha256"] = digest
        with open(path, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print("refreshed %s  size %s -> %d  sha256 %s -> %s" %
              (json_name, old[0], size, (old[1] or "")[:16], digest))


if __name__ == "__main__":
    main()
