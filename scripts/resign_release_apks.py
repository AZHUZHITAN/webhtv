"""用 release 密钥给 Release/apk 下的双端 APK 重新签名（不重编译）。

背景：本机缺少 local.properties 时 release 构建会回退成 debug 签名，
导致线上包与用户已安装的正式签名版本无法覆盖安装（系统提示“更新包或签名与当前应用不匹配”）。

用法（口令只经环境变量传入，不落盘、不进日志）：
  WEBHTV_KEYSTORE_PASSWORD=xxx python scripts/resign_release_apks.py \
      --version 5.6.81 --alias <keyAlias> [--keystore C:/Users/AZHUZHITAN/tv-release.keystore]

流程：
  1. 用 keytool 校验密钥库证书指纹是否等于 --expect-sha256（默认 v5.6.80 正式证书指纹）
  2. 从 --source-dir（默认 build/_verify/unsigned）取原始 APK，用 apksigner 重新签名后写回 Release/apk
  3. 用 apksigner/aapt2/zipalign 复核证书指纹、版本号与对齐
"""
import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RELEASE_APK = os.path.join(ROOT, "Release", "apk")
KEYTOOL = r"D:\AndroidBuildEnv\jdk-21.0.2\bin\keytool.exe"
APKSIGNER = r"D:\AndroidBuildEnv\sdk\build-tools\36.0.0\apksigner.bat"
AAPT2 = r"D:\AndroidBuildEnv\sdk\build-tools\36.0.0\aapt2.exe"
ZIPALIGN = r"D:\AndroidBuildEnv\sdk\build-tools\36.0.0\zipalign.exe"
ENV_JAVA = dict(os.environ, JAVA_HOME="D:/AndroidBuildEnv/jdk-21.0.2")

# v5.6.80 / v5.6.79 线上包所用正式证书的 SHA-256（DER 摘要）
DEFAULT_EXPECT = "f55e4795d2beac3aa91a2ae88e7282d28e632e21e7d03c0d7d08ab44aed5dc3f"


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, **kw):
    return subprocess.run(cmd, capture_output=True, text=True, errors="replace", env=ENV_JAVA, **kw)


def keystore_cert(keystore, password):
    r = run([KEYTOOL, "-list", "-v", "-keystore", keystore, "-storepass", password])
    out = (r.stdout or "") + (r.stderr or "")
    if "password was incorrect" in out:
        raise SystemExit("密钥库口令不正确")
    m = re.search(r"SHA256:\s*([0-9A-F:]+)", out)
    aliases = re.findall(r"Alias name:\s*(\S+)", out)
    return (m.group(1).replace(":", "").lower() if m else ""), aliases


def apk_cert(apk):
    r = run([APKSIGNER, "verify", "--print-certs", apk])
    out = (r.stdout or "") + (r.stderr or "")
    m = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-f]+)", out)
    return m.group(1) if m else ""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--alias", required=True)
    ap.add_argument("--keystore", default=r"C:\Users\AZHUZHITAN\tv-release.keystore")
    ap.add_argument("--expect-sha256", default=DEFAULT_EXPECT)
    ap.add_argument("--source-dir", default=os.path.join(ROOT, "build", "_verify", "unsigned"))
    args = ap.parse_args()

    password = os.environ.get("WEBHTV_KEYSTORE_PASSWORD", "")
    if not password:
        raise SystemExit("缺少环境变量 WEBHTV_KEYSTORE_PASSWORD（口令不落盘）")

    cert, aliases = keystore_cert(args.keystore, password)
    print("keystore cert sha256 =", cert)
    print("keystore aliases      =", aliases)
    if cert != args.expect_sha256.lower():
        raise SystemExit("密钥库证书指纹与线上正式证书不一致，终止（避免再次签错）")

    targets = [
        ("leanback-armeabi_v7a-%s.apk" % args.version, "leanback-armeabi_v7a-%s.apk" % args.version),
        ("mobile-arm64_v8a-%s.apk" % args.version, "mobile-arm64_v8a-%s.apk" % args.version),
    ]
    for asset, source_name in targets:
        src = os.path.join(args.source_dir, source_name)
        if not os.path.isfile(src):
            raise SystemExit("缺少原始 APK：%s" % src)
        dst = os.path.join(RELEASE_APK, asset)
        tmp = dst + ".resigned"
        r = run([APKSIGNER, "sign", "--ks", args.keystore, "--ks-key-alias", args.alias,
                 "--ks-pass", "pass:" + password, "--key-pass", "pass:" + password,
                 "--v4-signing-enabled", "false",
                 "--out", tmp, src])
        if r.returncode != 0 or not os.path.isfile(tmp):
            raise SystemExit("签名失败：%s" % ((r.stdout or "") + (r.stderr or ""))[:400])
        got = apk_cert(tmp)
        if got != args.expect_sha256.lower():
            os.remove(tmp)
            raise SystemExit("重签后证书指纹不符：%s" % got)
        bad = run([AAPT2, "dump", "badging", tmp]).stdout.splitlines()[:1]
        align = run([ZIPALIGN, "-c", "-v", "4", tmp])
        if align.returncode != 0:
            os.remove(tmp)
            raise SystemExit("zipalign 校验失败")
        shutil.move(tmp, dst)
        print("signed %s  size=%d  sha256=%s  badging=%s" %
              (asset, os.path.getsize(dst), sha256(dst), (bad or [""])[0].strip()))


if __name__ == "__main__":
    main()
