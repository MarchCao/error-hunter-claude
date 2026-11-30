"""环境变量配置。示例配置不含真实密钥；API Key 只从环境变量读取，永不写入日志。"""
from __future__ import annotations

from dataclasses import dataclass
from typing import List, Mapping, Optional
from urllib.parse import urlparse

# 待20道真实脱敏题验证后锁定具体 model ID/版本（设计书 §4.2）
DEFAULT_MODEL = "qwen3-vl-plus"

MIN_TOKEN_LEN = 16
_LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}


def _truthy(v: Optional[str]) -> bool:
    return (v or "").strip().lower() in ("1", "true", "yes", "on")


@dataclass(frozen=True)
class Config:
    dashscope_api_key: str = ""
    qwen_base_url: str = ""
    qwen_model: str = DEFAULT_MODEL
    app_access_token: str = ""
    monthly_budget_cny: float = 10.0
    daily_budget_cny: Optional[float] = None
    # 保守占位单价（元/百万 token），不是已核实价格；上线前必须按百炼当前价格核对。
    input_price_cny_per_mtok: float = 10.0
    output_price_cny_per_mtok: float = 30.0
    qwen_json_mode: bool = False
    mock_mode: bool = False
    pricing_confirmed: bool = False
    real_analysis_enabled: bool = False
    usage_db_path: str = "./usage.sqlite3"
    max_image_bytes: int = 5 * 1024 * 1024
    max_total_image_bytes: int = 10 * 1024 * 1024
    max_body_bytes: int = 16 * 1024 * 1024
    max_candidates: int = 120
    max_note_chars: int = 500
    max_output_tokens: int = 2048
    image_tokens_reserve: int = 8000
    max_catalog_pages: int = 4
    connect_timeout_s: float = 15.0
    total_timeout_s: float = 90.0
    budget_tz: str = "Asia/Shanghai"
    prompt_dir: str = ""
    parse_problems: tuple = ()

    # ---- 派生判断（不泄露 Key 内容） ----
    @property
    def key_configured(self) -> bool:
        return bool(self.dashscope_api_key.strip())

    @property
    def token_configured(self) -> bool:
        return len(self.app_access_token) >= MIN_TOKEN_LEN

    def base_url_problem(self) -> Optional[str]:
        url = self.qwen_base_url.strip()
        if not url:
            return "QWEN_BASE_URL 未设置"
        try:
            p = urlparse(url)
        except ValueError:
            return "QWEN_BASE_URL 无法解析"
        if p.scheme not in ("http", "https") or not p.hostname:
            return "QWEN_BASE_URL 必须是 http(s) URL"
        if p.scheme != "https" and p.hostname not in _LOOPBACK_HOSTS:
            return "QWEN_BASE_URL 非本机地址时必须使用 https"
        return None

    @property
    def upstream_configured(self) -> bool:
        return self.key_configured and self.base_url_problem() is None

    def problems(self) -> List[str]:
        out: List[str] = list(self.parse_problems)
        if not self.token_configured:
            out.append(f"APP_ACCESS_TOKEN 未设置或短于 {MIN_TOKEN_LEN} 字符")
        if not self.mock_mode:
            if not self.key_configured:
                out.append("DASHSCOPE_API_KEY 未设置")
            bp = self.base_url_problem()
            if bp:
                out.append(bp)
        return out

    @classmethod
    def from_env(cls, env: Mapping[str, str]) -> "Config":
        problems: List[str] = []

        def num(key: str, default, cast):
            raw = env.get(key)
            if raw is None or raw.strip() == "":
                return default
            try:
                return cast(raw.strip())
            except ValueError:
                problems.append(f"{key} 不是合法数值")
                return default

        daily = env.get("DAILY_BUDGET_CNY")
        daily_v: Optional[float] = None
        if daily is not None and daily.strip() != "":
            try:
                daily_v = float(daily.strip())
            except ValueError:
                problems.append("DAILY_BUDGET_CNY 不是合法数值")
        if _truthy(env.get("PRICING_CONFIRMED")):
            for key in ("INPUT_PRICE_CNY_PER_MTOK", "OUTPUT_PRICE_CNY_PER_MTOK"):
                if not (env.get(key) or "").strip():
                    problems.append(f"{key} 必须显式配置")
        return cls(
            dashscope_api_key=env.get("DASHSCOPE_API_KEY", ""),
            qwen_base_url=env.get("QWEN_BASE_URL", ""),
            qwen_model=(env.get("QWEN_MODEL") or DEFAULT_MODEL).strip(),
            app_access_token=env.get("APP_ACCESS_TOKEN", ""),
            monthly_budget_cny=num("MONTHLY_BUDGET_CNY", 10.0, float),
            daily_budget_cny=daily_v,
            input_price_cny_per_mtok=num("INPUT_PRICE_CNY_PER_MTOK", 10.0, float),
            output_price_cny_per_mtok=num("OUTPUT_PRICE_CNY_PER_MTOK", 30.0, float),
            qwen_json_mode=_truthy(env.get("QWEN_JSON_MODE")),
            mock_mode=_truthy(env.get("MOCK_MODE")),  # 默认 false
            pricing_confirmed=_truthy(env.get("PRICING_CONFIRMED")),
            real_analysis_enabled=_truthy(env.get("REAL_ANALYSIS_ENABLED")),
            usage_db_path=env.get("USAGE_DB_PATH", "./usage.sqlite3"),
            max_image_bytes=num("MAX_IMAGE_BYTES", 5 * 1024 * 1024, int),
            max_total_image_bytes=num("MAX_TOTAL_IMAGE_BYTES", 10 * 1024 * 1024, int),
            max_body_bytes=num("MAX_BODY_BYTES", 16 * 1024 * 1024, int),
            max_candidates=num("MAX_CANDIDATES", 120, int),
            max_note_chars=num("MAX_NOTE_CHARS", 500, int),
            max_output_tokens=num("MAX_OUTPUT_TOKENS", 2048, int),
            image_tokens_reserve=num("IMAGE_TOKENS_RESERVE", 8000, int),
            max_catalog_pages=num("MAX_CATALOG_PAGES", 4, int),
            connect_timeout_s=num("CONNECT_TIMEOUT_S", 15.0, float),
            total_timeout_s=num("TOTAL_TIMEOUT_S", 90.0, float),
            budget_tz=env.get("BUDGET_TZ", "Asia/Shanghai"),
            prompt_dir=env.get("PROMPT_DIR", ""),
            parse_problems=tuple(problems),
        )
