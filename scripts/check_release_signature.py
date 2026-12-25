"""校验 Release 下双端 APK 的签名证书是否为正式签名（避免线上出现 debug 签名导致无法覆盖安装）。

用法：
  python scripts/check_release_signature.py --version 5.6.81
  python scripts/check_release_signature.py --version 5.6.81 --expect-sha256 <指纹>
"""
import argparse
import os
import re
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK_DIR = os.path.join(ROOT, "Release", "apk")
APKSIGNER = r"D:\AndroidBuildEnv\sdk\build-tools\36.0.0\apksigner.bat"
ENV_JAVA = dict(os.environ, JAVA_HOME="D:/AndroidBuildEnv/jdk-21.0.2")

# 全系列线上正式版本（v5.6.43 起至 v5.6.80）共用的证书指纹
DEFAULT_EXPECT = "f55e4795d2beac3aa91a2ae88e7282d28e632e21e7d03c0d7d08ab44aed5dc3f"

TARGETS = [
    ("leanback-armeabi_v7a", "电视 / 盒子端（armeabi-v7a）"),
    ("mobile-arm64_v8a", "手机 / 盒子端（arm64-v8a）"),
]


def cert_of(apk):
    r = subprocess.run([APKSIGNER, "verify", "--print-certs", apk],
                       capture_output=True, text=True, errors="replace", env=ENV_JAVA)
    out = (r.stdout or "") + (r.stderr or "")
    sha = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-f]+)", out)
    dn = re.search(r"Signer #1 certificate DN:\s*(.+)", out)
    return (sha.group(1) if sha else ""), (dn.group(1).strip() if dn else "")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--expect-sha256", default=DEFAULT_EXPECT)
    args = ap.parse_args()

    ok = True
    for base, label in TARGETS:
        apk = os.path.join(APK_DIR, "%s-%s.apk" % (base, args.version))
        if not os.path.isfile(apk):
            print("MISSING  %s" % apk)
            ok = False
            continue
        sha, dn = cert_of(apk)
        match = sha == args.expect_sha256.lower()
        ok = ok and match
        print("%-9s %s  size=%d  cert=%s  dn=%s" %
              ("OK" if match else "MISMATCH", os.path.basename(apk), os.path.getsize(apk), sha, dn))
    if not ok:
        print("签名校验未通过：出现非正式签名（debug）包，线上会报“更新包或签名与当前应用不匹配”。")
        raise SystemExit(1)
    print("签名校验通过：双端均为正式证书 %s" % args.expect_sha256)


if __name__ == "__main__":
    main()
