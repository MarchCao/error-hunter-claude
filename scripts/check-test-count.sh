#!/usr/bin/env bash
# 检查 Gradle 单测 XML：执行数必须非零、失败/错误必须为 0（设计书 §11：0 tests 或 skipped 不能算 PASS）。
set -euo pipefail
DIR="${1:-app/build/test-results/testDebugUnitTest}"
python3 - "$DIR" <<'PY'
import sys, glob, xml.etree.ElementTree as ET
d = sys.argv[1]
files = glob.glob(d + "/*.xml")
if not files:
    sys.exit(f"未找到测试结果 XML：{d}")
tests = fail = err = skip = 0
for f in files:
    r = ET.parse(f).getroot()
    tests += int(r.get("tests", 0)); fail += int(r.get("failures", 0))
    err += int(r.get("errors", 0)); skip += int(r.get("skipped", 0))
print(f"tests={tests} failures={fail} errors={err} skipped={skip} files={len(files)}")
if tests == 0:
    sys.exit("执行的测试数为 0，视为失败")
if fail or err:
    sys.exit("存在失败或错误的测试")
if skip:
    print("警告：存在被跳过的测试，不计为通过证据", file=sys.stderr)
PY
