#!/usr/bin/env python3
"""汇总 Gradle 单测 XML，把「纯 JVM 单测」和「Robolectric（JVM 上模拟 Android，不是真机）」分开计数。
用法：summarize-junit.py <xml目录> <输出文件> [Robolectric 类名后缀 ...]
任何失败/错误/0 个测试都以非零退出。"""
import glob
import sys
import xml.etree.ElementTree as ET

d, out = sys.argv[1], sys.argv[2]
robo_suffixes = sys.argv[3:]
cats = {"pure-jvm": [0, 0, 0, 0, []], "robolectric-on-jvm": [0, 0, 0, 0, []]}
files = sorted(glob.glob(d + "/*.xml"))
if not files:
    sys.exit(f"未找到测试结果 XML：{d}")
for f in files:
    r = ET.parse(f).getroot()
    name = r.get("name", "?")
    cat = "robolectric-on-jvm" if any(name.endswith(s) for s in robo_suffixes) else "pure-jvm"
    c = cats[cat]
    c[0] += int(r.get("tests", 0))
    c[1] += int(r.get("failures", 0))
    c[2] += int(r.get("errors", 0))
    c[3] += int(r.get("skipped", 0))
    c[4].append(f"{name.split('.')[-1]}={r.get('tests', 0)}")

lines = []
bad = False
for cat, (t, fl, er, sk, names) in cats.items():
    lines.append(f"[{cat}] 实际执行 {t}，失败 {fl}，错误 {er}，跳过 {sk}")
    lines.append("    " + ", ".join(names) if names else "    （无）")
    if fl or er:
        bad = True
total = sum(c[0] for c in cats.values())
lines.append(f"合计 {total}")
if total == 0:
    bad = True
if robo_suffixes and cats["robolectric-on-jvm"][0] == 0:
    lines.append("警告：没有任何 Robolectric 测试被执行")
    bad = True
text = "\n".join(lines)
print(text)
open(out, "w", encoding="utf-8").write(text + "\n")
sys.exit(1 if bad else 0)
