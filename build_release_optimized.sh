#!/usr/bin/env bash
# 低配机器（4 逻辑核 / 2 物理核 / 8GB）优化构建脚本
# 用法：bash build_release_optimized.sh [--no-skip-lint] [--no-stable] [--keep-daemon]
# 默认：跳过 release lintVital（不影响 APK 内容与签名）+ 固定 BUILD_TIME（源码未变时可命中
# 增量缓存，两次 R8 直接 UP-TO-DATE）+ 串行编译 + 结束时停止 Gradle daemon 释放内存。
# 首次编译仍会全量跑 R8，之后重复编译秒级完成。
# 正式出包若要真实构建时间戳，加 --no-stable 并跑一次全量编译。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ANDROID_HOME="${ANDROID_HOME:-D:/AndroidBuildEnv/sdk}"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
JAVA_HOME="${JAVA_HOME:-D:/AndroidBuildEnv/jdk-21.0.2}"
GRADLE_USER_HOME="${GRADLE_USER_HOME:-C:/Users/AZHUZHITAN/.gradle}"
# 限制 CMake/Ninja 的并行编译进程数，避免与 Gradle/R8 争抢 CPU 与内存
CMAKE_BUILD_PARALLEL_LEVEL="${CMAKE_BUILD_PARALLEL_LEVEL:-2}"
export ANDROID_HOME ANDROID_SDK_ROOT JAVA_HOME GRADLE_USER_HOME CMAKE_BUILD_PARALLEL_LEVEL
# Chaquopy 固定 Python 3.10；外层 PYTHONPATH 守卫会误拦 pip 清理临时头文件，仅对本构建进程解除
PY310="/c/Users/AZHUZHITAN/AppData/Local/Programs/Python/Python310"
[ -d "$PY310" ] && export PATH="$PY310:$PATH"
unset PYTHONPATH
# 统一的 Python 解释器（仅标准库脚本用）
PY="$(command -v python 2>/dev/null || true)"
[ -z "$PY" ] && PY="/c/Users/AZHUZHITAN/AppData/Local/Programs/Python/Python310/python.exe"

SKIP_LINT=true
STABLE_BUILD=true
KEEP_DAEMON=false
SIGN_REQUIRED=false
for arg in "$@"; do
  case "$arg" in
    --no-skip-lint) SKIP_LINT=false ;;
    --no-stable)    STABLE_BUILD=false ;;
    --keep-daemon)  KEEP_DAEMON=true ;;
    --require-signing) SIGN_REQUIRED=true ;;
  esac
done

# 签名守卫：AGP 默认取“当前登录账户”的 ~/.android/debug.keystore；本机两个账户的
# debug.keystore 证书不同，必须在构建后统一重签到发布证书（见下方 PUBLISH_KEYSTORE）。
# --require-signing：找不到发布 keystore 时直接中止，不产出不可覆盖安装的包。
signing_configured() {
  local lp="$ROOT_DIR/local.properties"
  [ -f "$lp" ] || return 1
  grep -qE '^[[:space:]]*storeFile[[:space:]]*=' "$lp" || return 1
  grep -qE '^[[:space:]]*keyAlias[[:space:]]*=' "$lp" || return 1
  grep -qE '^[[:space:]]*storePassword[[:space:]]*=' "$lp" || return 1
  return 0
}
PUBLISH_KEYSTORE_CANDIDATE="${PUBLISH_KEYSTORE:-C:/Users/AZHUZHITAN/.android/debug.keystore}"
if signing_configured; then
  SIGN_STATE="release(local.properties)"
elif [ -f "$PUBLISH_KEYSTORE_CANDIDATE" ]; then
  SIGN_STATE="re-sign(publish-cert)"
else
  SIGN_STATE="debug-fallback"
  if [ "$SIGN_REQUIRED" = "true" ]; then
    echo "ERROR: 找不到发布 keystore（$PUBLISH_KEYSTORE_CANDIDATE），拒绝出包。"
    exit 1
  fi
  echo "WARNING: 既无 local.properties 签名配置，也找不到发布 keystore，产物将带当前账户的 debug 证书。"
fi

LOG="D:/AndroidBuildEnv/build_optimized_$(date +%Y%m%d_%H%M%S).log"

echo "Building with: JAVA_HOME=$JAVA_HOME  skipLint=$SKIP_LINT  stableBuild=$STABLE_BUILD  signing=$SIGN_STATE"
echo "Resource caps: Gradle workers=1  R8 workers=1  CMake jobs=$CMAKE_BUILD_PARALLEL_LEVEL  daemon idle=60s"
echo "Log: $LOG"

# 无论构建成功或失败，结束时都停止 daemon，避免「OpenJDK Platform binary」常驻 3GB+
cleanup() {
  if [ "$KEEP_DAEMON" != "true" ]; then
    (cd "$ROOT_DIR" && ./gradlew --stop >/dev/null 2>&1) || true
    echo "=== Gradle daemon stopped (RAM released) ==="
  fi
}
trap cleanup EXIT

ARGS=(--console=plain)
[ "$SKIP_LINT" = "true" ] && ARGS+=("-PskipLint=true")
# 必须显式传 false：gradle.properties 里 stableBuild=true 会覆盖“缺省”，
# 少了这一条 --no-stable 不会真的重跑 R8（历史坑：命令加了但产物仍 UP-TO-DATE）。
if [ "$STABLE_BUILD" = "true" ]; then
  ARGS+=("-PstableBuild=true")
else
  ARGS+=("-PstableBuild=false")
fi

cd "$ROOT_DIR"
./gradlew "${ARGS[@]}" \
    assembleLeanbackArmeabi_v7aRelease \
    assembleMobileArm64_v8aRelease 2>&1 | tee "$LOG"

echo "=== Result ==="
grep -E "BUILD SUCCESSFUL|BUILD FAILED|OutOfMemory" "$LOG" | tail -n 5

# === 发布签名身份（与线上 v5.6.39~v5.6.80 同一张证书）===
# AGP 默认取「当前登录 Windows 账户」下的 ~/.android/debug.keystore；
# 本机有 AZHUZHITAN 与 副本2 两个账户，两份 debug.keystore 证书不同
# （AZHUZHITAN=f55e4795…dc3f 即线上正式证书，副本2=ec789a8b… 即错误证书），
# 因此构建后统一用发布 keystore 重签，并强制校验证书指纹，避免用户无法覆盖安装。
PUBLISH_KEYSTORE="${PUBLISH_KEYSTORE:-C:/Users/AZHUZHITAN/.android/debug.keystore}"
PUBLISH_KEY_ALIAS="${PUBLISH_KEY_ALIAS:-androiddebugkey}"
PUBLISH_KEY_PASSWORD="${PUBLISH_KEY_PASSWORD:-android}"
PUBLISH_CERT_SHA256="${PUBLISH_CERT_SHA256:-f55e4795d2beac3aa91a2ae88e7282d28e632e21e7d03c0d7d08ab44aed5dc3f}"

# === 编译后按版本号命名归档 Release 双端 APK ===
# AGP 的 copy 任务产出的是无版本号文件名（leanback-armeabi_v7a.apk），这里统一改名为
# <flavor>-<abi>-<version>.apk，避免后续还要手动搬运，也避免被下面的清理逻辑删掉。
VERSION="$(sed -n 's/^        versionName "\(.*\)"$/\1/p' app/build.gradle | head -n 1)"
if [ -n "$VERSION" ]; then
  for base in leanback-armeabi_v7a mobile-arm64_v8a; do
    src="Release/apk/${base}.apk"
    dst="Release/apk/${base}-${VERSION}.apk"
    if [ -f "$src" ]; then
      # 始终覆盖：本次构建产物比旧版本化文件新（重编译后必须换新，否则发布的是陈旧包）
      cp -f "$src" "$dst" && echo "=== Archived $dst ($(stat -c%s "$dst") bytes) ==="
    fi
  done

  # === 统一重签到发布证书（本地 keystore 保留，不上传、不删除）===
  SIGN_SRC="$ROOT_DIR/build/_verify/unsigned-$VERSION"
  mkdir -p "$SIGN_SRC"
  for base in leanback-armeabi_v7a mobile-arm64_v8a; do
    [ -f "Release/apk/${base}-${VERSION}.apk" ] && cp -f "Release/apk/${base}-${VERSION}.apk" "$SIGN_SRC/"
  done
  if [ -f "$PUBLISH_KEYSTORE" ]; then
    echo "=== Re-sign to publish certificate ($PUBLISH_KEY_ALIAS) ==="
    WEBHTV_KEYSTORE_PASSWORD="$PUBLISH_KEY_PASSWORD" \
      "$PY" scripts/resign_release_apks.py --version "$VERSION" --alias "$PUBLISH_KEY_ALIAS" \
        --keystore "$PUBLISH_KEYSTORE" --expect-sha256 "$PUBLISH_CERT_SHA256" --source-dir "$SIGN_SRC"
  else
    echo "WARNING: 未找到发布 keystore：$PUBLISH_KEYSTORE（跳过重签，产物将带当前账户的 debug 证书）"
  fi

  # === 签名指纹闸门：不符则构建视为失败（防止再次发布无法覆盖安装的包）===
  "$PY" scripts/check_release_signature.py --version "$VERSION" --expect-sha256 "$PUBLISH_CERT_SHA256" \
    || { echo "ERROR: 签名证书不符合发布证书，构建结果不可发布。"; exit 1; }
fi

# === 编译后自动清理旧的编译产物 ===
# 只清 Debug 变体、lint 产物与历史日志；保留两个 release 变体的增量缓存，
# 这样下次重复编译仍可命中 UP-TO-DATE，不会拖慢后续构建。
cd "$ROOT_DIR"
if [ -d app/build ]; then
    find app/build/intermediates -maxdepth 2 -type d \( -iname "*debug*" -o -iname "*lint*" \) -prune -exec rm -rf {} + 2>/dev/null || true
    rm -rf app/build/intermediates/lint* app/build/tmp/lint* app/build/outputs/logs 2>/dev/null || true
    echo "=== Cleaned old artifacts (debug/lint) ==="
fi
# 历史构建日志只保留最近 3 份
ls -t D:/AndroidBuildEnv/build_optimized_*.log 2>/dev/null | tail -n +4 | xargs -r rm -f 2>/dev/null || true

# === 编译成功后清理 Release 目录中的旧源码压缩包与旧版本 APK ===
# 只保留当前版本号对应的产物：webhtv-<当前版本>-plus-source.zip 与
# *-<当前版本>.apk（仅保留带版本号的两份 APK，用户约定）；未加版本号的
# APK 与其余历史版本的 zip / 版本化 APK 一律删除。
VERSION="$(sed -n 's/^        versionName "\(.*\)"$/\1/p' app/build.gradle | head -n 1)"
if [ -n "$VERSION" ]; then
    echo "=== Cleaning old Release bundles / APKs (keep $VERSION) ==="
    # 旧源码压缩包
    find Release -maxdepth 1 -type f -name 'webhtv-*-plus-source.zip' \
        ! -name "webhtv-$VERSION-plus-source.zip" -print -delete 2>/dev/null || true
    # 旧版本化 APK + 未加版本号的 APK（发布只保留带版本号的当前版本）
    find Release/apk -maxdepth 1 -type f -name '*.apk' \
        ! -name "*-$VERSION.apk" -print -delete 2>/dev/null || true
    echo "=== Release cleanup done ==="
fi
