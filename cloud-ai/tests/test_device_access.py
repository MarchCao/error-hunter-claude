import unittest
from test_cloud import Storage
from ehproxy.device_access import DeviceRegistry,device_id,token_from_header
class DeviceAccessTests(unittest.IsolatedAsyncioTestCase):
    async def test_registration_never_grants_access_until_owner_approval(self):
        s=Storage();r=DeviceRegistry(s,clock=lambda:100)
        token="b"*64; identity=device_id(token)
        self.assertIsNone(token_from_header("Bearer abc"))
        self.assertEqual(token_from_header("Bearer "+token),token)
        self.assertEqual(r.status(identity),"missing")
        self.assertEqual(await r.request(identity),"pending")
        self.assertEqual(await r.request(identity),"pending")
        self.assertEqual(await r.approve(identity),"active")
        self.assertEqual(DeviceRegistry(s,clock=lambda:200).status(identity),"active")
        self.assertEqual(await r.revoke(identity),"revoked")
        self.assertEqual(await r.request(identity),"revoked")
        self.assertEqual(await r.approve(identity),"revoked")
        self.assertNotEqual(identity,token)
    async def test_pending_capacity_and_expiry(self):
        s=Storage();r=DeviceRegistry(s,clock=lambda:100)
        for i in range(r.MAX_PENDING):
            self.assertEqual(await r.request(device_id(f"{i:064x}")),"pending")
        identity=device_id("c"*64)
        self.assertEqual(await r.request(identity),"capacity")
        later=DeviceRegistry(s,clock=lambda:100+r.TTL)
        self.assertEqual(later.status(device_id(f"{0:064x}")),"missing")
        self.assertEqual(await later.request(identity),"pending")
    async def test_active_limit(self):
        s=Storage();r=DeviceRegistry(s)
        for i in range(r.MAX_ACTIVE):
            key=device_id(f"{i:064x}");await r.request(key)
            self.assertEqual(await r.approve(key),"active")
        key=device_id("f"*64);await r.request(key)
        self.assertEqual(await r.approve(key),"capacity")
        self.assertEqual(r.status(key),"pending")

    async def test_owner_explicit_preapproval_when_pending_queue_full(self):
        s=Storage();r=DeviceRegistry(s,clock=lambda:100)
        for i in range(r.MAX_PENDING):
            await r.request(device_id(f"{i:064x}"))
        identity=device_id("e"*64)
        self.assertEqual(await r.request(identity),"capacity")
        self.assertEqual(await r.approve(identity),"missing")
        self.assertEqual(await r.approve(identity,preapprove=True),"active")
        self.assertEqual(await r.request(identity),"active")
        self.assertEqual(await r.revoke(identity),"revoked")
        self.assertEqual(await r.approve(identity,preapprove=True),"revoked")
    async def test_expired_pending_can_be_explicitly_approved_but_active_limit_remains(self):
        s=Storage();r=DeviceRegistry(s,clock=lambda:100)
        identity=device_id("d"*64);await r.request(identity)
        r=DeviceRegistry(s,clock=lambda:100+r.TTL)
        self.assertEqual(await r.approve(identity),"missing")
        self.assertEqual(await r.approve(identity,preapprove=True),"active")
        for i in range(r.MAX_ACTIVE-1):
            self.assertEqual(await r.approve(device_id(f"{i:064x}"),preapprove=True),"active")
        self.assertEqual(await r.approve(device_id("f"*64),preapprove=True),"capacity")
