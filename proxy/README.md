# 代理服务（未完成，WIP）

**状态：只有配置模块 `ehproxy/config.py`，没有接口、没有预算存储、没有测试。不可部署，不能当作已交付。**

此前并行的实现任务被 API 限额中断，仅留下这个配置模块（已人工检查：无密钥、无写死接口地址、`MOCK_MODE` 默认 false、单价为未核实的占位值）。

计划（设计书 §4.2–4.5、§9）：`/v1/analyze`、`/v1/analyze-textbook-catalog`、`/health`、持久化预算与幂等、请求/响应严格校验，并用 `fixtures/contract/` 的共享样例做契约测试。
沙箱没有 FastAPI/httpx，将用 Starlette + uvicorn 实现（接口契约不变）。真实千问联调仍是 BLOCKED_CREDENTIAL（没有 API Key）。
