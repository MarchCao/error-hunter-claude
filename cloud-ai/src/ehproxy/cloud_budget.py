"""One SQLite Durable Object; synchronous reservation, durable commit before provider I/O."""
import time
from datetime import datetime,timedelta,timezone
from decimal import Decimal,ROUND_CEILING
def row_value(row,key):
    # Native test SQLite returns dict; production SQL returns a JS object.
    return row[key] if isinstance(row,dict) else getattr(row,key)
class LimitError(Exception):
    def __init__(self,code,status): self.code,self.status=code,status
class Budget:
    def __init__(self,cfg,storage,clock=time.time):
        self.cfg,self.storage,self.clock=cfg,storage,clock
        self.sql=storage.sql
        self.sql.exec("""CREATE TABLE IF NOT EXISTS usage_requests (
          request_id TEXT PRIMARY KEY,created REAL NOT NULL,day TEXT NOT NULL,month TEXT NOT NULL,
          model TEXT NOT NULL,status TEXT NOT NULL,cost_micros INTEGER NOT NULL,input_tokens INTEGER,output_tokens INTEGER)""")
        for col in ("day","month","created"): self.sql.exec("CREATE INDEX IF NOT EXISTS usage_"+col+" ON usage_requests("+col+")")
    @staticmethod
    def micros(v): return int((Decimal(str(v))*1000000).to_integral_value(rounding=ROUND_CEILING))
    def cost(self,i,o):
        return int((Decimal(i)*Decimal(str(self.cfg.input_price_cny_per_mtok))+Decimal(o)*Decimal(str(self.cfg.output_price_cny_per_mtok))).to_integral_value(rounding=ROUND_CEILING))
    def count(self,query,*args): return int(row_value(self.sql.exec(query,*args).one(),"n"))
    async def reserve(self,rid,i,o):
        now=self.clock()
        local=datetime.fromtimestamp(now,timezone(timedelta(hours=8)))
        day,month=local.date().isoformat(),local.strftime("%Y-%m")
        reserved=self.cost(i,o)
        if self.count("SELECT COUNT(*) AS n FROM usage_requests WHERE request_id=?",rid): raise LimitError("duplicate_request",409)
        if self.count("SELECT COUNT(*) AS n FROM usage_requests WHERE created>?",now-60)>=6: raise LimitError("rate_limit",429)
        if self.count("SELECT COUNT(*) AS n FROM usage_requests WHERE status='pending' AND created>?",now-self.cfg.total_timeout_s-30)>=2: raise LimitError("rate_limit",429)
        monthly=self.count("SELECT COALESCE(SUM(cost_micros),0) AS n FROM usage_requests WHERE month=?",month)
        daily=self.count("SELECT COALESCE(SUM(cost_micros),0) AS n FROM usage_requests WHERE day=?",day)
        if monthly+reserved>self.micros(self.cfg.monthly_budget_cny) or (self.cfg.daily_budget_cny is not None and daily+reserved>self.micros(self.cfg.daily_budget_cny)): raise LimitError("budget_exceeded",429)
        self.sql.exec("INSERT INTO usage_requests VALUES (?,?,?,?,?,'pending',?,NULL,NULL)",rid,now,day,month,self.cfg.qwen_model,reserved)
        await self.storage.sync()
    async def settle(self,rid,status,tokens=None,model=None):
        if tokens is None:
            self.sql.exec("UPDATE usage_requests SET status=? WHERE request_id=? AND status='pending'",status,rid)
        else:
            self.sql.exec("UPDATE usage_requests SET status=?,cost_micros=?,input_tokens=?,output_tokens=?,model=COALESCE(?,model) WHERE request_id=? AND status='pending'",status,self.cost(*tokens),tokens[0],tokens[1],model,rid)
        await self.storage.sync()
