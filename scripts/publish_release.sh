#!/usr/bin/env bash
# 正式发布一版 release APK：正式签名 → 签名自检 → 刷新更新清单 → 替换 GitHub Release 资产 → 同步 update-channel。
#
# 用法：
#   bash scripts/publish_release.sh --version 5.6.81 --code 641 [--skip-build]
#
# 前置条件：
#   1. local.properties 需含 storeFile / keyAlias / storePassword（正式密钥，通常是 tv-release.keystore）
#   2. GITHUB_TOKEN 环境变量指向有 contents+releases 权限的令牌
#   3. 默认先跑全量 release + R8 编译；已编译好时用 --skip-build 直接走签名/发布链路
#
# 安全：口令只经环境变量传给签名工具，不落盘、不打印；本地证书与 local.properties 一律保留不上传。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
cd "$ROOT_DIR"

VERSION=""
CODE=""
SKIP_BUILD=false
while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --code) CODE="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=true; shift ;;
    *) echo "未知参数：$1"; exit 1 ;;
  esac
done
[ -n "$VERSION" ] && [ -n "$CODE" ] || { echo "用法：bash scripts/publish_release.sh --version <ver> --code <code> [--skip-build]"; exit 1; }

PY="/c/Users/AZHUZHITAN/AppData/Local/Programs/Python/Python310/python.exe"
[ -x "$PY" ] || PY="python"

# ---------- 1. 编译（release + R8 + 正式签名）----------
if [ "$SKIP_BUILD" != "true" ]; then
  if [ ! -f local.properties ]; then
    echo "ERROR: 缺少 local.properties（storeFile/keyAlias/storePassword），无法产出正式签名包。"
    exit 1
  fi
  echo "=== 1/5 全量 release + R8 编译（正式签名）==="
  bash build_release_optimized.sh --no-stable --require-signing
else
  echo "=== 1/5 跳过编译（--skip-build）==="
fi

# ---------- 2. 签名自检 ----------
echo "=== 2/6 签名自检（必须是正式证书）==="
"$PY" scripts/check_release_signature.py --version "$VERSION"

# ---------- 2.5 版本一致性守卫（防 80 包当 81 传 / 清单错配 / 版本不递增）----------
echo "=== 3/6 版本一致性守卫（APK 实际版本 / 清单 / ABI / 签名）==="
"$PY" scripts/verify_release_versions.py --version "$VERSION" --code "$CODE"

# ---------- 3. 刷新更新清单 size/sha256 ----------
echo "=== 4/6 刷新双端更新清单 ==="
"$PY" scripts/refresh_release_json_digest.py --version "$VERSION"

# ---------- 4. 同步源码 + 替换 Release 资产 + update-channel ----------
echo "=== 5/6 同步分支与 Release 资产 ==="
[ -n "${GITHUB_TOKEN:-}" ] || { echo "ERROR: 缺少 GITHUB_TOKEN 环境变量"; exit 1; }
"$PY" scripts/sync_branch_and_release.py --version "$VERSION" --code "$CODE"

# ---------- 5. 校验 ----------
echo "=== 6/6 本地 + 线上校验 ==="
"$PY" scripts/check_release_signature.py --version "$VERSION"
"$PY" scripts/verify_release_versions.py --version "$VERSION" --code "$CODE" --online
sha256sum Release/apk/*-"$VERSION".apk

# 清理策略：本地签名材料一律保留（keystore / local.properties 都留在本机，不上传）。
# 如需手动清理，自行删除 local.properties 即可；这里默认不动。
if [ -f local.properties ]; then
  echo "提示：本地 local.properties 已保留在 $ROOT_DIR（证书与凭据只在本机，未上传仓库）。"
fi

echo "DONE: https://github.com/AZHUZHITAN/webhtv/releases/tag/v$VERSION"
