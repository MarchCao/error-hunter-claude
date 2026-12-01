# 错题猎人个人版真实分析代理

仅支持真实阿里云百炼路径，不提供 mock fallback。未配置默认禁止调用。
    
```bash
cd proxy
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
uvicorn ehproxy.app:app --host 127.0.0.1 --port 8000 --no-access-log
```

环境变量由本机或部署平台安全配置，不写入 Git：
- DASHSCOPE_API_KEY / APP_ACCESS_TOKEN（至少16字符）
- QWEN_BASE_URL：控制台实际开通的 HTTPS OpenAI 兼容地址，路径 /compatible-mode/v1；只允许阿里云服务主机。
- QWEN_MODEL：默认 qwen3-vl-plus，未完成20道真实脱敏作业验证。
- INPUT_PRICE_CNY_PER_MTOK / OUTPUT_PRICE_CNY_PER_MTOK：核实实际地域和模型单价后设置，PRICING_CONFIRMED=true。
- MONTHLY_BUDGET_CNY（默认10元）、可选 DAILY_BUDGET_CNY、USAGE_DB_PATH（持久卷，访问权限限制）。
- REAL_ANALYSIS_ENABLED=true：仅在监护人同意、政策核查、预算核对及部署授权后开启。

提供 GET /health 与认证 POST /v1/analyze、POST /v1/analyze-textbook-catalog。健康接口不证明真实上游联通。请求仅接受最多两张脱敏 JPEG，每张5 MB、最长边2048、拒绝 EXIF；严格校验响应契约。SQLite 只存请求 ID、时间、模型、状态与用量费用；原作业内容不存盘。重复请求 409，不自动重试；失败或超时且费用未知保留预算预留。保守预算是应用估算，不是阿里云费用硬封顶。部署必须 HTTPS（本机 adb reverse 可用于 debug），禁用访问日志和请求体日志。
    
测试：在仓库根目录执行 `PYTHONPATH=proxy python -m unittest discover -s proxy/tests -v`。测试使用合成图及注入的模拟供应商，不发真实请求；正式入口不支持 MOCK_MODE=true。

官方接口参考：https://www.alibabacloud.com/help/en/model-studio/qwen-vl-compatible-with-openai
真实北京千问已经联通，合成题已覆盖除法、乘法、梯形与目录；最新V3复验和真实家庭作业准确率待最终验收。GitHub Secrets 仅供CI测试，不是常驻代理。

## Windows + USB 个人实机测试（仅调试版）

1. 安装 Python 3.11 或更新版本、Google 官方 SDK Platform-Tools（https://developer.android.com/tools/releases/platform-tools）。将 platform-tools 解压到本目录同名文件夹，或把 adb 加入 PATH。
2. 手机开启开发者选项/USB调试，连接电脑并确认授权。只连接一台 Android 设备。
3. 双击 Start-Personal-Proxy.cmd。首次创建虚拟环境并安装依赖。输入 YES 确认政策/预算后，在本机隐藏输入北京百炼Key；GitHub Secret 无法被读取或复制到电脑。
4. 启动窗口给出 http://127.0.0.1:8000 和独立代理令牌。在错题猎人测试APK「我的 → AI代理」中填入，核对政策并保存。不能把百炼Key填入APP。保持窗口及USB连接。
5. 使用一张合成数学题验证AI分析。其余离线功能不依赖代理。退出窗口即停止测试代理。
   
仅绑定PC回环地址、ADB reverse USB转发、不要求手机root，不将Key或令牌写入文件；预算使用数据库保存于本机 LOCALAPPDATA/ErrorHunterPersonal/usage.sqlite3，仅存元数据。重新启动可输入上次代理令牌，或生成新令牌并重新配置手机。无网络或USB断开仍可手工录题。
   
此方式仅为个人调试验收，不能替代实际家庭正式版的HTTPS常驻服务。调试APK使用公开测试签名，不应长期存放真实儿童数据。正式签名及正式代理需要另行部署。
