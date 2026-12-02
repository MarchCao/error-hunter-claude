#!/usr/bin/env bash
# 交付检查：对**同一个 APK 文件**依次做
#   1) SHA-256；
#   2) apksigner verify --print-certs（Build Tools 版本固定，与 app/build.gradle.kts 的 buildToolsVersion 一致）；
#   3) aapt2 dump badging 读取包名 / versionCode / versionName；
#   4) 与期望值比较；按签名类型检查公开测试密钥的使用是否合规。
# 任何一步失败都以非零退出码结束（CI 因此失败）——这里没有 `|| true`，也不吞错误。
#
# 用法：
#   scripts/verify-apk.sh --apk X.apk --kind debug|release|release-unsigned \
#       --package P --version-name V --version-code C [--sha256 HEX] [--out DIR]
#
# kind=debug             必须以仓库内公开测试密钥签名，且包名以 .debug 结尾。
# kind=release           必须验签通过，且签名证书 ≠ 公开测试密钥，包名不得以 .debug 结尾。
# kind=release-unsigned  必须「验签失败（未签名）」——没有私有密钥时 release 就不能被签成可安装包。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK=""; KIND=""; EXP_PKG=""; EXP_VN=""; EXP_VC=""; EXP_SHA=""; OUT="$ROOT/build/apk-verification"

while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK="$2"; shift 2 ;;
    --kind) KIND="$2"; shift 2 ;;
    --package) EXP_PKG="$2"; shift 2 ;;
    --version-name) EXP_VN="$2"; shift 2 ;;
    --version-code) EXP_VC="$2"; shift 2 ;;
    --sha256) EXP_SHA="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done
[ -f "$APK" ] || { echo "FAIL: 找不到 APK：$APK" >&2; exit 1; }
case "$KIND" in debug|release|release-unsigned) ;; *) echo "FAIL: --kind 必须是 debug|release|release-unsigned" >&2; exit 2 ;; esac
[ -n "$EXP_PKG" ] && [ -n "$EXP_VN" ] && [ -n "$EXP_VC" ] || { echo "FAIL: 必须给出 --package/--version-name/--version-code" >&2; exit 2; }

mkdir -p "$OUT"
REPORT="$OUT/apk-verification-$KIND.txt"
: > "$REPORT"
say() { echo "$*" | tee -a "$REPORT"; }
fail() { say "FAIL: $*"; say "RESULT: FAIL"; exit 1; }

BT_VERSION="$(grep -oE 'buildToolsVersion = "[^"]+"' "$ROOT/app/build.gradle.kts" | sed -E 's/.*"([^"]+)"/\1/')"
[ -n "$BT_VERSION" ] || fail "app/build.gradle.kts 里没有固定 buildToolsVersion"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$SDK" ] || fail "没有设置 ANDROID_HOME"
BT="$SDK/build-tools/$BT_VERSION"
APKSIGNER="$BT/apksigner"; AAPT2="$BT/aapt2"
[ -x "$APKSIGNER" ] || fail "缺少 $APKSIGNER（需要 build-tools;$BT_VERSION）"
[ -x "$AAPT2" ] || fail "缺少 $AAPT2（需要 build-tools;$BT_VERSION）"

say "APK: $APK"
say "build-tools: $BT_VERSION"
SHA="$(sha256sum "$APK" | cut -d' ' -f1)"
say "sha256: $SHA"
if [ -n "$EXP_SHA" ] && [ "$EXP_SHA" != "$SHA" ]; then fail "SHA-256 与期望不一致：期望 $EXP_SHA，实际 $SHA"; fi

# ---- 包名 / 版本：来自同一个 APK 的 badging ----
BADGING="$("$AAPT2" dump badging "$APK")" || fail "aapt2 dump badging 失败"
PKG_LINE="$(printf '%s\n' "$BADGING" | grep -m1 '^package:')" || fail "badging 里没有 package 行"
say "$PKG_LINE"
# 只在以 "package: " 开头的那一行里按「完整属性名」取值；属性名前必须是行首的 "package: " 或空格，
# 因此 platformBuildVersionName / compileSdkVersionCodename 之类以 name=/Name= 结尾的属性不会被误匹配。
pkg_attr() {
  printf '%s\n' "$PKG_LINE" | grep -oE "(^package: | )$1='[^']*'" | head -1 | sed -E "s/^.*$1='([^']*)'.*$/\1/"
}
printf '%s\n' "$BADGING" > "$OUT/badging-$KIND.txt"
GOT_PKG="$(pkg_attr name)"
GOT_VC="$(pkg_attr versionCode)"
GOT_VN="$(pkg_attr versionName)"
[ -n "$GOT_PKG" ] && [ -n "$GOT_VC" ] && [ -n "$GOT_VN" ] || fail "无法从 package 行解析包名/版本：$PKG_LINE"
[ "$GOT_PKG" = "$EXP_PKG" ] || fail "包名不一致：期望 $EXP_PKG，实际 $GOT_PKG"
[ "$GOT_VC" = "$EXP_VC" ] || fail "versionCode 不一致：期望 $EXP_VC，实际 $GOT_VC"
[ "$GOT_VN" = "$EXP_VN" ] || fail "versionName 不一致：期望 $EXP_VN，实际 $GOT_VN"
say "package/versionCode/versionName 与期望一致"

# ---- 公开测试密钥的证书指纹（来自仓库内 app/debug.keystore）----
PUBLIC_SHA="$(keytool -list -v -keystore "$ROOT/app/debug.keystore" -storepass android -alias androiddebugkey 2>/dev/null \
  | grep -m1 'SHA256:' | sed -E 's/.*SHA256:[[:space:]]*//' | tr -d ':' | tr 'A-F' 'a-f')"
[ -n "$PUBLIC_SHA" ] || fail "读不出公开测试密钥的证书指纹"
say "公开测试密钥证书 SHA-256: $PUBLIC_SHA"

# ---- 验签 ----
set +e
SIG_OUT="$("$APKSIGNER" verify --verbose --print-certs "$APK" 2>&1)"
SIG_RC=$?
set -e
printf '%s\n' "$SIG_OUT" >> "$REPORT"
printf '%s\n' "$SIG_OUT"

if [ "$KIND" = "release-unsigned" ]; then
  [ "$SIG_RC" -ne 0 ] || fail "没有私有密钥的 release 包居然验签通过——签名策略被破坏"
  case "$GOT_PKG" in *.debug) fail "release 包名不得以 .debug 结尾" ;; esac
  say "OK: release 包未签名（apksigner 退出码 $SIG_RC），不能被安装为正式版"
  say "RESULT: PASS"
  exit 0
fi

[ "$SIG_RC" -eq 0 ] || fail "apksigner verify 失败（退出码 $SIG_RC）"
printf '%s\n' "$SIG_OUT" | grep -q '^Verifies' || fail "apksigner 没有输出 Verifies"
SIGNERS="$(printf '%s\n' "$SIG_OUT" | sed -nE 's/^Number of signers: *([0-9]+).*/\1/p' | head -1)"
[ "$SIGNERS" = "1" ] || fail "签名者数量应为 1，实际 ${SIGNERS:-未知}"
CERT_SHA="$(printf '%s\n' "$SIG_OUT" | sed -nE 's/^Signer #1 certificate SHA-256 digest: *([0-9a-fA-F]+).*/\1/p' | head -1 | tr 'A-F' 'a-f')"
[ -n "$CERT_SHA" ] || fail "没有读到签名证书 SHA-256（apksigner --print-certs 输出异常）"
say "APK 签名证书 SHA-256: $CERT_SHA"

case "$KIND" in
  debug)
    case "$GOT_PKG" in *.debug) ;; *) fail "debug 测试包的包名必须以 .debug 结尾，实际 $GOT_PKG" ;; esac
    [ "$CERT_SHA" = "$PUBLIC_SHA" ] || fail "debug 测试包应使用公开测试密钥，实际证书不同"
    say "OK: 测试包使用公开测试密钥（仅限测试，不得用于家庭正式版）"
    ;;
  release)
    case "$GOT_PKG" in *.debug) fail "正式版包名不得以 .debug 结尾" ;; esac
    [ "$CERT_SHA" != "$PUBLIC_SHA" ] || fail "家庭正式版被公开测试密钥签名——严禁！请改用私有密钥"
    say "OK: 正式版使用非公开密钥签名"
    ;;
esac

SHA2="$(sha256sum "$APK" | cut -d' ' -f1)"
[ "$SHA" = "$SHA2" ] || fail "检查过程中 APK 被改动"
say "RESULT: PASS"
