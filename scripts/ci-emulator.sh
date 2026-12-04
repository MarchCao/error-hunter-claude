#!/usr/bin/env bash
# 在已启动的 Android 模拟器上跑设备测试并收集「启动后证据」。由 android-emulator-runner 调用。
# 用法：scripts/ci-emulator.sh <app.apk> <androidTest.apk> <被测提交SHA> [输出目录]
# 约束：不装任何用户手机、不调用千问、不联网；全程不执行 `pm clear`（杀进程重启测试要求不清数据）。
set -euo pipefail

APK="${1:?缺少 app.apk}"; TEST_APK="${2:?缺少 androidTest.apk}"; COMMIT="${3:?缺少提交 SHA}"
OUT="${4:-evidence/emulator}"
PKG="top.haice.errorhunter.claude.debug"
RUNNER="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
mkdir -p "$OUT"
SUMMARY="$OUT/SUMMARY.txt"
: > "$SUMMARY"
say() { echo "$*" | tee -a "$SUMMARY"; }
die() {
  say "FAIL: $*"
  adb logcat -d > "$OUT/logcat-on-failure.txt" 2>&1 || true
  # 测试超时时由 ClosedLoopUiFlow 写在应用 files 目录里的语义树与截图
  for f in $(adb shell run-as "$PKG" ls files 2>/dev/null | tr -d '\r' | grep '^ui-timeout-' || true); do
    adb exec-out run-as "$PKG" cat "files/$f" > "$OUT/$f" 2>/dev/null || true
  done
  exit 1
}

say "被测提交: $COMMIT"
say "开始时间(UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)"
adb devices -l | tee "$OUT/adb-devices.txt"
{
  echo "sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "release=$(adb shell getprop ro.build.version.release | tr -d '\r')"
  echo "abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  echo "model=$(adb shell getprop ro.product.model | tr -d '\r')"
  echo "emulator=$(adb shell getprop ro.kernel.qemu | tr -d '\r')"
} | tee "$OUT/device.txt" | tee -a "$SUMMARY"

# 关闭动画，减少 UI 测试抖动；解锁屏幕。
for k in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb shell settings put global "$k" 0
done
adb shell input keyevent 82 || true
adb logcat -c

# ---------------- 安装，并证明装上的就是 CI 产出的那个 APK ----------------
LOCAL_SHA="$(sha256sum "$APK" | cut -d' ' -f1)"
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install -r -t "$APK" | tee "$OUT/install-app.txt"
adb install -r -t "$TEST_APK" | tee "$OUT/install-test.txt"
REMOTE_PATH="$(adb shell pm path "$PKG" | head -1 | sed 's/^package://' | tr -d '\r')"
# API24 default AOSP emulator is a disposable debuggable system image.
# Use root only for binary extraction from this CI emulator, never user devices.
if [ "${EH_API24_ONLY:-0}" = 1 ]; then
  [ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || die "非模拟器，拒绝root"
  [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 24 ] || die "非API24"
  adb root | tee "$OUT/adb-root.txt"
  adb wait-for-device
  [ "$(adb shell id -u | tr -d '\r')" = 0 ] || die "CI模拟器无法root读取APK"
fi
adb pull "$REMOTE_PATH" "$OUT/installed-base.apk" || die "无法读取已安装APK"
[ -s "$OUT/installed-base.apk" ] || die "设备APK为空"
unzip -tq "$OUT/installed-base.apk" || die "已安装APK提取结果不是有效ZIP"
say "本地APK字节数: $(wc -c < "$APK")"
say "设备APK字节数: $(wc -c < "$OUT/installed-base.apk")"
INSTALLED_SHA="$(sha256sum "$OUT/installed-base.apk" | cut -d' ' -f1)"
say "本地 APK sha256   : $LOCAL_SHA"
say "已安装 APK sha256 : $INSTALLED_SHA"
[ "$LOCAL_SHA" = "$INSTALLED_SHA" ] || die "安装到模拟器的 APK 与 CI 产出的 APK 不是同一个文件"
rm -f "$OUT/installed-base.apk"
if [ "${EH_API24_ONLY:-0}" = 1 ]; then
  adb unroot | tee "$OUT/adb-unroot.txt"
  adb wait-for-device
  [ "$(adb shell id -u | tr -d '\r')" = 2000 ] || die "未恢复普通shell权限"
fi
adb shell dumpsys package "$PKG" | grep -E "versionCode|versionName|firstInstallTime|signatures" | tee "$OUT/dumpsys-package.txt" || true

# ---------------- 运行 instrumentation 并解析结果 ----------------
# 用法：run_suite <标签> <类或类#方法，逗号分隔>
run_suite() {
  local label="$1" classes="$2"
  say "== 运行 [$label]: $classes"
  adb shell am instrument -w -r -e class "$classes" -e expectedCommit "$COMMIT" "$RUNNER" > "$OUT/$label.raw.txt" 2>&1 || true
  python3 - "$OUT/$label.raw.txt" "$label" "$OUT" <<'PY' | tee -a "$SUMMARY"
import json, re, sys
raw, label, out = sys.argv[1], sys.argv[2], sys.argv[3]
t = open(raw, encoding="utf-8", errors="replace").read()
codes = re.findall(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", t)
started, ok = codes.count("1"), codes.count("0")
failed, ignored = codes.count("-2"), codes.count("-3") + codes.count("-4")
final = re.search(r"INSTRUMENTATION_CODE: (-?\d+)", t)
crashed = bool(re.search(r"Process crashed|shortMsg=", t))
names, cls = [], None
for line in t.splitlines():
    m = re.match(r"INSTRUMENTATION_STATUS: class=(.*)", line)
    if m: cls = m.group(1).strip()
    m = re.match(r"INSTRUMENTATION_STATUS: test=(.*)", line)
    if m and cls: names.append(cls.split(".")[-1] + "#" + m.group(1).strip())
names = sorted(set(names))
res = {"label": label, "started": started, "passed": ok, "failed": failed, "ignored": ignored,
       "final_code": final.group(1) if final else None, "crashed": crashed, "tests": names}
json.dump(res, open(f"{out}/{label}.json", "w"), ensure_ascii=False, indent=1)
print(f"[{label}] 实际执行 {started} 个，通过 {ok}，失败 {failed}，忽略 {ignored}，最终码 {res['final_code']}")
for n in names: print("   -", n)
bad = started == 0 or failed > 0 or ok != started or ignored > 0 or crashed or res["final_code"] != "-1"
print(f"[{label}] 结果: {'FAIL' if bad else 'PASS'}")
if bad:
    for m in re.finditer(r"INSTRUMENTATION_STATUS: stack=(.*?)(?=\nINSTRUMENTATION_STATUS:|\Z)",t,re.S):
        print(m.group(1)[:12000])
sys.exit(1 if bad else 0)
PY
}

PKGDOT="top.haice.errorhunter.claude"

if [ "${EH_API24_ONLY:-0}" = 1 ]; then
  [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 24 ] || die "API24 专项运行在错误的系统版本"
  if [ "${EH_LIVE_PROXY_CHECK:-0}" = 1 ]; then
    run_suite api24-live-proxy "$PKGDOT.LiveProxyConnectivityTest" || die "API24线上代理通信失败"
  fi
  run_suite api24-pin "$PKGDOT.C3DeviceTest#pinChangeAndDisableRequireOriginalAndNeverStorePlainText" || die "API24 PIN失败"
  run_suite api24-textbook "$PKGDOT.TextbookDeviceTest" || die "API24教材失败"
  run_suite api24-upload-review "$PKGDOT.UploadReviewDeviceTest" || die "API24上传确认失败"
  run_suite api24-large-crop "$PKGDOT.EvidenceDeviceTest#largeImageCropCancellationAndConcurrentRequestsPreserveFinalBytes" || die "API24大图裁剪失败"
  run_suite api24-page-regions "$PKGDOT.EvidenceDeviceTest#pageRegionBatchCreatesIndependentDraftsOnlyAndRollsBackOnFailure" || die "API24整页选题失败"
  run_suite api24-backup "$PKGDOT.BackupDeviceTest" || die "API24加密备份失败"
  run_suite api24-export "$PKGDOT.BackupReinstallDeviceTest#phaseA_export" || die "API24跨安装导出失败"
  TEMP_ARCHIVE="$(mktemp)"
  trap 'rm -f "$TEMP_ARCHIVE"' EXIT
  adb exec-out run-as "$PKG" cat files/reinstall-synthetic.ehbak > "$TEMP_ARCHIVE"
  [ -s "$TEMP_ARCHIVE" ] || die "跨安装备份文件为空"
  say "合成加密备份 SHA256: $(sha256sum "$TEMP_ARCHIVE" | cut -d' ' -f1)"
  adb uninstall "$PKG" | tee "$OUT/reinstall-uninstall.txt"
  adb install -r -t "$APK" | tee "$OUT/reinstall-app.txt"
  adb install -r -t "$TEST_APK" | tee "$OUT/reinstall-test.txt"
  adb shell "run-as $PKG mkdir -p files"
  adb shell -T "run-as $PKG sh -c 'cat > files/reinstall-synthetic.ehbak'" < "$TEMP_ARCHIVE"
  adb exec-out run-as "$PKG" cat files/reinstall-synthetic.ehbak | cmp "$TEMP_ARCHIVE" - || die "跨安装备份传输损坏"
  run_suite api24-import "$PKGDOT.BackupReinstallDeviceTest#phaseB_restore" || die "API24跨安装恢复失败"
  say "RESULT: PASS"
  exit 0
fi

# 1) 设备上的仓库层测试（同一份源码也在 JVM 上由 Robolectric 跑过，两处结果分开记录）+ Compose 端到端
# Continue independent suites even after one failure, but never mark the run green.
FAILED_SUITES=()
check_suite() { local label="$1"; shift; run_suite "$label" "$@" || FAILED_SUITES+=("$label"); }
if [ "${EH_LIVE_PROXY_CHECK:-0}" = 1 ]; then
  check_suite live-proxy "$PKGDOT.LiveProxyConnectivityTest"
fi
check_suite device-repository "$PKGDOT.data.ClosedLoopRepositoryTest,$PKGDOT.ui.EntryViewModelSaveFailureTest"
check_suite device-e2e "$PKGDOT.ClosedLoopE2ETest"
check_suite student-pdf "$PKGDOT.StudentPdfDeviceTest"
check_suite original-evidence "$PKGDOT.EvidenceDeviceTest"
check_suite upload-review "$PKGDOT.UploadReviewDeviceTest"
check_suite ai-client "$PKGDOT.AiDeviceTest"
check_suite c3 "$PKGDOT.C3DeviceTest"
check_suite student-role "$PKGDOT.StudentRoleDeviceTest"
check_suite textbook "$PKGDOT.TextbookDeviceTest"
check_suite backup "$PKGDOT.BackupDeviceTest"
adb exec-out run-as "$PKG" cat files/synthetic-student-pdf.png > "$OUT/synthetic-student-pdf.png"
[ -s "$OUT/synthetic-student-pdf.png" ] || die "缺少合成PDF渲染证据"

if [ "${#FAILED_SUITES[@]}" -gt 0 ]; then
  die "独立设备测试失败: ${FAILED_SUITES[*]}"
fi

# 2) 杀进程重启（不清数据）：phaseA → force-stop → 查盘上数据库 → 真实启动 → force-stop → phaseB
run_suite restart-phaseA "$PKGDOT.RestartPersistenceTest#phaseA_createAndConfirm" || die "重启测试 phaseA 未通过"
adb shell am start -W -n "$PKG/top.haice.errorhunter.claude.MainActivity" > "$OUT/before-force-stop.txt"
sleep 3
PID_A="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
[ -n "$PID_A" ] || die "force-stop 前进程未运行"
adb shell am force-stop "$PKG"
sleep 2
PID_AFTER_KILL="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
say "force-stop 前 pid=[${PID_A:-无}]，之后 pid=[${PID_AFTER_KILL:-无}]"
[ -z "$PID_AFTER_KILL" ] || die "force-stop 之后进程仍在运行"

mkdir -p "$OUT/db-after-kill"
for f in error_hunter.db error_hunter.db-wal error_hunter.db-shm; do
  if adb exec-out run-as "$PKG" cat "databases/$f" > "$OUT/db-after-kill/$f" 2>/dev/null; then :; else rm -f "$OUT/db-after-kill/$f"; fi
  [ -s "$OUT/db-after-kill/$f" ] || rm -f "$OUT/db-after-kill/$f"
done
ls -l "$OUT/db-after-kill" | tee -a "$SUMMARY"
python3 - "$OUT/db-after-kill/error_hunter.db" <<'PY' | tee -a "$SUMMARY" || die "杀进程后磁盘上的数据库内容不符合预期"
import sqlite3, sys
con = sqlite3.connect(sys.argv[1])
def one(sql): return con.execute(sql).fetchone()[0]
facts = {
  "child": one("select count(*) from child"),
  "question": one("select count(*) from question"),
  "question_confirmed": one("select count(*) from question where status='CONFIRMED'"),
  "question_attempt": one("select count(*) from question_attempt"),
  "error_summary_confirmed": one("select count(*) from error_summary where confirmedAt is not null"),
  "review_state": one("select count(*) from review_state"),
  "review_history": one("select count(*) from review_history"),
}
print("杀进程后磁盘数据库:", facts)
expect = dict(child=1, question=1, question_confirmed=1, question_attempt=1,
              error_summary_confirmed=1, review_state=1, review_history=1)
sys.exit(0 if facts == expect else 1)
PY

# 真实启动（不是 instrumentation）：证明冷启动后直接进入首页并能看到已入库数据
adb shell am start -W -n "$PKG/top.haice.errorhunter.claude.MainActivity" | tee "$OUT/am-start.txt"
sleep 8
PID_COLD="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
say "冷启动后 pid=[${PID_COLD:-无}]（杀进程前为 [${PID_A:-无}]）"
[ -n "$PID_COLD" ] || die "冷启动后进程不在运行"
[ "$PID_COLD" != "$PID_A" ] || die "冷启动后的 pid 与杀进程前相同"
adb shell uiautomator dump /sdcard/after-restart.xml >/dev/null 2>&1 || true
adb pull /sdcard/after-restart.xml "$OUT/after-restart-ui.xml" >/dev/null 2>&1 || true
adb exec-out screencap -p > "$OUT/after-restart.png" || true
if grep -q "已入库 1 道" "$OUT/after-restart-ui.xml" && grep -q "你好，测试孩子" "$OUT/after-restart-ui.xml"; then
  say "冷启动界面: 看到「你好，测试孩子」「已入库 1 道」"
else
  die "冷启动界面里没有找到「你好，测试孩子」/「已入库 1 道」（见 after-restart-ui.xml 与截图）"
fi
adb shell am force-stop "$PKG"
sleep 2

run_suite restart-phaseB "$PKGDOT.RestartPersistenceTest#phaseB_afterProcessKill_dataAndUiSurvive" || die "重启测试 phaseB 未通过"

# 3) 没有崩溃
adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
if grep -E "FATAL EXCEPTION|Process: $PKG" "$OUT/logcat.txt" | head -5 | grep -q .; then
  grep -E -A12 "FATAL EXCEPTION" "$OUT/logcat.txt" | head -40 | tee -a "$SUMMARY"
  die "logcat 中发现应用崩溃"
fi
say "logcat: 未发现 FATAL EXCEPTION"
say "结束时间(UTC): $(date -u +%Y-%m-%dT%H:%M:%SZ)"
say "RESULT: PASS"
