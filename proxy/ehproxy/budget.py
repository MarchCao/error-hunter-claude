"""SQLite metadata only: no prompt, image, answer, token or model response is stored."""
import sqlite3
import time
from contextlib import closing
from datetime import datetime
from decimal import Decimal, ROUND_CEILING
from pathlib import Path
from zoneinfo import ZoneInfo

class LimitError(Exception):
    def __init__(self, code, status):
        self.code, self.status = code, status

class Budget:
    def __init__(self, cfg):
        self.cfg = cfg
        self.path = cfg.usage_db_path

    def connect(self):
        path = Path(self.path)
        path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(path, timeout=15)
        db.execute("""CREATE TABLE IF NOT EXISTS usage_requests (
            request_id TEXT PRIMARY KEY, created REAL NOT NULL, day TEXT NOT NULL,
            month TEXT NOT NULL, model TEXT NOT NULL, status TEXT NOT NULL,
            cost_micros INTEGER NOT NULL, input_tokens INTEGER, output_tokens INTEGER)""")
        return db

    @staticmethod
    def micros(amount):
        return int((Decimal(str(amount)) * 1_000_000).to_integral_value(rounding=ROUND_CEILING))

    def cost(self, input_tokens, output_tokens):
        # price is CNY/million tokens; the numeric product is micro-CNY.
        return int((Decimal(input_tokens) * Decimal(str(self.cfg.input_price_cny_per_mtok)) +
                    Decimal(output_tokens) * Decimal(str(self.cfg.output_price_cny_per_mtok))).to_integral_value(rounding=ROUND_CEILING))

    def reserve(self, rid, input_tokens, output_tokens):
        now = time.time()
        local = datetime.fromtimestamp(now, ZoneInfo(self.cfg.budget_tz))
        day, month = local.date().isoformat(), local.strftime("%Y-%m")
        reserved = self.cost(input_tokens, output_tokens)
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("SELECT 1 FROM usage_requests WHERE request_id=?", (rid,)).fetchone():
                raise LimitError("duplicate_request", 409)
            if db.execute("SELECT COUNT(*) FROM usage_requests WHERE created>?", (now-60,)).fetchone()[0] >= 6:
                raise LimitError("rate_limit", 429)
            if db.execute("SELECT COUNT(*) FROM usage_requests WHERE status='pending' AND created>?", (now-self.cfg.total_timeout_s-30,)).fetchone()[0] >= 2:
                raise LimitError("rate_limit", 429)
            monthly = db.execute("SELECT COALESCE(SUM(cost_micros),0) FROM usage_requests WHERE month=?", (month,)).fetchone()[0]
            daily = db.execute("SELECT COALESCE(SUM(cost_micros),0) FROM usage_requests WHERE day=?", (day,)).fetchone()[0]
            if monthly + reserved > self.micros(self.cfg.monthly_budget_cny):
                raise LimitError("budget_exceeded", 429)
            if self.cfg.daily_budget_cny is not None and daily + reserved > self.micros(self.cfg.daily_budget_cny):
                raise LimitError("budget_exceeded", 429)
            db.execute("INSERT INTO usage_requests VALUES (?,?,?,?,?,'pending',?,NULL,NULL)", (rid, now, day, month, self.cfg.qwen_model, reserved))
        return reserved

    def settle(self, rid, status, tokens=None, model=None):
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            if tokens is None:
                # Timeout/unknown: keep reserved amount, never silently release potentially billed work.
                db.execute("UPDATE usage_requests SET status=? WHERE request_id=? AND status='pending'", (status, rid))
            else:
                cost = self.cost(*tokens)
                db.execute("UPDATE usage_requests SET status=?,cost_micros=?,input_tokens=?,output_tokens=?,model=COALESCE(?,model) WHERE request_id=? AND status='pending'",
                           (status, cost, tokens[0], tokens[1], model, rid))
