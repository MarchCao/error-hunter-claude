# 下一步（2026-11-30）

1. 看新 CI run：Robolectric 是否仍因依赖获取失败。若仍失败，日志里已有完整异常（依赖坐标、URL、HTTP 错误），据此判断是网络/镜像问题还是版本问题；**不要盲目升级依赖**。
2. 提交 Room schema：build job 的 schema 步骤失败时会把 `app/schemas/*/1.json` 打印到日志；取出后原样提交到 `app/schemas/`（artifact 在沙箱里下载不了）。提交后该步骤应转绿。
3. 模拟器 job：确认 /dev/kvm 可用、设备测试与杀进程重启 phaseA/phaseB 实际执行数、冷启动 uiautomator 证据。没跑通之前 C1 不标完成。
4. verify-apk.sh：看真实 apksigner / aapt2 在 CI 上的完整输出（现已保存为 `badging-*.txt`），必要时补更多真实夹具。
5. C1 仍缺（本轮不做）：干净题图流程、学生版 PDF；以及知识点界面对下册的完整核对。
