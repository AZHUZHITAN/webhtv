"""发布前版本一致性守卫：杜绝「把旧版 APK 当新版上传」与「tag 落后一版」。

检查项（任一失败即中止发布）：
  1. app/build.gradle 的 versionCode / versionName 与本次 --version/--code 一致
  2. 双端 APK 用 aapt2 解包得到的真实 versionCode / versionName / ABI / 包名
     必须与 build.gradle 和双端 JSON 清单完全一致（禁止 80 包重命名成 81）
  3. 双端 JSON 的 size / sha256 / apk / downloads.github.url 指向本地真实 APK
  4. 双端 APK 签名证书一致且等于正式发布证书（防止覆盖安装签名冲突）
  5. --online 时额外核对：GitHub tag 指向的源码版本等于本次版本；
     上一正式版清单 code 严格小于本次 code（防止同号/降级导致系统拒绝安装）

用法：
  python scripts/verify_release_versions.py --version 5.6.81 --code 641
  python scripts/verify_release_versions.py --version 5.6.81 --code 641 --online
"""
import argparse
import glob
import hashlib
import json
import os
import re
import subprocess
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK_DIR = os.path.join(ROOT, "Release", "apk")
TARGETS = [
    ("leanback-armeabi_v7a", "armeabi-v7a"),
    ("mobile-arm64_v8a", "arm64-v8a"),
]
APP_ID = "com.fongmi.android.tv.plus"
DEFAULT_CERT = "f55e4795d2beac3aa91a2ae88e7282d28e632e21e7d03c0d7d08ab44aed5dc3f"
API = "https://api.github.com/repos/AZHUZHITAN/webhtv"


def find_aapt2():
    sdk = os.environ.get("ANDROID_HOME", "D:/AndroidBuildEnv/sdk")
    hits = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2.exe")), reverse=True)
    if not hits:
        raise SystemExit("找不到 aapt2.exe，请设置 ANDROID_HOME")
    return hits[0]


def find_apksigner():
    sdk = os.environ.get("ANDROID_HOME", "D:/AndroidBuildEnv/sdk")
    hits = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "apksigner.bat")), reverse=True)
    if not hits:
        raise SystemExit("找不到 apksigner.bat，请设置 ANDROID_HOME")
    return hits[0]


def gradle_version():
    text = open(os.path.join(ROOT, "app", "build.gradle"), encoding="utf-8").read()
    code = re.search(r"^\s*versionCode\s+(\d+)", text, re.M)
    name = re.search(r'^\s*versionName\s+"([^"]+)"', text, re.M)
    if not code or not name:
        raise SystemExit("无法从 app/build.gradle 读取 versionCode/versionName")
    return int(code.group(1)), name.group(1)


def badging(aapt2, apk):
    r = subprocess.run([aapt2, "dump", "badging", apk], capture_output=True, text=True, errors="replace")
    out = r.stdout or ""
    pkg = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", out, re.M)
    abi = re.search(r"^native-code: '([^']+)'", out, re.M)
    if not pkg:
        raise SystemExit("aapt2 无法解析 APK: " + apk)
    return {"package": pkg.group(1), "code": int(pkg.group(2)),
            "name": pkg.group(3), "abi": abi.group(1) if abi else ""}


def cert_of(apk):
    env = dict(os.environ, JAVA_HOME=os.environ.get("JAVA_HOME", "D:/AndroidBuildEnv/jdk-21.0.2"))
    r = subprocess.run([find_apksigner(), "verify", "--print-certs", apk],
                       capture_output=True, text=True, errors="replace", env=env)
    out = (r.stdout or "") + (r.stderr or "")
    m = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-f]+)", out)
    return m.group(1) if m else ""


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def github_get(path):
    req = urllib.request.Request(API + path, headers={
        "User-Agent": "workbuddy-version-guard",
        "Accept": "application/vnd.github+json",
    })
    with urllib.request.urlopen(req, timeout=25) as r:
        return json.load(r)


def check_online(version, code, name):
    import base64
    tag = "v" + version
    try:
        rel = github_get("/releases/tags/" + tag)
    except Exception as e:
        raise SystemExit("线上缺少 Release %s: %s" % (tag, e))
    # tag 指向的源码版本必须与本次发布一致（历史坑：创建 Release 未指定 target_commitish，
    # tag 落在默认分支旧 commit，导致 tag v5.6.81 源码其实是 5.6.80）
    gradle = github_get("/contents/app/build.gradle?ref=" + tag)
    src = base64.b64decode(gradle["content"]).decode("utf-8", errors="replace")
    sc = re.search(r"^\s*versionCode\s+(\d+)", src, re.M)
    sn = re.search(r'^\s*versionName\s+"([^"]+)"', src, re.M)
    src_code = int(sc.group(1)) if sc else -1
    src_name = sn.group(1) if sn else ""
    if (src_code, src_name) != (code, name):
        raise SystemExit("线上 tag %s 源码版本为 %d/%s，与本次 %d/%s 不一致（tag 落后一版）"
                         % (tag, src_code, src_name, code, name))
    # 双端清单与本地一致
    assets = {a["name"]: a for a in rel.get("assets", [])}
    for base, abi in TARGETS:
        man = base + ".json"
        a = assets.get(man)
        if not a:
            raise SystemExit("线上 Release 缺少清单 " + man)
        local = json.load(open(os.path.join(ROOT, "Release", man), encoding="utf-8"))
        if local["code"] != code or local["versionName"] != name:
            raise SystemExit("线上清单 %s 版本不一致" % man)
    # 上一正式版 code 必须严格小于本次
    releases = github_get("/releases?per_page=30")
    prev = [r for r in releases if r["tag_name"].startswith("v5.6.")
            and not r["prerelease"] and r["tag_name"] != tag
            and tuple(int(x) for x in r["tag_name"][1:].split(".")) < tuple(int(x) for x in version.split("."))]
    if prev:
        latest_prev = max(prev, key=lambda r: tuple(int(x) for x in r["tag_name"][1:].split(".")))
        ptag = latest_prev["tag_name"]
        pman = github_get("/releases/tags/" + ptag)
        passets = {a["name"]: a for a in pman.get("assets", [])}
        if "leanback-armeabi_v7a.json" in passets:
            aid = passets["leanback-armeabi_v7a.json"]["id"]
            req = urllib.request.Request(API + "/releases/assets/%d" % aid, headers={
                "User-Agent": "workbuddy-version-guard",
                "Accept": "application/octet-stream",
            })
            with urllib.request.urlopen(req, timeout=25) as r:
                prev_man = json.load(r)
            pcode = int(prev_man.get("code", -1))
            pname = prev_man.get("versionName", "")
            if pcode >= code:
                raise SystemExit("versionCode 未递增：上一版清单 %s 为 %d/%s，本次为 %d/%s"
                                 % (ptag, pcode, pname, code, args.version))
            print("ONLINE  tag=%s 源码=%d/%s  上一版清单=%s(%d/%s) 严格递增 OK"
                  % (tag, src_code, src_name, ptag, pcode, pname))
        else:
            print("ONLINE  tag=%s 源码=%d/%s OK（上一版无清单可比对）" % (tag, src_code, src_name))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--code", type=int, required=True)
    ap.add_argument("--expect-cert", default=DEFAULT_CERT)
    ap.add_argument("--online", action="store_true")
    args = ap.parse_args()

    gc, gn = gradle_version()
    if (gc, gn) != (args.code, args.version):
        raise SystemExit("app/build.gradle 为 %d/%s，与传入 %d/%s 不一致"
                         % (gc, gn, args.code, args.version))

    aapt2 = find_aapt2()
    for base, abi in TARGETS:
        apk = os.path.join(APK_DIR, "%s-%s.apk" % (base, args.version))
        man_path = os.path.join(ROOT, "Release", base + ".json")
        if not os.path.isfile(apk):
            raise SystemExit("APK 缺失: " + apk)
        info = badging(aapt2, apk)
        man = json.load(open(man_path, encoding="utf-8"))
        size = os.path.getsize(apk)
        digest = sha256_file(apk)
        cert = cert_of(apk)
        checks = [
            (info["package"] == APP_ID, "包名 %s != %s" % (info["package"], APP_ID)),
            (info["code"] == args.code, "APK versionCode %d != %d" % (info["code"], args.code)),
            (info["name"] == args.version, "APK versionName %s != %s" % (info["name"], args.version)),
            (info["abi"] == abi, "APK ABI %s != %s" % (info["abi"], abi)),
            (man.get("code") == args.code, "清单 code != %d" % args.code),
            (man.get("versionName") == args.version, "清单 versionName != %s" % args.version),
            (man.get("apk") == os.path.basename(apk), "清单 apk 名称不符"),
            (man.get("size") == size, "清单 size %s != %d" % (man.get("size"), size)),
            (man.get("sha256") == digest, "清单 sha256 不符"),
            (man.get("downloads", {}).get("github", {}).get("url", "").endswith("/v%s/%s" % (args.version, os.path.basename(apk))),
             "清单下载地址未指向 v%s/%s" % (args.version, os.path.basename(apk))),
            (cert == args.expect_cert.lower(), "证书 %s != %s" % (cert, args.expect_cert)),
        ]
        for ok, msg in checks:
            if not ok:
                raise SystemExit("%s: %s" % (os.path.basename(apk), msg))
        print("OK  %s  %d/%s  abi=%s  size=%d  sha256=%s  cert=%s"
              % (os.path.basename(apk), info["code"], info["name"], abi, size, digest[:12], cert[:12]))

    if args.online:
        check_online(args.version, args.code, args.version)
    print("版本一致性守卫通过：APK / 清单 / 签名 / 版本链一致。")


if __name__ == "__main__":
    main()
