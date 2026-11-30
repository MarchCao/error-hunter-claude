# 实现状态（如实记录，2026-11-29）

构建与测试的唯一权威证据是 GitHub Actions（`.github/workflows/android.yml`）。本地沙箱没有 Android SDK 和 Maven 访问，只能跑纯 JVM 测试（`scripts/jvm-verify.sh`）。

## 阶段状态
| 阶段 | 状态 | 证据 |
|---|---|---|
| C0 环境与骨架 | 完成 | CI run 46199573442；`docs/evidence/C0-environment.txt` |
| C1 离线最小闭环 | **进行中，未完成** | 代码已提交（PR #1，draft）。CI run 46260432214（基准 a880f4ee）：主程序与仪器测试编译成功，纯 JVM 58/58 通过；**Robolectric 17 项全部失败（MavenArtifactFetcher 取依赖，`IOException at HttpURLConnection`，具体 URL/HTTP 状态未记录）；模拟器未执行**；release 构建成功。C1 仍缺：干净题图、学生版 PDF，且闭环尚未在模拟器上跑通 |
| C2 千问接入 | 未开始 | 代理服务仅有配置模块（WIP，无接口、无测试，不可部署） |
| C3 复习与打印 | 部分 | 复习状态机与每日队列已实现并测试；界面、纸质批次、PDF 未实现 |
| C4 教材与备份 | 部分 | 教材种子加载/校验已实现并测试；PDF 阅读、加密备份未实现 |
| C5 QA | 未开始 | |

## 测试分层（没跑的写“未跑”）
| 层 | 状态 |
|---|---|
| 纯 JVM 单测 | run 46260432214：58/58 通过 |
| Robolectric（JVM 上模拟 Android，不是真机） | run 46260432214：17 项全失败（依赖获取）；本轮已指定 `robolectric.dependency.repo.url` 并开启日志，**待新 run 验证** |
| 模拟器设备测试 / 杀进程重启 | 未跑（前置 job 失败被跳过）；本轮已让其不依赖单测结果也能运行，**待新 run** |
| verify-apk.sh 回归测试 | 本地已通过（假 aapt2/apksigner + 真实 package 行）；CI 待验证。这不是对真实 apksigner 输出格式的测试 |

## 本轮修复（commit 见 PR #1）
- verify-apk.sh：包名/版本只在 `package:` 行按完整属性名提取（原写法贪婪匹配，误取 `compileSdkVersionCodename='15'`）；完整 badging 写入证据目录。夹具里只有 CI 日志中的**真实 package 行**，完整 badging 此前未保存，所以没有更多真实输出可收录。
- EntryViewModel：保存失败时不确认旧草稿、不静默退出（显示提示 + “不保存，直接离开”）；新增回归测试 `EntryViewModelSaveFailureTest`（Robolectric + 设备各跑一次，**待 CI**）。
- Room schema：**未能提交**——artifact 下载被沙箱代理拦截（blob 主机不在允许列表）。已让 CI 在 schema 漂移时把 JSON 打印进日志并保持严格失败（`SCHEMA_STRICT` 临时开关已删除）；需要从日志取出后提交。

## 已验证（有测试证据）
- 知识树：47 节点 / 32 叶；坏资产（重复 ID、缺父节点、环、叶标记不一致、类型错误）被拒绝。
- 教材种子：13 个目录入口、23 条映射；页码偏移（PDF 索引 = 印刷页 + 7，界面显示 +8）与设计书锚点（P33/P42/P56/P60/P87）一致；与知识树交叉校验。
- 复习状态机：D1/D3/D7/D14 路径、即时订正不晋级、重复 event_id 幂等、提示/看答案降级、逾期按实际完成日、陈旧纸质批次只记历史、已掌握补登需显式重启周期。
- 每日队列：最多 3 道、排序稳定、重复进入只显示剩余配额。
- AI 响应校验器：41 个共享合成样例（12 接受 / 29 拒绝）全部符合；mock 来源在正式配置下被拒绝。
- 主题对比度：所有文字/背景组合 ≥ 4.5:1。

## 未验证 / 已知局限
- 没有任何真机或模拟器运行证据：APK 能构建，但**没有在设备上安装和运行过**（模拟器 job 已配置，尚未执行）。
- 真实千问集成：BLOCKED_CREDENTIAL（没有 DASHSCOPE_API_KEY，也没有真实脱敏题）。
- 契约 fixtures 是合成样例，由同一作者按同一契约编写；代理侧（Python）尚未用它们独立验证。
- 知识树中 20 个节点 `verified=false`：名称由 Seed 页码范围推断（如 M_MOVE_01/02、M_FACTOR_01~04、M_AREA_01/03）或为下册框架，需对照教材核对。
- 家庭候选包使用仓库内固定的**非机密**调试密钥签名（便于覆盖安装）；仓库公开，任何人都能用该密钥签名。正式长期使用前应换私有 release 密钥。

## 阻塞与处置记录
- 沙箱 Maven/Google 仓库 403 → 改用 GitHub Actions 构建。
- 私有仓库 Actions 因账号计费失败无法启动 → 用户将仓库改为公开后恢复。
- 初始提交曾含私有 Drive 链接 → 已重写历史并脱敏；旧提交对象可能仍可按完整 SHA 取到（见交付说明）。

## 更新（基准 ee9f07c 之后，CI 46322411820 经审查）
| 层 | 结果 |
|---|---|
| 纯 JVM 单测 | 58/58 通过 |
| 模拟器（API 34）Repository 测试 | 17/17 通过 |
| 模拟器 EntryViewModel 保存失败测试 | 2/2 通过 |
| 模拟器 UI E2E | 1/2 通过；`ClosedLoopE2ETest:90` 等 `home_draft_row` 超时（返回按钮未滚入屏幕，已修复待验证） |
| 杀进程重启（不清数据） | **未跑** |
| Robolectric（JVM，不是真机） | 19 项全部失败：android-all 下载 HTTP 429，**BLOCKED_INFRA_429**；已拆为独立非门槛任务，测试与失败状态保留 |
| 签名策略 / Debug APK 验签 | 通过 |

C1 **未完成**：E2E 与杀进程重启尚未全部跑通，且仍缺干净题图和学生版 PDF。

## ChatGPT 接管 C1 收尾（待新 CI）
- 基准 b6f8567 的 CI 46357583656 全绿；新增功能不继承旧测试通过结论。
- 增加独立干净题图导入与家长确认、私有相对路径、完整性校验、学生卷白名单、A4 PDF 分页、预览与 SAF 保存。未改 Room schema。
- 新增 API34 合成题图与 PDF 设备测试；实体设备及 API24 尚未测试；系统打印/分享和双版批次尚未实现。C1 暂未验收。
