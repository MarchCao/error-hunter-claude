#!/usr/bin/env bash
# 纯 JVM 验证：用 Gradle 自带的 Kotlin 编译器编译「不依赖 android/androidx 的源码」及其单元测试并运行 JUnit。
# 用途：在没有 Android SDK 的环境（如本沙箱）里也能对领域逻辑做真实编译+真实测试。
# 注意：这不能替代 Gradle 的 testDebugUnitTest（见 CI），只覆盖纯 Kotlin 代码。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GL="${GRADLE_LIB:-/opt/gradle-8.14.3/lib}"
OUT="${OUT_DIR:-$ROOT/build/jvm-verify}"
KV=2.0.21

req() { [ -f "$1" ] || { echo "缺少 $1（可设置 GRADLE_LIB 指向 Gradle 发行版 lib 目录）" >&2; exit 2; }; }
for j in kotlin-compiler-embeddable-$KV kotlin-stdlib-$KV kotlin-script-runtime-$KV kotlin-reflect-$KV \
         kotlin-daemon-embeddable-$KV trove4j-1.0.20200330 annotations-24.0.1 kotlinx-coroutines-core-jvm-1.6.4 \
         kotlinx-serialization-core-jvm-1.6.2 kotlinx-serialization-json-jvm-1.6.2 junit-4.13.2 hamcrest-core-1.3; do
  req "$GL/$j.jar"
done

COMPILER_CP="$GL/kotlin-compiler-embeddable-$KV.jar:$GL/kotlin-stdlib-$KV.jar:$GL/kotlin-script-runtime-$KV.jar:$GL/kotlin-reflect-$KV.jar:$GL/kotlin-daemon-embeddable-$KV.jar:$GL/trove4j-1.0.20200330.jar:$GL/annotations-24.0.1.jar:$GL/kotlinx-coroutines-core-jvm-1.6.4.jar"
LIB_CP="$GL/kotlin-stdlib-$KV.jar:$GL/kotlinx-coroutines-core-jvm-1.6.4.jar:$GL/kotlinx-serialization-core-jvm-1.6.2.jar:$GL/kotlinx-serialization-json-jvm-1.6.2.jar:$GL/junit-4.13.2.jar:$GL/hamcrest-core-1.3.jar"

rm -rf "$OUT"; mkdir -p "$OUT/classes"

# 纯源码 = 不含 android./androidx. 导入、也不依赖 Room 实体（data.local）的 .kt（主源码与测试都一样判定）
pure_files() {
  find "$1" -name '*.kt' -print0 | xargs -0 grep -L -E '^import (android|androidx)\.|^import top\.haice\.errorhunter\.claude\.data\.local\.' || true
}
MAIN_FILES=$(pure_files "$ROOT/app/src/main/java")
TEST_FILES=$(pure_files "$ROOT/app/src/test/java")

echo "== 纯 JVM 主源码文件数: $(echo "$MAIN_FILES" | grep -c . || true)"
echo "== 纯 JVM 测试文件数: $(echo "$TEST_FILES" | grep -c . || true)"

# shellcheck disable=SC2086
java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 -language-version 2.0 \
  -cp "$LIB_CP" -d "$OUT/classes" $MAIN_FILES $TEST_FILES 2>&1 | grep -v "Picked up" || true
[ -n "$(find "$OUT/classes" -name '*.class' | head -1)" ] || { echo "编译失败：没有产出 class" >&2; exit 1; }

# 运行所有名为 *Test 的类，并统计执行数（0 个测试视为失败）
CLASSES=$(cd "$OUT/classes" && find . -name '*Test.class' | sed 's#^\./##; s#\.class$##; s#/#.#g' | sort)
[ -n "$CLASSES" ] || { echo "没有发现测试类：0 tests 不算通过" >&2; exit 1; }
# shellcheck disable=SC2086
java -cp "$OUT/classes:$LIB_CP" org.junit.runner.JUnitCore $CLASSES 2>&1 | grep -v "Picked up" | tee "$OUT/junit.txt"
grep -q -E '^OK \([1-9][0-9]* tests?\)' "$OUT/junit.txt" || { echo "JUnit 未全部通过或执行数为 0" >&2; exit 1; }
