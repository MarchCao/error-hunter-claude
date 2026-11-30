# 下一步（2026-11-30，基准 ee9f07c 之后）

## CI 46322411820 的已知结果（经 ChatGPT 审查原始 artifact）
- 通过：签名策略 3 项、Debug APK 验签、纯 JVM 58/58、API34 模拟器 Repository 17/17、EntryViewModel 保存失败 2/2。
- 失败/未执行：Robolectric 19 项（android-all-instrumented 下载 HTTP 429，BLOCKED_INFRA_429）；UI E2E 1/2（ClosedLoopE2ETest:90 等 `home_draft_row` 超时）；杀进程重启未执行。

## 本次提交已做（均待新 CI 验证）
1. 提交真实 Room schema `app/schemas/.../1.json` 与完整 badging 夹具 `scripts/fixtures/badging-debug.actual.txt`（已接入 `test-verify-apk.sh`）；schema 检查保持严格并加 `if: always()`，不会因其他步骤失败而跳过。
2. `AppRoot` 的 `produceState`：先把 try 结果赋给局部变量再 `value = result`（未禁用 lint）。
3. E2E：`entry_back` 点击前 `performScrollTo()`（根因：滚到页面下方后返回按钮在屏幕外，点击落空）；同类按钮 `onboarding_start`、`home_add`、`home_draft_row`、`errorbook_row` 也已加；等待超时会把语义树与截图写到应用 files 目录，`ci-emulator.sh` 失败时取走。
4. Robolectric 拆为独立 Gradle 调用（`-PehTests=robolectric`），纯 JVM 为门槛（`-PehTests=jvm`）；Robolectric 失败为 429 时标记 `BLOCKED_INFRA_429` 且不挡构建，其他原因的失败仍让 job 失败；测试保留，版本不变。数据库验收以模拟器上同一份测试为准。

## 遗留 / 下一轮
- 看新 CI：E2E 两条是否都过；杀进程重启 phaseA/phaseB 的实际执行数、冷启动 uiautomator 证据。**未跑通前 C1 不标完成。**
- Robolectric 仍 BLOCKED_INFRA_429，不影响数据库验收，但“Robolectric 19 项”保持未通过状态，如实记录。
- C1 仍缺：干净题图、学生版 PDF；千问（BLOCKED_CREDENTIAL）、复习界面、教材阅读、备份、代理服务本轮均未做。
