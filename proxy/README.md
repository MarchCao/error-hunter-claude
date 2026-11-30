# 错题猎人真实分析代理（C2，代码待 CI 验证）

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

提供 GET /health 与认证 POST /v1/analyze。健康接口不证明真实上游联通。请求仅接受最多两张脱敏 JPEG，每张5 MB、最长边2048、拒绝 EXIF；严格校验响应契约。SQLite 只存请求 ID、时间、模型、状态与用量费用；原作业内容不存盘。重复请求 409，不自动重试；失败或超时且费用未知保留预算预留。保守预算是应用估算，不是阿里云费用硬封顶。部署必须 HTTPS（本机 adb reverse 可用于 debug），禁用访问日志和请求体日志。
    
测试：在仓库根目录执行 `PYTHONPATH=proxy python -m unittest discover -s proxy/tests -v`。测试使用合成图及注入的模拟供应商，不发真实请求；正式入口不支持 MOCK_MODE=true。

官方接口参考：https://www.alibabacloud.com/help/en/model-studio/qwen-vl-compatible-with-openai
未完成：真实凭据/部署/计价政策验证、客户端发送与回写、教材目录接口、真实数学准确率测试。
