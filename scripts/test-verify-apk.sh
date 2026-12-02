#!/usr/bin/env bash
# verify-apk.sh 的回归测试（用假的 apksigner/aapt2，不需要 Android SDK）。
# 夹具：scripts/fixtures/badging-package-line.real.txt 的 package 行逐字取自 CI run 46260432214 的日志
# （当时脚本把包名误取成 15）。该运行没有保存完整 badging，所以夹具只含这一行真实输出；
# 从下一次 CI 起 verify-apk.sh 会把完整 badging 写入证据目录。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
BT="$(grep -oE 'buildToolsVersion = "[^"]+"' "$ROOT/app/build.gradle.kts" | sed -E 's/.*"([^"]+)"/\1/')"
mkdir -p "$T/sdk/build-tools/$BT"
PUB="$(keytool -list -v -keystore "$ROOT/app/debug.keystore" -storepass android -alias androiddebugkey 2>/dev/null \
  | grep -m1 'SHA256:' | sed -E 's/.*SHA256:[[:space:]]*//' | tr -d ':' | tr 'A-F' 'a-f')"
cat > "$T/sdk/build-tools/$BT/aapt2" <<EOT
#!/usr/bin/env bash
cat "\${FAKE_BADGING}"
echo "sdkVersion:'24'"
echo "targetSdkVersion:'34'"
echo "application-label:'x'"
EOT
cat > "$T/sdk/build-tools/$BT/apksigner" <<EOT
#!/usr/bin/env bash
if [ "\${FAKE_SIGN:-ok}" = "unsigned" ]; then echo "ERROR: No signature" >&2; exit 1; fi
echo "Verifies"; echo "Number of signers: 1"
echo "Signer #1 certificate SHA-256 digest: \${FAKE_CERT:-$PUB}"
EOT
chmod +x "$T/sdk/build-tools/$BT"/*
echo dummy > "$T/x.apk"
REAL="$ROOT/scripts/fixtures/badging-package-line.real.txt"
fails=0
check() { # 名称 期望退出码 命令...
  local name="$1" want="$2"; shift 2
  set +e; "$@" >"$T/out.txt" 2>&1; local rc=$?; set -e
  local good=0
  if [ "$want" = nz ]; then [ "$rc" -ne 0 ] && good=1; else [ "$rc" -eq "$want" ] && good=1; fi
  if [ "$good" = 1 ]; then echo "ok   $name"; else echo "FAIL $name (rc=$rc, 期望 $want)"; tail -5 "$T/out.txt"; fails=$((fails+1)); fi
}
V=(env ANDROID_HOME="$T/sdk" "$ROOT/scripts/verify-apk.sh" --apk "$T/x.apk" --out "$T/out")
check "真实 package 行：release-unsigned 取到正确包名(非 15)" 0 env FAKE_BADGING="$REAL" FAKE_SIGN=unsigned "${V[@]:0}" --kind release-unsigned --package top.haice.errorhunter.claude --version-name 0.2.0-c1 --version-code 2
check "真实 package 行：包名被误取为 15 时必须失败" nz env FAKE_BADGING="$REAL" FAKE_SIGN=unsigned "${V[@]:0}" --kind release-unsigned --package 15 --version-name 0.2.0-c1 --version-code 2
check "真实 package 行：release + 非公开密钥通过" 0 env FAKE_BADGING="$REAL" FAKE_CERT=bbbb "${V[@]:0}" --kind release --package top.haice.errorhunter.claude --version-name 0.2.0-c1 --version-code 2
check "真实 package 行：release + 公开测试密钥必须失败" nz env FAKE_BADGING="$REAL" "${V[@]:0}" --kind release --package top.haice.errorhunter.claude --version-name 0.2.0-c1 --version-code 2
check "versionName 不一致必须失败" nz env FAKE_BADGING="$REAL" FAKE_CERT=bbbb "${V[@]:0}" --kind release --package top.haice.errorhunter.claude --version-name 9.9 --version-code 2
sed -E "s/name='top.haice.errorhunter.claude'/name='top.haice.errorhunter.claude.debug'/; s/versionName='0.2.0-c1'/versionName='0.2.0-c1-debug'/" "$REAL" > "$T/debug-line.txt"
check "debug 测试包 + 公开测试密钥通过" 0 env FAKE_BADGING="$T/debug-line.txt" "${V[@]:0}" --kind debug --package top.haice.errorhunter.claude.debug --version-name 0.2.0-c1-debug --version-code 2
check "完整真实 debug badging（CI 产物）+ 公开测试密钥通过" 0 env FAKE_BADGING="$ROOT/scripts/fixtures/badging-debug.actual.txt" "${V[@]:0}" --kind debug --package top.haice.errorhunter.claude.debug --version-name 0.2.0-c1-debug --version-code 2
[ -s "$T/out/badging-release.txt" ] || { echo "FAIL 没有保存完整 badging"; fails=$((fails+1)); }
[ "$fails" -eq 0 ] && echo "ALL OK" || { echo "$fails 项失败"; exit 1; }
