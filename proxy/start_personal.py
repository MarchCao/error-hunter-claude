"""Local USB-only personal test launcher. No key is persisted or sent to GitHub."""
from __future__ import annotations
import argparse
import getpass
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile

from ehproxy.app import create_app, valid_config
from ehproxy.config import Config

PORT = 8000

def config(key, token, db):
    # Conservative application accounting, not the vendor invoice or a hard provider cap.
    return Config(dashscope_api_key=key, app_access_token=token,
        qwen_base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
        qwen_model="qwen3-vl-plus", monthly_budget_cny=10.0, daily_budget_cny=2.0,
        input_price_cny_per_mtok=3.0, output_price_cny_per_mtok=30.0,
        pricing_confirmed=True, real_analysis_enabled=True,
        usage_db_path=str(db), max_output_tokens=2048)

def adb_binary():
    local = Path(__file__).resolve().parent / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    return str(local) if local.is_file() else shutil.which("adb")

def self_test():
    # Never call upstream during self-test. Use only an in-process health check.
    from fastapi.testclient import TestClient
    with tempfile.TemporaryDirectory() as d:
        cfg = config("synthetic-placeholder", "synthetic-local-token-1234", Path(d)/"usage.db")
        assert valid_config(cfg)
        with TestClient(create_app(cfg)) as c:
            assert c.get("/health").json()["status"] == "ready"
            assert c.get("/health").json()["upstream_verified"] is False
    print("SELF_TEST_OK (no provider calls)")

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    if not sys.stdin.isatty():
        print("请从本机交互终端运行；不会接受脚本管道传入密钥。")
        return 1
    print("错题猎人个人实机测试 / 北京千问 / USB 本地代理")
    print("请先连接一台 Android 手机、启用 USB 调试并确认授权。")
    adb = adb_binary()
    if not adb:
        print("找不到 adb。请安装 Google 官方 SDK Platform-Tools，放在本目录 platform-tools 文件夹或加入 PATH。")
        return 1
    try:
        devices = subprocess.check_output([adb, "devices"], text=True, timeout=20)
        serials = [line.split()[0] for line in devices.splitlines()[1:] if line.strip().endswith("\tdevice")]
        if len(serials) != 1:
            print("需要恰好一台已授权的 Android 设备，请断开其他设备或模拟器。")
            return 1
        prefix = [adb, "-s", serials[0]]
    except (OSError, subprocess.SubprocessError):
        print("ADB 连接检查失败。")
        return 1
    print("AI 默认每月估算预算10元，每日2元，实际账单以百炼为准。")
    print("仅测试合成或经监护人核对授权的脱敏图片；不自动上传教材和儿童资料。")
    if input("确认已核对地域、价格、隐私政策并允许本地真实AI测试（输入 YES）：").strip() != "YES":
        print("已取消。")
        return 0
    key = getpass.getpass("请输入北京地域百炼 API Key（不显示、不写盘）：").strip()
    if not key:
        print("未输入密钥，已退出。")
        return 1
    token = getpass.getpass("已有手机代理令牌可在此输入；直接回车生成新令牌：").strip() or secrets.token_urlsafe(32)
    if not 16 <= len(token) <= 512 or not all(33 <= ord(ch) <= 126 for ch in token):
        print("令牌格式无效。")
        return 1
    root = Path(os.environ.get("LOCALAPPDATA") or Path.home()/".local"/"share")/"ErrorHunterPersonal"
    root.mkdir(parents=True, exist_ok=True)
    cfg = config(key, token, root/"usage.sqlite3")
    if not valid_config(cfg):
        print("代理配置无效，未调用AI。")
        return 1
    endpoint = "tcp:" + str(PORT)
    installed = False
    try:
        # No public listener and no device root. Do not overwrite an existing reverse mapping.
        subprocess.run(prefix+["reverse","--no-rebind",endpoint,endpoint],check=True,timeout=20)
        installed = True
        print("\n请在测试APK的 我的 → AI代理 中设置：")
        print("代理根地址：http://127.0.0.1:8000")
        print("代理访问令牌（仅复制到自己的手机，不是 API Key）：", token, flush=True)
        print("保持此窗口和USB连接。关闭窗口/按 Ctrl+C 可停止。")
        import uvicorn
        uvicorn.run(create_app(cfg), host="127.0.0.1", port=PORT, access_log=False, log_level="warning")
    except (OSError, subprocess.SubprocessError):
        print("USB代理启动失败：检查 ADB 授权或8000端口是否被占用。")
        return 1
    finally:
        if installed:
            try:
                subprocess.run(prefix+["reverse","--remove",endpoint],timeout=10,check=False,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            except (OSError, subprocess.SubprocessError):
                pass
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
