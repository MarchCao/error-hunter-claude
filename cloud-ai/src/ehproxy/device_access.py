"""Device authorization for the public APK. Only hashes of random device tokens are stored."""
import hashlib,re,time
from .cloud_budget import row_value
def token_from_header(header):
    m=re.fullmatch(r"Bearer ([a-fA-F0-9]{64})",header or "")
    return m.group(1) if m else None
def device_id(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()
class DeviceRegistry:
    MAX_PENDING=20
    MAX_ACTIVE=5
    TTL=86400
    def __init__(self,storage,clock=time.time):
        self.storage,self.clock=storage,clock
        self.sql=storage.sql
        self.sql.exec("""CREATE TABLE IF NOT EXISTS family_devices (
          id TEXT PRIMARY KEY,status TEXT NOT NULL,created REAL NOT NULL)""")
    def count(self,q,*args):
        return int(row_value(self.sql.exec(q,*args).one(),"n"))
    def status(self,identity):
        row=self.sql.exec("SELECT COALESCE(MAX(status),'missing') AS state,COALESCE(MAX(created),0) AS created FROM family_devices WHERE id=?",identity).one()
        state=row_value(row,"state")
        return "missing" if state=="pending" and self.clock()-float(row_value(row,"created"))>=self.TTL else state
    async def request(self,identity):
        now=self.clock()
        self.sql.exec("DELETE FROM family_devices WHERE status='pending' AND created<=?",now-self.TTL)
        state=self.status(identity)
        if state!="missing": return state
        if self.count("SELECT COUNT(*) AS n FROM family_devices WHERE status='pending'")>=self.MAX_PENDING:
            return "capacity"
        self.sql.exec("INSERT INTO family_devices VALUES (?,'pending',?)",identity,now)
        await self.storage.sync()
        return self.status(identity)
    async def approve(self,identity,preapprove=False):
        state=self.status(identity)
        if state!="pending" and not (preapprove is True and state=="missing"):
            return state
        if self.count("SELECT COUNT(*) AS n FROM family_devices WHERE status='active'")>=self.MAX_ACTIVE:
            return "capacity"
        if state=="missing":
            # Owner explicitly approves a verified fingerprint even if the public
            # pending queue is full. Never evict or reactivate revoked devices.
            self.sql.exec("DELETE FROM family_devices WHERE id=? AND status='pending' AND created<=?",identity,self.clock()-self.TTL)
            self.sql.exec("INSERT INTO family_devices VALUES (?,'active',?)",identity,self.clock())
        else:
            self.sql.exec("UPDATE family_devices SET status='active' WHERE id=? AND status='pending'",identity)
        await self.storage.sync()
        return self.status(identity)
    async def revoke(self,identity):
        self.sql.exec("UPDATE family_devices SET status='revoked' WHERE id=?",identity)
        await self.storage.sync()
        return self.status(identity)
